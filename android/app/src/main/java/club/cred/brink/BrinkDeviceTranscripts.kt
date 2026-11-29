package club.cred.brink

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Transcripts generated on this phone. A job appends one JSON line per recognized chunk to `<id>.partial` (a few
 * hundred bytes every ~15 s of audio), so it resumes where it stopped; the finished transcript is one bounded
 * `<id>.json` in the publisher cache format. Lives in files, not cache, because it costs real time and battery.
 */
internal object BrinkDeviceTranscriptStore {
    private const val VERSION = 1
    /** Finished transcripts kept; the oldest beyond this are pruned (~60 KB each for an hour of speech). */
    internal const val MAX_FINISHED = 300

    fun directory(context: Context) = File(context.filesDir, "device-transcripts").apply { mkdirs() }
    private fun name(episodeId: String) = BrinkFeedParser.stableId(episodeId)
    fun finished(context: Context, episodeId: String) = File(directory(context), name(episodeId) + ".json")
    private fun partial(context: Context, episodeId: String) = File(directory(context), name(episodeId) + ".partial")

    /** Identifies the audio a partial belongs to; a replaced download restarts rather than mixing two files. */
    data class Source(val bytes: Long, val modifiedAt: Long, val locale: String)
    data class Progress(val cues: List<TranscriptCue>, val resumeMs: Long)

    fun read(context: Context, episodeId: String): List<TranscriptCue> {
        val file = finished(context, episodeId)
        if (!file.exists()) return emptyList()
        return runCatching { BrinkRepository.parseTranscript(BrinkTranscriptCache.read(file)) }.getOrDefault(emptyList())
    }

    /** Cues so far and the checkpoint, or null when no partial matches [source]. A torn last line is ignored. */
    fun progress(context: Context, episodeId: String, source: Source? = null): Progress? {
        val file = partial(context, episodeId)
        if (!file.exists() || file.length() > BrinkTranscriptCache.MAX_BYTES) return null
        return parseProgress(file.readLines(), source)
    }

    internal fun parseProgress(lines: List<String>, source: Source?): Progress? {
        val header = lines.firstOrNull()?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (header.optInt("v") != VERSION) return null
        if (source != null && Source(header.optLong("bytes"), header.optLong("modified"), header.optString("locale")) != source) return null
        var resume = 0L
        val cues = ArrayList<TranscriptCue>()
        for (line in lines.drop(1)) {
            val row = runCatching { JSONObject(line) }.getOrNull() ?: break
            val start = row.optLong("s", -1); val end = row.optLong("e", -1)
            if (start < 0 || end < start) break
            resume = end
            val text = row.optString("t").trim()
            if (text.isNotEmpty()) cues += TranscriptCue(start, end, text)
        }
        return Progress(cues, resume)
    }

    fun begin(context: Context, episodeId: String, source: Source) {
        partial(context, episodeId).writeText(JSONObject().put("v", VERSION).put("bytes", source.bytes)
            .put("modified", source.modifiedAt).put("locale", source.locale).toString() + "\n")
    }

    /** Records one chunk, including silent ones, so the checkpoint moves past them. */
    fun append(context: Context, episodeId: String, startMs: Long, endMs: Long, text: String) {
        FileOutputStream(partial(context, episodeId), true).use {
            it.write((JSONObject().put("s", startMs).put("e", endMs).put("t", text).toString() + "\n").toByteArray())
        }
    }

    fun finish(context: Context, episodeId: String, cues: List<TranscriptCue>) {
        BrinkTranscriptCache.write(finished(context, episodeId), cues)
        partial(context, episodeId).delete()
        prune(context)
    }

    fun delete(context: Context, episodeId: String) { finished(context, episodeId).delete(); partial(context, episodeId).delete() }

    private fun prune(context: Context) {
        val done = directory(context).listFiles { file -> file.name.endsWith(".json") }.orEmpty()
        if (done.size <= MAX_FINISHED) return
        done.sortedByDescending { it.lastModified() }.drop(MAX_FINISHED).forEach { it.delete() }
    }
}

/** What the transcript view shows for an on-device job. */
internal sealed interface BrinkDeviceTranscriptPhase {
    data object Preparing : BrinkDeviceTranscriptPhase
    data object DownloadingModel : BrinkDeviceTranscriptPhase
    data class Transcribing(val progress: Float) : BrinkDeviceTranscriptPhase
    /** Android allows Gemini Nano only while Brink is on screen; the job waits here until it is. */
    data class Paused(val progress: Float) : BrinkDeviceTranscriptPhase
    data class Failed(val message: String) : BrinkDeviceTranscriptPhase
    data object Done : BrinkDeviceTranscriptPhase
}

internal data class BrinkDeviceTranscriptJob(val episodeId: String, val phase: BrinkDeviceTranscriptPhase,
    /** Bumped after each saved chunk so the reading view refreshes its partial transcript. */
    val revision: Int = 0)

/**
 * One on-device transcription at a time, with ML Kit GenAI speech recognition (Gemini Nano through AICore).
 * Decodes the downloaded file in ~15 s requests (see [BrinkSpeechChunker]); each request's offset becomes its
 * transcript line's start, so tap-to-seek and follow-along work at line granularity.
 */
internal object BrinkDeviceTranscriber {
    /** Gemini Nano (advanced) locales from the ML Kit docs, keyed by language for matching the device locale. */
    private val advancedLocales = listOf("ar-SA", "zh-CN", "zh-TW", "da-DK", "de-DE", "en-US", "es-ES", "fr-FR", "hi-IN",
        "id-ID", "it-IT", "ja-JP", "ko-KR", "nl-NL", "pl-PL", "pt-PT", "ru-RU", "sv-SE", "th-TH", "tr-TR", "vi-VN")
        .map(Locale::forLanguageTag)
    private const val MAX_BUSY_RETRIES = 6

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutableJob = MutableStateFlow<BrinkDeviceTranscriptJob?>(null)
    val job: StateFlow<BrinkDeviceTranscriptJob?> = mutableJob.asStateFlow()
    private var running: Job? = null
    private val statusCache = HashMap<Locale, Int>()

    /** Podcast feeds rarely carry a reliable language here, so the phone's language picks the model. */
    fun locale(): Locale {
        val device = Locale.getDefault()
        return advancedLocales.firstOrNull { it.language == device.language && it.country == device.country }
            ?: advancedLocales.firstOrNull { it.language == device.language } ?: Locale.US
    }

    private fun client(locale: Locale): SpeechRecognizer = SpeechRecognition.getClient(speechRecognizerOptions {
        this.locale = locale
        preferredMode = SpeechRecognizerOptions.Mode.MODE_ADVANCED
    })

    /** True when this phone can run (or download) the on-device model. Cheap after the first call. */
    suspend fun available(): Boolean {
        val locale = locale()
        synchronized(statusCache) { statusCache[locale] }?.let { if (it == FeatureStatus.UNAVAILABLE) return false; if (it == FeatureStatus.AVAILABLE) return true }
        val status = try { client(locale).use { it.checkStatus() } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { FeatureStatus.UNAVAILABLE }
        synchronized(statusCache) { statusCache[locale] = status }
        return status != FeatureStatus.UNAVAILABLE
    }

    fun start(context: Context, episodeId: String, audio: File) {
        val app = context.applicationContext as Application
        BrinkForeground.install(app)
        if (running?.isActive == true && mutableJob.value?.episodeId == episodeId) return
        running?.cancel()
        mutableJob.value = BrinkDeviceTranscriptJob(episodeId, BrinkDeviceTranscriptPhase.Preparing)
        running = scope.launch {
            val phase = try { transcribe(app, episodeId, audio); BrinkDeviceTranscriptPhase.Done }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: GenAiException) { BrinkDeviceTranscriptPhase.Failed(message(failure)) }
            catch (failure: Exception) { BrinkDeviceTranscriptPhase.Failed("Brink couldn't transcribe this download. Progress is saved; try again.") }
            mutableJob.update { if (it?.episodeId == episodeId) it.copy(phase = phase, revision = it.revision + 1) else it }
        }
    }

    fun cancel(episodeId: String) {
        if (mutableJob.value?.episodeId != episodeId) return
        running?.cancel(); running = null
        mutableJob.value = null
    }

    private fun message(failure: GenAiException) = when (failure.errorCode) {
        GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED ->
            "Android paused on-device transcription to save battery. Progress is saved; try again later."
        GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE -> "There isn't enough storage for the speech model."
        GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE -> "Update Android System Intelligence (AICore) to transcribe on this phone."
        GenAiException.ErrorCode.NOT_AVAILABLE, GenAiException.ErrorCode.NOT_SUPPORTED, GenAiException.ErrorCode.AICORE_INCOMPATIBLE ->
            "On-device transcription isn't available on this phone."
        else -> "On-device transcription stopped. Progress is saved; try again."
    }

    private fun update(episodeId: String, phase: BrinkDeviceTranscriptPhase, saved: Boolean = false) = mutableJob.update {
        if (it?.episodeId == episodeId) it.copy(phase = phase, revision = it.revision + if (saved) 1 else 0) else it
    }

    private suspend fun transcribe(app: Application, episodeId: String, audio: File) {
        val locale = locale()
        val source = BrinkDeviceTranscriptStore.Source(audio.length(), audio.lastModified(), locale.toLanguageTag())
        val saved = withContext(Dispatchers.IO) {
            BrinkDeviceTranscriptStore.progress(app, episodeId, source) ?: run {
                BrinkDeviceTranscriptStore.begin(app, episodeId, source); BrinkDeviceTranscriptStore.Progress(emptyList(), 0)
            }
        }
        val cues = ArrayList(saved.cues)
        client(locale).use { recognizer ->
            prepare(recognizer, episodeId)
            withContext(Dispatchers.IO) { BrinkSpeechChunkReader(audio, saved.resumeMs) }.use { reader ->
                val duration = reader.durationMs.coerceAtLeast(1)
                update(episodeId, BrinkDeviceTranscriptPhase.Transcribing((saved.resumeMs.toFloat() / duration).coerceIn(0f, 1f)))
                while (true) {
                    val context = currentCoroutineContext()
                    val chunk = withContext(Dispatchers.IO) { reader.next { context.ensureActive() } } ?: break
                    val text = recognize(recognizer, chunk, episodeId, chunk.startMs.toFloat() / duration)
                    withContext(Dispatchers.IO) { BrinkDeviceTranscriptStore.append(app, episodeId, chunk.startMs, chunk.endMs, text) }
                    if (text.isNotBlank()) cues += TranscriptCue(chunk.startMs, chunk.endMs, text)
                    update(episodeId, BrinkDeviceTranscriptPhase.Transcribing((chunk.endMs.toFloat() / duration).coerceIn(0f, 1f)), saved = true)
                }
            }
        }
        withContext(Dispatchers.IO) { BrinkDeviceTranscriptStore.finish(app, episodeId, cues) }
    }

    private suspend fun prepare(recognizer: SpeechRecognizer, episodeId: String) {
        when (recognizer.checkStatus()) {
            FeatureStatus.AVAILABLE -> return
            FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                update(episodeId, BrinkDeviceTranscriptPhase.DownloadingModel)
                recognizer.download().first { it is DownloadStatus.DownloadCompleted || it is DownloadStatus.DownloadFailed }
                    .let { if (it is DownloadStatus.DownloadFailed) throw it.e }
                synchronized(statusCache) { statusCache[locale()] = FeatureStatus.AVAILABLE }
            }
            else -> throw GenAiException("Unavailable", null, GenAiException.ErrorCode.NOT_AVAILABLE)
        }
    }

    /** One ONE_SHOT request over a pipe: raw 16 kHz mono PCM16, written as fast as the recognizer reads it. */
    private suspend fun recognize(recognizer: SpeechRecognizer, chunk: BrinkSpeechChunk, episodeId: String, progress: Float): String {
        var busy = 0
        while (true) {
            if (!BrinkForeground.visible.value) {
                update(episodeId, BrinkDeviceTranscriptPhase.Paused(progress))
                BrinkForeground.visible.first { it }
                update(episodeId, BrinkDeviceTranscriptPhase.Transcribing(progress))
            }
            try { return recognizeOnce(recognizer, chunk) }
            catch (failure: GenAiException) {
                when (failure.errorCode) {
                    GenAiException.ErrorCode.REQUEST_TOO_SMALL -> return ""
                    // AICore can still see another app on top (a dialog, picture-in-picture); retry shortly.
                    GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> {
                        update(episodeId, BrinkDeviceTranscriptPhase.Paused(progress)); delay(3_000)
                        update(episodeId, BrinkDeviceTranscriptPhase.Transcribing(progress))
                    }
                    GenAiException.ErrorCode.BUSY -> {
                        if (++busy > MAX_BUSY_RETRIES) throw failure
                        delay(failure.retryDelay.toMillis().takeIf { it > 0 } ?: (1000L shl (busy - 1)).coerceAtMost(30_000))
                    }
                    else -> throw failure
                }
            }
        }
    }

    private suspend fun recognizeOnce(recognizer: SpeechRecognizer, chunk: BrinkSpeechChunk): String {
        val pipe = ParcelFileDescriptor.createPipe()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(BrinkSpeechChunker.RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val audioSource = AudioSource.fromPfd(pipe[0], AudioSource.Mode.ONE_SHOT, format)
        val text = StringBuilder()
        return withContext(Dispatchers.IO) {
            // The writer must run beside the collector: a pipe holds ~64 KB and blocks until the recognizer reads.
            val writer = launch {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    val bytes = ByteArray(32 * 1024)
                    var at = 0
                    while (at < chunk.samples.size) {
                        ensureActive()
                        val count = minOf(bytes.size / 2, chunk.samples.size - at)
                        for (i in 0 until count) {
                            val v = chunk.samples[at + i].toInt()
                            bytes[i * 2] = v.toByte(); bytes[i * 2 + 1] = (v shr 8).toByte()
                        }
                        out.write(bytes, 0, count * 2)
                        at += count
                    }
                }
            }
            try {
                recognizer.startRecognition(speechRecognizerRequest { this.audioSource = audioSource })
                    .takeWhile { it !is SpeechRecognizerResponse.CompletedResponse }
                    .collect { response ->
                        when (response) {
                            is SpeechRecognizerResponse.FinalTextResponse -> {
                                val part = response.text.trim()
                                if (part.isNotEmpty()) { if (text.isNotEmpty()) text.append(' '); text.append(part) }
                            }
                            is SpeechRecognizerResponse.ErrorResponse -> throw response.e
                            else -> Unit // partial text and audio levels
                        }
                    }
                text.toString().trim()
            } finally {
                writer.cancel()
                runCatching { audioSource.close() }
                runCatching { pipe[1].close() }
            }
        }
    }
}

/** Whether a Brink activity is started. Gemini Nano refuses inference otherwise, foreground services included. */
internal object BrinkForeground {
    private val mutableVisible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = mutableVisible.asStateFlow()
    private var installed = false
    private var started = 0

    @Synchronized fun install(app: Application) {
        if (installed) return
        installed = true
        val state = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        started = if (state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) 1 else 0
        mutableVisible.value = started > 0
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = synchronized(this@BrinkForeground) { started++; mutableVisible.value = true }
            override fun onActivityStopped(activity: Activity) = synchronized(this@BrinkForeground) {
                started = (started - 1).coerceAtLeast(0); mutableVisible.value = started > 0
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}

package club.cred.brink

import androidx.core.content.edit

import android.content.Context
import android.net.ConnectivityManager
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToLong

/** A cloud transcript and whether its clock can drive this listener's highlight and tap-to-seek. */
internal data class BrinkCloudTranscript(val cues: List<TranscriptCue>, val timed: Boolean)

enum class BrinkTranscriptSource { Publisher, Cloud }

internal data class BrinkLoadedTranscript(val cues: List<TranscriptCue>, val source: BrinkTranscriptSource)

/**
 * Cloud transcripts, ported from the iPhone's `SkipAdsCloudTranscriptClient` read path: the transcript Brink's
 * summary worker has already prepared for a public episode, fetched by digest only.
 *
 * - The request names the episode by `sha256("playback.v1:" + sha256(audio) + ":" + guid)`, the worker's own
 *   transcript key. Neither link nor account leaves the phone, and no audio is ever uploaded: a miss stays a miss.
 * - Brink+ and the "Cloud Transcripts" setting gate it, as on iPhone. Private feeds, credential-bearing media links,
 *   local files and episodes without a GUID never ask.
 * - Only complete SHA-256 matches against playback bytes unlock timing. Locators are search hints.
 * - The response is parsed as a stream with byte and word caps; the words are cached on disk next to the publisher
 *   transcripts (same 4 MB cache cap, same cache directory the system trims) and never kept in list state.
 *
 * Not ported, because the iPhone has them switched off or the server refuses Android: the shared transcript archive
 * and Podscan (`BrinkFeatureFlags.skipAdsCloudTranscriptEnabled` is false), device contributions (the worker answers
 * 403), and new cloud jobs / gap uploads (they need an App Store purchase proof or a brink-sync transcript ticket).
 */
internal object BrinkCloudTranscripts {
    const val ENDPOINT = "https://brink-summary.oletigowtham8803.workers.dev"
    const val READ_TIMEOUT_MS = 6_000
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val POLICY_TIMEOUT_MS = 2_000
    const val MAX_CATALOG_BYTES = 24L * 1024 * 1024
    const val MAX_POLICY_BYTES = 16_384
    /** About six hours of word tokens (Whisper gives ~9,000 an hour). A longer catalog is refused, not half-held. */
    const val MAX_WORDS = 56_000
    private const val POLICY_FRESH_MS = 300_000L
    private const val POLICY_RETRY_MS = 60_000L
    private const val PREFS = "brink-cloud-transcripts"
    private const val POLICY_KEY = "policy"

    /** The worker's playback policy (`/api/transcript/policy`), validated as the iPhone does. */
    data class Policy(val schema: Int, val mode: String, val liveOpening: Boolean, val firstTextSeconds: Int,
        val revision: Int, val adRevision: Int, val episodes: Map<String, Int>, val smartSkip: Boolean) {
        /** A prepared read is allowed unless the worker is local-only or has revised this episode's catalog. */
        fun permitsPreparedRead(scope: String): Boolean = mode != "local" && (episodes[scope] ?: revision) == 0
        fun version(scope: String): String {
            val number = episodes[scope] ?: revision
            return "brink-reader-verified-v2" + if (number == 0) "" else "-r$number"
        }
        companion object {
            val standard = Policy(1, "active", true, 12, 0, 0, emptyMap(), true)
        }
    }

    private val hex = Regex("^[0-9a-f]{64}$")

    fun parsePolicy(raw: String): Policy? = runCatching {
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_POLICY_BYTES) return null
        val json = JSONObject(raw)
        val schema = json.getInt("schema")
        val mode = json.getString("mode")
        val first = json.getInt("firstTextSeconds")
        val revision = json.getInt("revision")
        val adRevision = json.getInt("adRevision")
        val rawEpisodes = json.getJSONObject("episodes")
        if (schema != 1 || mode !in setOf("active", "cache", "local") || first !in 3..12 ||
            revision !in 0..1_000_000 || adRevision !in 0..1_000_000 || rawEpisodes.length() > 128) return null
        val episodes = buildMap {
            for (key in rawEpisodes.keys()) {
                val value = rawEpisodes.getInt(key)
                if (!hex.matches(key) || value !in 0..1_000_000) return null
                put(key, value)
            }
        }
        Policy(schema, mode, json.getBoolean("liveOpening"), first, revision, adRevision, episodes, json.getBoolean("smartSkip"))
    }.getOrNull()

    /** The summary worker's `clean`: whitespace runs and byte-order marks collapse to one space. */
    fun clean(value: String): String {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        for (char in value) {
            if (char.isWhitespace() || char == '\uFEFF') { if (current.isNotEmpty()) parts += current.toString(); current.setLength(0) }
            else current.append(char)
        }
        if (current.isNotEmpty()) parts += current.toString()
        return parts.joinToString(" ")
    }

    fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** The worker's transcript key for this enclosure and GUID (iPhone `workerKey`). */
    fun scope(audioUrl: String, guid: String): String = sha256("playback.v1:" + sha256(clean(audioUrl)) + ":" + clean(guid))

    fun preparedUrl(scope: String, policy: Policy): String =
        "$ENDPOINT/api/transcript/prepared?key=$scope&locate=1" + if (policy.adRevision > 0) "&ads=${policy.adRevision}" else ""

    /** http(s) with a host, as iPhone `isShareableAudioURL`. Local files and content URIs never ask. */
    fun shareableAudio(raw: String): Boolean = runCatching {
        val uri = URI(raw.trim())
        uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    /** Episode-level checks that never depend on settings or the network. */
    fun requestable(episode: Episode, privateFeed: Boolean): Boolean =
        episode.guid.isNotBlank() && shareableAudio(episode.audio) && !privateFeed && BrinkLinkedPrivacy.canShareMedia(episode.audio)

    private fun privateFeed(context: Context, episode: Episode): Boolean =
        BrinkShowListLink.blocksSharing(episode.feedUrl) { BrinkFeedCredentials.has(context, it) } ||
            BrinkFeedCredentials.authorization(context, episode.audio) != null

    /** Brink+, the setting, and an episode Brink may name to its server. */
    fun eligible(context: Context, episode: Episode): Boolean =
        BrinkPlusAccess.unlocked.value && BrinkTranscriptSettingsStore.current(context).cloud &&
            requestable(episode, privateFeed(context, episode))

    private fun networkAllowed(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        if (manager.activeNetwork == null) return false
        return !BrinkTranscriptSettingsStore.current(context).wifiOnly || !manager.isActiveNetworkMetered
    }

    /** One catalog read, validated as iPhone `validCatalog`; [words] keep the server clock. */
    class Catalog(val key: String?, val status: String?, val audioSeconds: Double?, val words: List<TranscriptCue>,
        val segmentCount: Int, val maxEndSeconds: Double, val ordered: Boolean, val proof: BrinkAudioProof?) {
        fun valid(scope: String): Boolean {
            val seconds = audioSeconds ?: return false
            return key == scope && status == "ready" && seconds.isFinite() && seconds > 0 && segmentCount > 0 &&
                words.isNotEmpty() && ordered && maxEndSeconds <= seconds + 2
        }
    }

    /** Stream the prepared transcript, proof and optional locators. Skip unrelated Worker metadata. */
    fun parseCatalog(input: InputStream, maxBytes: Long = MAX_CATALOG_BYTES, maxWords: Int = MAX_WORDS): Catalog? {
        var key: String? = null
        var status: String? = null
        var seconds: Double? = null
        val words = ArrayList<TranscriptCue>()
        var count = 0
        var maxEnd = 0.0
        var ordered = true
        var lastStart = -1.0
        var bytes = 0L
        val parts = ArrayList<BrinkAudioProof.Part>()
        val hints = ArrayList<String>()
        var malformed = false
        try { JsonReader(InputStreamReader(BrinkBoundedFeedInputStream(input, maxBytes), Charsets.UTF_8)).use { reader ->
            fun string(): String? = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
            fun number(): Double? = if (reader.peek() == JsonToken.NUMBER) reader.nextDouble() else { reader.skipValue(); null }
            fun integer(): Long? = number()?.takeIf { it.isFinite() && it % 1.0 == 0.0 }?.toLong()
            fun proof() {
                reader.beginObject()
                while (reader.hasNext()) when (reader.nextName()) {
                    "bytes" -> bytes = integer() ?: 0
                    "parts" -> if (reader.peek() != JsonToken.BEGIN_ARRAY) reader.skipValue() else {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            if (parts.size >= 256 || reader.peek() != JsonToken.BEGIN_OBJECT) {
                                malformed = true
                                reader.skipValue()
                                continue
                            }
                            var offset = -1L
                            var length = 0L
                            var end = 0.0
                            var digest = ""
                            var hint = ""
                            reader.beginObject()
                            while (reader.hasNext()) when (reader.nextName()) {
                                "offset" -> offset = integer() ?: -1
                                "length" -> length = integer() ?: 0
                                "end" -> end = number() ?: 0.0
                                "digest" -> digest = string().orEmpty()
                                "locator" -> hint = string().orEmpty()
                                else -> reader.skipValue()
                            }
                            reader.endObject()
                            parts += BrinkAudioProof.Part(offset, length, end, digest, hint)
                        }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
                reader.endObject()
            }
            fun segments() {
                reader.beginArray()
                while (reader.hasNext()) {
                    var start: Double? = null; var duration: Double? = null; var text: String? = null
                    reader.beginObject()
                    while (reader.hasNext()) when (reader.nextName()) {
                        "start" -> start = number()
                        "duration" -> duration = number()
                        "text" -> text = string()
                        else -> reader.skipValue()
                    }
                    reader.endObject()
                    count++
                    if (count > maxWords) throw CatalogTooLong()
                    val s = start; val d = duration
                    if (s == null || d == null || !s.isFinite() || !d.isFinite() || s < 0 || d < 0) { ordered = false; continue }
                    if (s < lastStart) ordered = false
                    lastStart = s
                    maxEnd = maxOf(maxEnd, s + d)
                    appendWord(words, s, d, text.orEmpty())
                }
                reader.endArray()
            }
            reader.beginObject()
            while (reader.hasNext()) when (reader.nextName()) {
                "status" -> status = string()
                "key" -> key = string()
                "audioSeconds" -> seconds = number()
                "audioProof" -> if (reader.peek() == JsonToken.BEGIN_OBJECT) proof() else reader.skipValue()
                "locators" -> if (reader.peek() != JsonToken.BEGIN_ARRAY) reader.skipValue() else {
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (hints.size < 256) hints += string().orEmpty()
                        else { malformed = true; reader.skipValue() }
                    }
                    reader.endArray()
                }
                "transcript" -> if (reader.peek() != JsonToken.BEGIN_OBJECT) reader.skipValue() else {
                    reader.beginObject()
                    while (reader.hasNext()) if (reader.nextName() == "segments" && reader.peek() == JsonToken.BEGIN_ARRAY) segments() else reader.skipValue()
                    reader.endObject()
                }
                else -> reader.skipValue()
            }
        } } catch (_: CatalogTooLong) { return null }
        words.trimToSize()
        val proof = BrinkAudioProof(bytes, parts.mapIndexed { i, part ->
            part.copy(locator = hints.getOrNull(i)?.ifEmpty { part.locator } ?: part.locator)
        }).takeIf { !malformed && (hints.isEmpty() || hints.size == parts.size) && it.valid(seconds ?: 0.0) }
        return Catalog(key, status, seconds, words, count, maxEnd, ordered, proof)
    }

    private class CatalogTooLong : RuntimeException()

    /** Whisper splits suffixes ("'s", ",", ".") into tokens; they join the previous word, as on iPhone. */
    private fun suffix(text: String): Boolean = text.startsWith(".") || text.startsWith("'") || text.startsWith("’") ||
        text.startsWith("-") || text in setOf(",", "!", "?", ":", ";")

    private fun appendWord(words: ArrayList<TranscriptCue>, start: Double, duration: Double, raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val startMs = (start * 1000).roundToLong()
        val endMs = ((start + if (duration > 0) duration else .25) * 1000).roundToLong().coerceAtLeast(startMs + 1)
        val last = words.lastOrNull()
        if (last != null && suffix(text)) words[words.lastIndex] = last.copy(endMs = maxOf(last.endMs, endMs), text = last.text + text)
        else words += TranscriptCue(startMs, endMs, text)
    }

    /**
     * The reading copy: words joined into utterances of at most 7 s, broken at 1.2 s pauses and 220 characters
     * (iPhone `coalesceWordSegments`). Phrase-level input is kept as it is. No clock: it only reads.
     */
    fun readingCopy(words: List<TranscriptCue>, maxUtteranceMs: Long = 7_000, maxGapMs: Long = 1_200, maxChars: Int = 220): List<TranscriptCue> {
        if (words.isEmpty()) return emptyList()
        val totalChars = words.sumOf { it.text.length }
        val spaced = words.count { ' ' in it.text }
        if (totalChars / words.size > 25 || spaced * 2 > words.size) return words.map { TranscriptCue(0, 0, it.text) }
        val result = ArrayList<TranscriptCue>()
        val line = StringBuilder()
        var groupStart = 0L
        var groupEnd = 0L
        for (word in words) {
            if (line.isNotEmpty() && (word.startMs - groupEnd >= maxGapMs || word.endMs - groupStart >= maxUtteranceMs ||
                    line.length + 1 + word.text.length > maxChars)) {
                result += TranscriptCue(0, 0, line.toString()); line.setLength(0)
            }
            if (line.isEmpty()) { groupStart = word.startMs; groupEnd = word.endMs }
            else { line.append(' '); groupEnd = maxOf(groupEnd, word.endMs) }
            line.append(word.text)
        }
        if (line.isNotEmpty()) result += TranscriptCue(0, 0, line.toString())
        return result
    }

    /** Preserve the reading copy across edits, but never seek or highlight through unverified audio. */
    fun present(words: List<TranscriptCue>, spans: List<BrinkVerifiedSpan>): BrinkCloudTranscript {
        if (spans.isEmpty()) return BrinkCloudTranscript(readingCopy(words), false)
        val result = ArrayList<TranscriptCue>()
        var spanIndex = 0
        var pending = 0
        for ((i, word) in words.withIndex()) {
            while (spanIndex < spans.size && word.startMs >= spans[spanIndex].end * 1000) spanIndex++
            val span = spans.getOrNull(spanIndex) ?: break
            if (word.startMs < span.start * 1000 || word.endMs > span.end * 1000) continue
            val shift = (span.shift * 1000).roundToLong()
            if (word.startMs + shift < 0) continue
            if (pending < i) result.addAll(readingCopy(words.subList(pending, i)))
            result += if (shift == 0L) word else word.copy(startMs = word.startMs + shift, endMs = word.endMs + shift)
            pending = i + 1
        }
        if (pending < words.size) result.addAll(readingCopy(words.subList(pending, words.size)))
        return BrinkCloudTranscript(result, pending > 0)
    }

    /**
     * Source order, as iPhone `loadOrTranscribe`: a timed publisher transcript wins outright; a cloud transcript whose
     * clock follows this audio beats an untimed publisher copy; then the publisher's copy; then the cloud reading copy.
     */
    fun choose(publisher: List<TranscriptCue>?, cloud: BrinkCloudTranscript?): BrinkLoadedTranscript? = when {
        !publisher.isNullOrEmpty() && !BrinkTranscriptSources.untimed(publisher) ->
            BrinkLoadedTranscript(publisher, BrinkTranscriptSource.Publisher)
        cloud != null && cloud.timed && cloud.cues.isNotEmpty() -> BrinkLoadedTranscript(cloud.cues, BrinkTranscriptSource.Cloud)
        !publisher.isNullOrEmpty() -> BrinkLoadedTranscript(publisher, BrinkTranscriptSource.Publisher)
        cloud != null && cloud.cues.isNotEmpty() -> BrinkLoadedTranscript(cloud.cues, BrinkTranscriptSource.Cloud)
        else -> null
    }

    private fun open(url: String, timeout: Int): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = minOf(timeout, CONNECT_TIMEOUT_MS)
        readTimeout = timeout
        instanceFollowRedirects = false
        useCaches = false
        setRequestProperty("Accept", "application/json")
    }

    private fun identity(episode: Episode) = BrinkFeedParser.stableId(episode.id)
    private fun cacheFile(context: Context, episode: Episode) =
        File(context.cacheDir, "transcript-cloud-${identity(episode)}.studio-v1")

    // Before proof verification, the cache held words only. Keep them readable offline.
    private fun legacy(context: Context, episode: Episode, scope: String, version: String): BrinkStudioCache.Entry? {
        val base = "transcript-cloud-${identity(episode)}"
        return runCatching {
            val meta = File(context.cacheDir, "$base.meta")
            if (!meta.exists() || meta.length() > 1024) return null
            val lines = meta.readLines()
            if (lines.take(2) != listOf(scope, version)) return null
            val words = ArrayList<TranscriptCue>()
            val file = File(context.cacheDir, "$base.json")
            JsonReader(BrinkBoundedFeedInputStream(file.inputStream(), BrinkTranscriptCache.MAX_BYTES).reader()).use { reader ->
                reader.beginArray()
                while (reader.hasNext()) {
                    require(words.size < MAX_WORDS)
                    reader.beginObject()
                    var start = 0L
                    var end = 0L
                    var text = ""
                    while (reader.hasNext()) when (reader.nextName()) {
                        "startMs" -> start = reader.nextLong()
                        "endMs" -> end = reader.nextLong()
                        "text" -> text = reader.nextString()
                        else -> reader.skipValue()
                    }
                    reader.endObject()
                    words += TranscriptCue(start, end, text)
                }
                reader.endArray()
            }
            BrinkStudioCache.Entry(words, null)
        }.getOrNull()
    }

    private val reader = Reader()

    suspend fun transcript(context: Context, episode: Episode): BrinkStudioCache.Entry? {
        val app = context.applicationContext
        if (!eligible(app, episode)) return null
        return reader.transcript(app, episode)
    }

    /** The prepared read only. Both policy and catalog requests obey the same network preference. */
    internal class Reader(
        private val connect: (String, Int) -> HttpURLConnection = ::open,
        private val canUseNetwork: (Context) -> Boolean = ::networkAllowed,
    ) {
        @Volatile private var knownPolicy: Policy? = null
        @Volatile private var policyCheckedAt = 0L
        @Volatile private var policyFresh = false

        private fun policy(context: Context, register: (HttpURLConnection) -> Unit): Policy {
            val known = knownPolicy ?: BrinkStorage.preferences(context, PREFS).getString(POLICY_KEY, null)?.let(::parsePolicy)
            if (!canUseNetwork(context)) return known ?: Policy.standard
            val now = System.currentTimeMillis()
            if (known != null && now - policyCheckedAt < if (policyFresh) POLICY_FRESH_MS else POLICY_RETRY_MS) return known
            policyCheckedAt = now
            val fetched = try {
                val connection = connect("$ENDPOINT/api/transcript/policy", POLICY_TIMEOUT_MS)
                register(connection)
                try {
                    if (connection.responseCode != 200) null
                    else connection.inputStream.use { BrinkBoundedFeedInputStream(it, MAX_POLICY_BYTES.toLong()).reader().readText() }
                        .let { raw -> parsePolicy(raw)?.also { BrinkStorage.preferences(context, PREFS).edit { putString(POLICY_KEY, raw) } } }
                } finally { connection.disconnect() }
            } catch (_: IOException) {
                null
            }
            policyFresh = fetched != null
            return (fetched ?: known ?: Policy.standard).also { knownPolicy = it }
        }

        suspend fun transcript(app: Context, episode: Episode): BrinkStudioCache.Entry? = cancellablePublisherRequest { register ->
            val scope = scope(episode.audio, episode.guid)
            val policy = policy(app, register)
            if (!policy.permitsPreparedRead(scope)) return@cancellablePublisherRequest null
            val version = policy.version(scope)
            val file = cacheFile(app, episode)
            BrinkStudioCache.read(file, scope, version)?.let { return@cancellablePublisherRequest it }

            fun fallback() = legacy(app, episode, scope, version)
            if (!canUseNetwork(app)) return@cancellablePublisherRequest fallback()
            fun read(): BrinkStudioCache.Entry? {
                val connection = connect(preparedUrl(scope, policy), READ_TIMEOUT_MS)
                register(connection)
                try {
                    when (val status = connection.responseCode) {
                        204 -> return null
                        200 -> Unit
                        else -> throw IOException("Prepared transcript unavailable (HTTP $status)")
                    }
                    val localTiming = connection.getHeaderField("X-Brink-Timing") == "local"
                    val catalog = connection.inputStream.use { parseCatalog(it) }
                        ?: throw IOException("Invalid prepared transcript")
                    if (!catalog.valid(scope)) throw IOException("Invalid prepared transcript")
                    return BrinkStudioCache.Entry(catalog.words, catalog.proof.takeUnless { localTiming })
                } finally { connection.disconnect() }
            }
            val entry = try {
                try { read() }
                catch (failure: IOException) {
                    // Match iOS's bounded retry for a dropped read. Misses, denials and bad catalogs never retry here.
                    if ((failure !is SocketTimeoutException && failure !is SocketException) || !canUseNetwork(app)) throw failure
                    read()
                }
            } catch (failure: IOException) {
                return@cancellablePublisherRequest fallback() ?: throw failure
            } ?: return@cancellablePublisherRequest fallback()

            try {
                BrinkStudioCache.write(file, scope, version, entry)
                val base = "transcript-cloud-${identity(episode)}"
                File(app.cacheDir, "$base.meta").delete()
                File(app.cacheDir, "$base.json").delete()
            } catch (_: IOException) { /* Cache is optional. */ }
            entry
        }
    }

    /** Removes cloud transcripts saved on this device. */
    fun clearCache(context: Context) {
        context.applicationContext.cacheDir.listFiles { file -> file.name.startsWith("transcript-cloud-") }.orEmpty().forEach(File::delete)
    }
}

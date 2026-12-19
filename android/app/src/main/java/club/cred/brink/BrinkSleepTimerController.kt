package club.cred.brink

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.media3.common.Player
import club.cred.brink.thirdparty.PocketCastsSleepTimerPolicy
import kotlinx.coroutines.*

/** Service-owned bedtime state. Idle has no ticking job, sensor or chapter requests. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class BrinkSleepTimerController(
    context: Context,
    private val player: Player,
    private val scope: CoroutineScope,
    private val pauseForSleep: () -> Unit,
    private val chaptersForEpisode: (suspend (String) -> List<Chapter>)? = null,
) : SensorEventListener {
    private val app = context.applicationContext
    private val notification = BrinkSleepTimerNotification(app)
    private val handler = Handler(Looper.getMainLooper())
    private var value = BrinkSleepTimerState()
    private var settings = BrinkSleepSettings()
    private var epoch = BrinkStorage.restoreEpoch()
    private var elapsedDeadline = 0L
    private var episodeId: String? = null
    private var lastCompletedId: String? = null
    private var chapterJob: Job? = null
    private var chapterTimeline: BrinkChapterTimeline? = null
    private var lastChapterStart: Long? = null
    private var finishingGeneration: String? = null
    private var originalGain: Float? = null
    private var closed = false
    private var sensors: SensorManager? = null
    private var observingShake = false
    private var lastShakeAt = Long.MIN_VALUE
    private var tone: ToneGenerator? = null
    private val fade = object : Runnable {
        override fun run() {
            if (!valid() || value.mode != BrinkSleepMode.Time) return
            val remaining = elapsedDeadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) { finish(); return }
            if (player.isPlaying) {
                val gain = originalGain ?: player.volume.also { originalGain = it }
                player.volume = gain * PocketCastsSleepTimerPolicy.fade(remaining)
            }
            handler.postDelayed(this, 100)
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!valid() || !value.active) return
            when (value.mode) {
                BrinkSleepMode.Time -> {
                    val remaining = elapsedDeadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) { finish(); return }
                    if (remaining <= PocketCastsSleepTimerPolicy.FADE_MS) {
                        handler.removeCallbacks(fade); handler.post(fade)
                        return
                    }
                    handler.postDelayed(this, (remaining - PocketCastsSleepTimerPolicy.FADE_MS).coerceAtLeast(100))
                }
                BrinkSleepMode.Chapters -> {
                    if (!player.isPlaying) return
                    checkChapter()
                    if (valid() && value.active && value.mode == BrinkSleepMode.Chapters && player.isPlaying) {
                        handler.postDelayed(this, 1_000)
                    }
                }
                BrinkSleepMode.Episodes, BrinkSleepMode.Off -> Unit
            }
        }
    }
    private fun scheduleTick() {
        handler.removeCallbacks(tick)
        if (!value.active) return
        when (value.mode) {
            BrinkSleepMode.Time -> handler.post(tick)
            BrinkSleepMode.Chapters -> if (player.isPlaying) handler.post(tick)
            BrinkSleepMode.Episodes, BrinkSleepMode.Off -> Unit
        }
    }
    private fun valid(): Boolean {
        if (closed) return false
        if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) {
            stopResources(); notification.cancel(); value = BrinkSleepTimerState(); return false
        }
        return true
    }
    fun blocksChapterJump() = value.active && value.mode == BrinkSleepMode.Chapters
    fun reload() {
        if (closed || BrinkStorage.restoring) return
        var next = runCatching { BrinkSleepStore.snapshot(app) }.getOrDefault(BrinkSleepTimerState())
        settings = runCatching { BrinkSleepStore.settings(app) }.getOrDefault(BrinkSleepSettings())
        if (finishingGeneration == next.generation && next.active) { updateShake(); return }
        // A boundary write may still be queued when another preference callback arrives.
        // Within one command generation counts only decrease and fallback never reverts.
        if (next.generation == value.generation && next.active && value.active) {
            if (value.mode == BrinkSleepMode.Episodes && next.mode == BrinkSleepMode.Chapters)
                next = next.copy(mode = BrinkSleepMode.Episodes, lastMode = BrinkSleepMode.Episodes)
            if (next.mode == value.mode && next.mode in setOf(BrinkSleepMode.Episodes, BrinkSleepMode.Chapters))
                next = next.copy(remainingCount = minOf(next.remainingCount, value.remainingCount))
        }
        val fresh = next.generation != value.generation || next.mode != value.mode || next.deadlineMs != value.deadlineMs
        if (fresh) {
            stopResources()
            finishingGeneration = null
            epoch = BrinkStorage.restoreEpoch()
            episodeId = player.currentMediaItem?.mediaId
            lastCompletedId = null
            lastChapterStart = null
            chapterTimeline = null
            if (next.mode == BrinkSleepMode.Time) elapsedDeadline = SystemClock.elapsedRealtime() +
                (next.deadlineMs - System.currentTimeMillis()).coerceAtLeast(0)
        }
        value = next
        notification.update(next, elapsedDeadline)
        if (value.active) {
            scheduleTick()
            if (value.mode == BrinkSleepMode.Chapters && chapterTimeline == null && chapterJob?.isActive != true) loadChapters()
        } else stopResources()
        updateShake()
    }
    fun onPlay() {
        if (!valid()) return
        if (player.currentPosition < 1_000) lastCompletedId = null
        if (value.mode == BrinkSleepMode.Time && elapsedDeadline <= SystemClock.elapsedRealtime()) finish(pauseOutput = false)
        else if (value.active && value.mode == BrinkSleepMode.Chapters) scheduleTick()
        val currentId = player.currentMediaItem?.mediaId
        if (settings.autoRestart && PocketCastsSleepTimerPolicy.canAutoRestart(value, System.currentTimeMillis(), currentId)) {
            val generation = value.generation
            val expectedEpoch = epoch
            BrinkPersistenceExecutor.mutate(app, expectedEpoch) {
                val latest = BrinkSleepStore.snapshot(app)
                if (latest.generation == generation && PocketCastsSleepTimerPolicy.canAutoRestart(latest, System.currentTimeMillis(), currentId))
                    BrinkSleepStore.restart(app)
            }
        }
    }
    fun onTransition(newEpisodeId: String?, reason: Int) {
        if (!valid()) return
        val previous = episodeId
        episodeId = newEpisodeId
        if (previous != null && previous != newEpisodeId) {
            // Only an episode that ended (or was marked played, which reports AUTO) uses up the count. In Chapters
            // mode, tapping Play on another episode used one up too, so a 1-chapter timer switched itself off unseen.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) consumeEnd(previous)
            chapterJob?.cancel(); chapterJob = null; chapterTimeline = null; lastChapterStart = null
        }
        if (value.mode == BrinkSleepMode.Chapters && value.active && chapterJob?.isActive != true && chapterTimeline == null) loadChapters()
    }
    fun onEnded() { if (valid()) player.currentMediaItem?.mediaId?.let(::consumeEnd) }
    private fun consumeEnd(id: String) {
        if (value.mode !in setOf(BrinkSleepMode.Episodes, BrinkSleepMode.Chapters) || lastCompletedId == id) return
        lastCompletedId = id
        consume(id)
    }
    private fun checkChapter() {
        val chapter = chapterTimeline?.at(player.currentPosition)?.current ?: return
        val previous = lastChapterStart
        lastChapterStart = chapter.startMs
        // Only playing on into the next chapter counts. Skipping back 30 s or to the previous chapter counted as a
        // finished chapter and paused within a second.
        if (previous != null && chapter.startMs > previous) consume(episodeId)
    }
    private fun consume(id: String?) {
        val next = PocketCastsSleepTimerPolicy.consume(value, System.currentTimeMillis(), id)
        if (!next.active) finish(id) else {
            val generation = value.generation
            value = next
            persist(generation) { current -> if (current.active) current.copy(remainingCount = next.remainingCount) else current }
        }
    }
    private fun finish(id: String? = episodeId, pauseOutput: Boolean = true) {
        if (!value.active) return
        val generation = value.generation
        // A newly committed user command wins even if its main-thread preference callback has
        // not run yet. Never let an old deadline stop a freshly extended/replaced timer.
        if (BrinkSleepStore.snapshot(app).generation != generation) { reload(); return }
        val finishedAt = if (value.mode == BrinkSleepMode.Time) minOf(System.currentTimeMillis(), value.deadlineMs) else System.currentTimeMillis()
        val next = PocketCastsSleepTimerPolicy.finish(value, finishedAt, id)
        finishingGeneration = generation
        value = next
        stopResources()
        notification.cancel()
        if (pauseOutput) pauseForSleep()
        persist(generation) { current -> if (current.active) next else current }
    }
    private fun persist(generation: String, transform: (BrinkSleepTimerState) -> BrinkSleepTimerState) {
        BrinkPersistenceExecutor.mutate(app, epoch) { BrinkSleepStore.update(app, generation, transform) }
    }
    private fun loadChapters() {
        val id = episodeId ?: player.currentMediaItem?.mediaId ?: return
        val generation = value.generation
        val expectedEpoch = epoch
        chapterJob = scope.launch {
            try {
                val chapters = chaptersForEpisode?.invoke(id) ?: run {
                    val episode = withContext(Dispatchers.IO) { BrinkCatalogStore.episode(app, id) }
                    if (episode == null) emptyList() else BrinkRepository(app).chapters(episode)
                }
                if (closed || expectedEpoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring ||
                    value.generation != generation || value.mode != BrinkSleepMode.Chapters || player.currentMediaItem?.mediaId != id) return@launch
                val duration = player.duration.coerceAtLeast(0)
                val timeline = BrinkChapterTimeline(chapters, duration)
                if (timeline.chapters.isEmpty()) { fallbackToEpisodes(generation); return@launch }
                chapterTimeline = timeline
                // A late first metadata response establishes a baseline; it does not consume a chapter.
                lastChapterStart = timeline.at(player.currentPosition).current?.startMs
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (!closed && expectedEpoch == BrinkStorage.restoreEpoch() && value.generation == generation && value.mode == BrinkSleepMode.Chapters)
                    fallbackToEpisodes(generation)
            }
        }
    }
    private fun fallbackToEpisodes(generation: String) {
        value = value.copy(mode = BrinkSleepMode.Episodes, lastMode = BrinkSleepMode.Episodes)
        persist(generation) { if (it.mode == BrinkSleepMode.Chapters) it.copy(mode = BrinkSleepMode.Episodes, lastMode = BrinkSleepMode.Episodes) else it }
        Toast.makeText(app, app.getString(R.string.brink_ui2_sleep_chapters_fallback), Toast.LENGTH_LONG).show()
    }
    private fun updateShake() {
        val shouldObserve = !closed && value.mode == BrinkSleepMode.Time && value.active && settings.shakeToRestart && !BrinkStorage.restoring
        if (shouldObserve && !observingShake) {
            val manager = sensors ?: app.getSystemService(SensorManager::class.java).also { sensors = it }
            val sensor = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            observingShake = sensor != null && manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        } else if (!shouldObserve && observingShake) { sensors?.unregisterListener(this); observingShake = false }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.values.size < 3 || !valid() || value.mode != BrinkSleepMode.Time || !settings.shakeToRestart) return
        val now = SystemClock.elapsedRealtime()
        if ((lastShakeAt != Long.MIN_VALUE && now - lastShakeAt < 3_000) ||
            !PocketCastsSleepTimerPolicy.shaken(event.values[0], event.values[1], event.values[2])) return
        lastShakeAt = now
        val generation = value.generation
        val expectedEpoch = epoch
        BrinkPersistenceExecutor.mutate(app, expectedEpoch) {
            val latest = BrinkSleepStore.snapshot(app)
            if (latest.generation != generation || latest.mode != BrinkSleepMode.Time) false else { BrinkSleepStore.restart(app); true }
        }.whenComplete { accepted, _ -> handler.post {
            if (!closed && accepted == true && expectedEpoch == BrinkStorage.restoreEpoch()) {
                reload(); confirmShake()
            }
        } }
    }
    private fun confirmShake() {
        // A short confirmation remains audible when the display is off; release its native resource.
        if (!BrinkExperience.soundsOnCached()) return
        runCatching {
            tone?.release()
            tone = ToneGenerator(AudioManager.STREAM_MUSIC, 30).also { it.startTone(ToneGenerator.TONE_PROP_BEEP, 120) }
            handler.postDelayed({ tone?.release(); tone = null }, 200)
        }
    }
    private fun restoreGain() { originalGain?.let { player.volume = it }; originalGain = null }
    private fun stopResources() {
        handler.removeCallbacks(tick); handler.removeCallbacks(fade)
        chapterJob?.cancel(); chapterJob = null
        if (observingShake) sensors?.unregisterListener(this)
        observingShake = false
        restoreGain()
    }
    fun onLibraryRestored() {
        stopResources(); notification.cancel(); value = BrinkSleepTimerState(); epoch = BrinkStorage.restoreEpoch()
        BrinkPersistenceExecutor.mutate(app, epoch) { BrinkSleepStore.cancel(app) }
    }
    fun close() { closed = true; stopResources(); notification.cancel(); handler.removeCallbacksAndMessages(null); tone?.release(); tone = null }
}

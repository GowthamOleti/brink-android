package club.cred.brink

import android.content.Context
import android.hardware.*
import kotlinx.coroutines.*

internal class FaceDownGesture {
    private var armed = false
    private var since: Long? = null
    fun accept(z: Float, at: Long): Boolean {
        if (z > 5f) armed = true
        if (!armed || z !in -11.5f..-8.5f) { since = null; return false }
        val start = since ?: at.also { since = it }
        if (at - start < 650L) return false
        armed = false
        since = null
        return true
    }
}

internal class BrinkFlipPause(context: Context, val pause: () -> Unit) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private var gesture: FaceDownGesture? = null
    fun watch(on: Boolean) {
        if (on == (gesture != null)) return
        if (!on) { manager.unregisterListener(this); gesture = null; return }
        val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        if (manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)) gesture = FaceDownGesture()
    }
    override fun onSensorChanged(event: SensorEvent) {
        if (gesture?.accept(event.values[2], event.timestamp / 1_000_000) == true) pause()
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}

internal object BrinkAutoMoments {
    private val signal = Regex("""(?i)\b(key (?:takeaway|lesson|insight)|remember this|my advice|the most important|here.s (?:the trick|how|what I learned)|the lesson (?:is|was)|rule of thumb|in summary|bottom line|what matters most|the first step|the real reason|I (?:learned|realized) that)\b""")
    private val promo = Regex("""(?i)\b(sponsor(?:ed)?|promo code|discount|checkout|subscribe|free trial|our partners|brought to you)\b""")
    fun select(id: String, cues: List<TranscriptCue>, check: () -> Unit = {}): List<Bookmark> {
        if (BrinkTranscriptSources.untimed(cues)) return emptyList()
        val results = mutableListOf<Bookmark>()
        var i = 0
        while (i < cues.size && results.size < 6) {
            check()
            val start = cues[i].startMs
            if (start < 0 || start - (results.lastOrNull()?.positionMs ?: -180_000L) < 180_000) { i++; continue }
            val text = buildString {
                do {
                    if (isNotEmpty()) append(' ')
                    append(cues[i++].text.take(800))
                } while (i < cues.size && cues[i].startMs - start in 0..15000 && length < 320 &&
                    cues[i].startMs - cues[i-1].endMs < 3000)
            }.trim()
            if (text.length < 30 || promo.containsMatchIn(text) || !signal.containsMatchIn(text)) continue
            results += Bookmark(id, start, excerpt = text.take(600), title = text.take(72).trimEnd())
        }
        return results
    }
}

/** The player owns capture, including when the activity is stopped. No cloud transcription is requested. */
internal class BrinkMomentCapture(private val app: Context, private val scope: CoroutineScope) {
    private var id: String? = null
    private var job: Job? = null
    private var moments = emptyList<Bookmark>()
    private var last = -1L
    private var epoch = 0L
    fun pause() { last = -1 }
    fun prepare(target: String?) {
        if (target == id && epoch == BrinkStorage.restoreEpoch()) return
        job?.cancel()
        moments = emptyList()
        last = -1
        id = target
        epoch = BrinkStorage.restoreEpoch()
        if (target == null) return
        job = scope.launch {
            try {
                moments = withContext(Dispatchers.IO) {
                    val episode = BrinkCatalogStore.preview(app, target) ?: return@withContext emptyList()
                    val cues = BrinkRepository(app).publisherTranscript(episode)
                    BrinkAutoMoments.select(target, cues) { ensureActive() }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Missing or unreadable publisher transcript. */ }
        }
    }
    fun tick(target: String?, position: Long) {
        if (target == null || target != id || epoch != BrinkStorage.restoreEpoch()) return
        val previous = last
        last = position
        if (previous < 0 || position - previous !in 1..12_000) return
        val hit = moments.firstOrNull { it.positionMs + 5000 in (previous + 1)..position } ?: return
        moments = moments - hit
        BrinkPersistenceExecutor.mutate(app, epoch) {
            val store = BrinkBookmarksStore(app)
            if (store.snapshot().none { it.episodeId == target && kotlin.math.abs(it.positionMs - hit.positionMs) < 30_000 }) store.add(hit)
        }
    }
}

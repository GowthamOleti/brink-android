package club.cred.brink

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Cover swatches survive restarts. They lived only in memory, so after every launch each row and page
 * waited for its cover to be decoded again (row accents two at a time) before taking its colours.
 * Revisited covers now colour on first draw. Keys are the in-memory cache's resource|url keys. The
 * file is bounded and is rewritten off the main thread a moment after the last change.
 */
internal object BrinkArtworkSwatchStore {
    private const val FILE = "artwork-swatches-v2"
    private const val WRITE_DELAY_MS = 2_000L
    private val lock = Any()
    private var file: File? = null
    private var capacity = 3_000
    @Volatile private var entries: LinkedHashMap<String, BrinkArtworkSwatch>? = null
    private var clearOnLoad = false
    private var writeScheduled = false
    private val writer = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "BrinkSwatches").apply { isDaemon = true } }

    /** Never touches disk; null until [get] or [put] has loaded the file. Safe in composition. */
    fun peek(key: String): BrinkArtworkSwatch? =
        if (entries == null) null else synchronized(lock) { entries?.get(key) }

    /**
     * Read the file on the store's own thread as the UI starts. [peek] colours a card's first frame only once the
     * file is loaded; without this every cold start drew neutral carousel cards, row tints and backdrop, then
     * popped in the saved colours.
     */
    fun warm(context: Context) {
        val app = context.applicationContext
        writer.execute { synchronized(lock) { load(app) } }
    }

    /** Call off the main thread: the first call reads the file. */
    fun get(context: Context, key: String): BrinkArtworkSwatch? = synchronized(lock) { load(context)[key] }

    fun put(context: Context, key: String, swatch: BrinkArtworkSwatch) {
        if (key.any { it == '\t' || it == '\n' || it == '\r' }) return
        synchronized(lock) {
            val loaded = load(context)
            loaded[key] = swatch
            while (loaded.size > capacity) loaded.remove(loaded.keys.first())
            if (!writeScheduled) {
                writeScheduled = true
                writer.schedule(::write, WRITE_DELAY_MS, TimeUnit.MILLISECONDS)
            }
        }
    }

    /** "Refresh all artwork" resamples colours too. */
    fun clear() = synchronized(lock) {
        entries?.clear()
        val target = file
        if (target != null) writer.execute { synchronized(lock) { target.delete() } } else clearOnLoad = true
    }

    private fun load(context: Context): LinkedHashMap<String, BrinkArtworkSwatch> {
        entries?.let { return it }
        val target = File(context.applicationContext.cacheDir, FILE).also { file = it }
        capacity = if (BrinkDeviceProfile.from(context).constrained) 1_000 else 3_000
        val loaded = LinkedHashMap<String, BrinkArtworkSwatch>(256, .75f, true)
        if (clearOnLoad) { target.delete(); clearOnLoad = false }
        else runCatching {
            target.forEachLine { line -> decode(line)?.let { (key, swatch) -> loaded[key] = swatch } }
        }
        while (loaded.size > capacity) loaded.remove(loaded.keys.first())
        entries = loaded
        return loaded
    }

    private fun write() {
        val (target, snapshot) = synchronized(lock) {
            writeScheduled = false
            (file ?: return) to entries.orEmpty().toList()
        }
        runCatching {
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.bufferedWriter().use { out ->
                snapshot.forEach { (key, swatch) ->
                    out.write(encode(key, swatch))
                    out.newLine()
                }
            }
            if (!temp.renameTo(target)) temp.delete()
        }
    }

    internal fun encode(key: String, swatch: BrinkArtworkSwatch): String = listOf(
        key, color(swatch.background), color(swatch.accent), color(swatch.stroke), color(swatch.source),
        edges(swatch.showEdges), edges(swatch.playerEdges), color(swatch.playerAmbient), color(swatch.dominant),
        swatch.aspectRatio.toString(),
    ).joinToString("\t")

    internal fun decode(line: String): Pair<String, BrinkArtworkSwatch>? = runCatching {
        val parts = line.split('\t')
        if (parts.size != 10) return null
        parts[0] to BrinkArtworkSwatch(background = color(parts[1])!!, accent = color(parts[2])!!, stroke = color(parts[3])!!,
            source = color(parts[4]), showEdges = edges(parts[5]), playerEdges = edges(parts[6]),
            playerAmbient = color(parts[7]), dominant = color(parts[8]), aspectRatio = parts[9].toFloat().takeIf { it.isFinite() && it > 0f } ?: 1f)
    }.getOrNull()

    private fun color(value: Color?): String = value?.let { Integer.toHexString(it.toArgb()) } ?: "-"
    private fun color(value: String): Color? = if (value == "-") null else Color(value.toLong(16).toInt())
    private fun edges(value: BrinkArtworkEdgeSample.Edges?): String = value?.let { color(it.top) + "," + color(it.bottom) } ?: "~"
    private fun edges(value: String): BrinkArtworkEdgeSample.Edges? = if (value == "~") null
        else value.split(',').takeIf { it.size == 2 }?.let { (top, bottom) -> BrinkArtworkEdgeSample.Edges(color(top), color(bottom)) }
}

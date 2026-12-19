package club.cred.brink

import android.graphics.Bitmap
import androidx.compose.runtime.MutableIntState
import coil3.memory.MemoryCache
import java.lang.ref.WeakReference

/** Only mounted palette consumers subscribe. Image completions cannot accumulate library IDs. */
internal object BrinkArtworkLoadSignals {
    private data class DisplayedArtwork(val bitmap: WeakReference<Bitmap>, val generation: Int)
    private val consumers = mutableMapOf<String, MutableSet<MutableIntState>>()
    private val imageKeys = LinkedHashMap<String, MemoryCache.Key>(256, .75f, true)
    private val displayed = LinkedHashMap<String, DisplayedArtwork>(96, .75f, true)

    fun key(resource: Int, url: String): String = "$resource|$url"
    fun placeholder(key: String): MemoryCache.Key? = imageKeys[key]
    fun displayedBitmap(key: String, generation: Int): Bitmap? = displayed[key]?.takeIf { it.generation == generation }?.bitmap?.get()
    fun subscribe(key: String, state: MutableIntState) { consumers.getOrPut(key) { mutableSetOf() }.add(state) }
    fun unsubscribe(key: String, state: MutableIntState) {
        consumers[key]?.let { values -> if (values.remove(state) && values.isEmpty()) consumers.remove(key) }
    }
    fun loaded(key: String, imageKey: MemoryCache.Key? = null, bitmap: Bitmap? = null, generation: Int = 0) {
        if (imageKey != null) {
            imageKeys[key] = imageKey
            if (imageKeys.size > 256) imageKeys.remove(imageKeys.keys.first())
        }
        if (bitmap != null && bitmap.config != Bitmap.Config.HARDWARE) {
            // Borrow the displayed bitmap without adding another owner outside Coil.
            displayed[key] = DisplayedArtwork(WeakReference(bitmap), generation)
            if (displayed.size > 96) displayed.remove(displayed.keys.first())
        }
        consumers[key]?.toList()?.forEach { it.intValue++ }
    }
}

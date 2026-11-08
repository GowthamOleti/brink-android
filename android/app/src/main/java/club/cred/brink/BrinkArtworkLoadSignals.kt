package club.cred.brink

import androidx.compose.runtime.MutableIntState

/** Only mounted palette consumers subscribe. Image completions cannot accumulate library IDs. */
internal object BrinkArtworkLoadSignals {
    private val consumers = mutableMapOf<String, MutableSet<MutableIntState>>()
    fun key(resource: Int, url: String): String = "$resource|$url"
    fun subscribe(key: String, state: MutableIntState) { consumers.getOrPut(key) { mutableSetOf() }.add(state) }
    fun unsubscribe(key: String, state: MutableIntState) {
        consumers[key]?.let { values -> if (values.remove(state) && values.isEmpty()) consumers.remove(key) }
    }
    fun loaded(key: String) { consumers[key]?.toList()?.forEach { it.intValue++ } }
}

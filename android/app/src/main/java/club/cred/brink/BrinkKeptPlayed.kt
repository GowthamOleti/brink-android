package club.cred.brink

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray

/**
 * iPhone "Keep Played Episodes": finished episodes stay in Up Next's "Earlier" group until removed.
 *
 * Android's live queue holds only upcoming episodes, and playback, autoplay, Android Auto and the notification all
 * read it, so played rows live apart from it: a short ordered list of ids, oldest finish first. It is one small
 * preference, written only when an episode finishes with the setting on, travels in backups and the sync document
 * beside the queue, and is replaced (never merged) on restore so a restored row can't appear twice.
 */
internal object BrinkKeptPlayedPolicy {
    /** iPhone keeps them all; a phone with little memory keeps the latest fifty. */
    const val MAX = 50

    /** [ids] move to the end in their order; an id already kept moves rather than repeats. */
    fun add(kept: List<String>, ids: List<String>): List<String> {
        val adding = ids.filter { it.isNotBlank() && it.length <= 4096 }.distinct()
        if (adding.isEmpty()) return kept
        val moving = adding.toHashSet()
        return (kept.filterNot { it in moving } + adding).takeLast(MAX)
    }

    fun remove(kept: List<String>, ids: Collection<String>): List<String> {
        val dropping = ids.toHashSet()
        return kept.filterNot { it in dropping }
    }

    /**
     * The rows the Earlier group shows: still played and not waiting or playing again. A kept episode that went
     * back into the queue, or is playing, shows there instead; marking one unplayed takes it out of Earlier.
     */
    fun visible(kept: List<String>, pending: Set<String>, currentId: String?, completed: Set<String>): List<String> =
        kept.filter { it != currentId && it !in pending && it in completed }

    /** A restore replaces the list: duplicates collapse, unknown episodes drop, newest [MAX] stay. */
    fun restore(rows: List<String>, known: (String) -> Boolean): List<String> =
        rows.filter { it.isNotBlank() && it.length <= 4096 }.distinct().filter(known).takeLast(MAX)

    fun encode(ids: List<String>): String = JSONArray(ids).toString()

    fun decode(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val rows = JSONArray(raw)
            List(rows.length()) { rows.optString(it) }.filter { it.isNotBlank() }.distinct().takeLast(MAX)
        }.getOrDefault(emptyList())
    }

    /** Backup rows, checked like the other id lists: text ids, at most a little over [MAX] entries. */
    fun validate(rows: JSONArray): List<String> {
        require(rows.length() <= MAX * 4) { "Too many kept played episodes" }
        return List(rows.length()) { index ->
            (rows.opt(index) as? String)?.takeIf { it.isNotBlank() && it.length <= 4096 }
                ?: throw IllegalArgumentException("Kept played episodes must be episode ids")
        }
    }
}

internal object BrinkKeptPlayed {
    const val KEY = "keptPlayed"
    /** Settings key of the switch; read directly so a finish doesn't decode every playback setting. */
    const val SETTING = "keepPlayedInUpNext"
    const val FIELD = "keptPlayed"

    private val changes = MutableStateFlow(0L)
    /** Bumped after each write so Up Next re-reads the list; the service and the screen share one process. */
    val version: StateFlow<Long> = changes.asStateFlow()

    private fun preferences(context: Context) = BrinkStorage.preferences(context.applicationContext, "brink-native")

    fun ids(context: Context): List<String> = BrinkKeptPlayedPolicy.decode(preferences(context).getString(KEY, null))

    fun enabled(context: Context): Boolean = preferences(context).getBoolean(SETTING, false)

    /** Called where an episode finishes, inside that write's transaction. Nothing happens with the setting off. */
    fun record(context: Context, ids: List<String>) {
        if (ids.isEmpty() || !enabled(context)) return
        write(context, BrinkKeptPlayedPolicy.add(ids(context), ids))
    }

    fun remove(context: Context, ids: Collection<String>) {
        if (ids.isEmpty()) return
        write(context, BrinkKeptPlayedPolicy.remove(ids(context), ids))
    }

    fun clear(context: Context) = write(context, emptyList())

    /** Put back a list an Undo saved, keeping anything finished since. */
    fun putBack(context: Context, previous: List<String>) {
        if (!enabled(context)) return
        write(context, BrinkKeptPlayedPolicy.add(previous, ids(context)))
    }

    /**
     * Restoring a file or an older Drive version replaces the list (absent: none). A sync document from a build
     * without the field leaves this phone's list alone.
     */
    fun restore(context: Context, rows: JSONArray?, replace: Boolean, known: (String) -> Boolean) {
        if (rows == null && !replace) return
        val restored = rows?.let { BrinkKeptPlayedPolicy.restore(BrinkKeptPlayedPolicy.validate(it), known) }.orEmpty()
        write(context, restored)
    }

    fun export(context: Context, portable: (String) -> Boolean): JSONArray = JSONArray(ids(context).filter(portable))

    private fun write(context: Context, value: List<String>) {
        val prefs = preferences(context)
        val before = prefs.getString(KEY, null)
        if (value.isEmpty()) {
            if (before == null) return
            check(prefs.commitChanges { remove(KEY) }) { "Up Next could not be saved" }
        } else {
            val encoded = BrinkKeptPlayedPolicy.encode(value)
            if (encoded == before) return
            check(prefs.commitChanges { putString(KEY, encoded) }) { "Up Next could not be saved" }
        }
        changes.update { it + 1 }
    }
}

/** iPhone Up Next "Selection Toolbar": what each action does on the bar; the bar maps them onto bulk actions. */
enum class BrinkUpNextToolbarAction { MoveToTop, MoveToBottom, Download, MarkPlayed, Archive, AddToPlaylist, Like, Remove }

/** Every action sits in exactly one list; up to [MAX_SHOWN] on the bar, the rest in More in their own order. */
data class BrinkUpNextToolbarLayout(val shown: List<BrinkUpNextToolbarAction>, val more: List<BrinkUpNextToolbarAction>) {
    val canAdd: Boolean get() = shown.size < MAX_SHOWN

    fun moveToMore(action: BrinkUpNextToolbarAction) = if (action !in shown) this else normalized(shown - action, listOf(action) + more)
    fun moveToBar(action: BrinkUpNextToolbarAction) = if (action !in more || !canAdd) this else normalized(shown + action, more - action)
    fun moveShown(action: BrinkUpNextToolbarAction, delta: Int) = normalized(BrinkOrderedChoices.move(shown, action, delta), more)
    fun moveMore(action: BrinkUpNextToolbarAction, delta: Int) = normalized(shown, BrinkOrderedChoices.move(more, action, delta))

    companion object {
        /** Three buttons plus More fit the narrowest phone without cutting their labels. */
        const val MAX_SHOWN = 3
        /** The queue equivalent of Play next is moving the chosen episodes to the top. */
        val Standard = BrinkUpNextToolbarLayout(
            listOf(BrinkUpNextToolbarAction.Download, BrinkUpNextToolbarAction.MoveToTop, BrinkUpNextToolbarAction.AddToPlaylist),
            listOf(BrinkUpNextToolbarAction.MoveToBottom, BrinkUpNextToolbarAction.MarkPlayed, BrinkUpNextToolbarAction.Archive,
                BrinkUpNextToolbarAction.Like, BrinkUpNextToolbarAction.Remove))

        /** Drops repeats, caps the bar (overflow goes to the front of More), and appends actions a newer build added. */
        fun normalized(shown: List<BrinkUpNextToolbarAction>, more: List<BrinkUpNextToolbarAction>): BrinkUpNextToolbarLayout {
            val unique = shown.distinct()
            val bar = unique.take(MAX_SHOWN)
            val placed = bar.toHashSet()
            val rest = (unique.drop(MAX_SHOWN) + more + BrinkUpNextToolbarAction.entries).filter { placed.add(it) }
            return BrinkUpNextToolbarLayout(bar, rest)
        }

        fun decode(shown: String?, more: String?): BrinkUpNextToolbarLayout =
            if (shown == null) Standard else normalized(names(shown), names(more))

        internal fun decode(shown: List<String>?, more: List<String>?): BrinkUpNextToolbarLayout =
            if (shown == null) Standard else normalized(shown.mapNotNull(::named), more.orEmpty().mapNotNull(::named))

        private fun names(raw: String?): List<BrinkUpNextToolbarAction> =
            raw.orEmpty().split(',').mapNotNull(::named)

        private fun named(name: String) = BrinkUpNextToolbarAction.entries.firstOrNull { it.name == name }
    }
}

/** iPhone "Apply to All Podcasts" / "Reset Playback Settings": which show settings follow the app-wide defaults. */
internal object BrinkPlaybackOverrides {
    /** Speed, trim, boost and skip intervals; how a show lists, downloads or alerts is left alone. */
    fun cleared(value: BrinkShowPreferences): BrinkShowPreferences {
        val defaults = BrinkShowPreferences()
        return value.copy(customPlayback = false, speed = defaults.speed, skipSilence = false, volumeBoost = false,
            trimMode = BrinkTrimMode.Off, customSkipIntervals = false,
            skipBackSeconds = defaults.skipBackSeconds, skipForwardSeconds = defaults.skipForwardSeconds)
    }

    fun differs(value: BrinkShowPreferences): Boolean = cleared(value) != value

    fun count(shows: Map<String, BrinkShowPreferences>): Int = shows.values.count(::differs)

    /** Reset also returns the defaults themselves to how Brink ships. */
    fun factory(value: BrinkPlaybackSettings): BrinkPlaybackSettings {
        val defaults = BrinkPlaybackSettings()
        return value.copy(speed = defaults.speed, trimMode = defaults.trimMode, volumeBoost = defaults.volumeBoost,
            skipBackSeconds = defaults.skipBackSeconds, skipForwardSeconds = defaults.skipForwardSeconds,
            episodeRowDefault = defaults.episodeRowDefault)
    }
}

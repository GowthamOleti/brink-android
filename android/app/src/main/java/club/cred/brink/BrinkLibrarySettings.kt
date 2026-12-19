package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class BrinkLibraryLayout(val label: String, val columns: Int) {
    LargeGrid("Large grid", 2), SmallGrid("Small grid", 3), DenseGrid("Dense grid", 4), List("List", 1)
}
// Shelf is the serialized name for the Shows view in preferences and portable backups.
enum class BrinkLibraryPresentation { Folders, Shelf }
enum class BrinkLibrarySort(val label: String) {
    Name("Name"), LatestRelease("Latest release"), RecentlyPlayed("Recently played"), DateFollowed("Date followed"), Custom("Custom order")
}
/** Bookmark orders, remembered separately in the library, show and episode contexts. */
/** iPhone bookmark orders: [Timestamp] is the moment's position alone; [Episode] is show A–Z, newest episode first. */
enum class BrinkBookmarkSort(val label: String) {
    Newest("Newest saved"), Oldest("Oldest saved"), Timestamp("Episode position"), Episode("Episode");
    companion object {
        /** Inside one episode, Episode would only repeat Timestamp. */
        val withinEpisode = listOf(Newest, Oldest, Timestamp)
    }
}
enum class BrinkLibraryBadge(val label: String) {
    Off("Off"), Count("Unplayed count"), Unfinished("Unfinished episodes"), Latest("New episode dot")
}
enum class BrinkThemeMode(val label: String) { System("Follow system"), Light("Light"), Dark("Dark") }
enum class BrinkBottomPlayerStyle { Strip, Classic }
/** Files sort orders (Pocket Casts cloudSortOrder). */
enum class BrinkFilesSort(val label: String) { Newest("Newest added"), Oldest("Oldest added"), TitleAscending("Title A–Z"), TitleDescending("Title Z–A"), Shortest("Shortest"), Longest("Longest") }
/** Where episode artwork may replace the show's artwork (Pocket Casts artwork configuration). */
enum class BrinkArtworkSurface(val label: String) { Home("Home"), Player("Player and mini-player"), UpNext("Up Next"), Lists("Episode lists and pages") }

data class BrinkReminderSettings(val enabled: Boolean = false, val hour: Int = 8, val minute: Int = 0) {
    fun validated() = apply { require(hour in 0..23 && minute in 0..59) { "Invalid listening reminder time" } }
}

/**
 * Library, appearance and region choices. [customOrder] and [followedAt] hold show IDs only and are
 * bounded; this is not read on the playback path.
 */
data class BrinkLibrarySettings(
    val layout: BrinkLibraryLayout = BrinkLibraryLayout.SmallGrid,
    val sort: BrinkLibrarySort = BrinkLibrarySort.LatestRelease,
    val badge: BrinkLibraryBadge = BrinkLibraryBadge.Unfinished,
    val customOrder: List<String> = emptyList(),
    val folderSorts: Map<String, BrinkLibrarySort> = emptyMap(),
    val followedAt: Map<String, Long> = emptyMap(),
    val showArchived: Boolean = false,
    val episodeArtwork: Set<BrinkArtworkSurface> = BrinkArtworkSurface.entries.toSet(),
    val theme: BrinkThemeMode = BrinkThemeMode.System,
    val darkUpNext: Boolean = false,
    /** Two-letter Apple directory storefront; blank follows the device region. */
    val region: String = "",
    /** Periodic feed refresh for alerts, automatic Up Next and automatic downloads. */
    val backgroundRefresh: Boolean = true,
    val filesSort: BrinkFilesSort = BrinkFilesSort.Newest,
    /** Remove an imported file once it has been played to the end. */
    val deleteFileAfterPlaying: Boolean = false,
    val bookmarkSortLibrary: BrinkBookmarkSort = BrinkBookmarkSort.Newest,
    val bookmarkSortEpisode: BrinkBookmarkSort = BrinkBookmarkSort.Timestamp,
    /** Optional folder colour index into [BrinkFolderColors.palette]; absent folders stay monochrome. */
    val folderColors: Map<String, Int> = emptyMap(),
    val bookmarkSortShow: BrinkBookmarkSort = BrinkBookmarkSort.Newest,
    val bookmarkSortPlayer: BrinkBookmarkSort = BrinkBookmarkSort.Timestamp,
    val notifyRefresh: Boolean = false,
    val reminder: BrinkReminderSettings = BrinkReminderSettings(),
    val hidePlayedPodcasts: Boolean = false,
    val addImportedFilesToQueue: Boolean = false,
    val collectDetailedStats: Boolean = true,
    val carShowPlayed: Boolean = false,
    val inbox: BrinkInboxSettings = BrinkInboxSettings(),
    val presentation: BrinkLibraryPresentation = BrinkLibraryPresentation.Folders,
    val bottomPlayerStyle: BrinkBottomPlayerStyle = BrinkBottomPlayerStyle.Classic,
    /** Palette indices keyed by the manual or smart playlist's grid key. */
    val playlistFolderColors: Map<String, Int> = emptyMap(),
    val playlistStartersInitialized: Boolean = false,
    /** "Open Brink to" (iPhone brink.launch.defaultTab): a primary [BrinkTab] id; Inbox by default. */
    val launchTab: Int = 0,
) {
    fun validated(): BrinkLibrarySettings = apply {
        reminder.validated()
        inbox.validated()
        require(launchTab in LAUNCH_TABS) { "Invalid launch page" }
        require(customOrder.size <= MAX_SHOWS && customOrder.distinct().size == customOrder.size && customOrder.all(::validId)) { "Invalid custom order" }
        require(folderSorts.size <= MAX_SHOWS && folderSorts.keys.all(::validId)) { "Invalid folder sorts" }
        require(followedAt.size <= MAX_SHOWS && followedAt.keys.all(::validId) && followedAt.values.all { it >= 0 }) { "Invalid follow dates" }
        require(region.isEmpty() || region.matches(Regex("[a-z]{2}"))) { "Invalid region" }
        require(folderColors.size <= MAX_SHOWS && folderColors.all { (id, index) -> validId(id) && index in BrinkFolderColors.palette.indices }) { "Invalid folder colour" }
        require(playlistFolderColors.size <= MAX_PLAYLIST_COLORS && playlistFolderColors.all { (key, index) ->
            (key.startsWith("manual:") || key.startsWith("smart:")) &&
                validId(key.substringAfter(':')) && index in BrinkFolderColors.palette.indices
        }) { "Invalid playlist folder colour" }
    }

    internal fun withPlaylistFolderColor(key: String, color: Int?): BrinkLibrarySettings =
        copy(playlistFolderColors = if (color == null) playlistFolderColors - key else playlistFolderColors + (key to color))

    /**
     * Directory storefront actually used. A chosen region always wins. Blank ("Device region") follows where the phone
     * is: network country, then SIM, then locale, limited to Apple-served storefronts. India (the previous fixed
     * value) is the last resort.
     */
    fun storefront(locale: Locale = Locale.getDefault(), network: String? = BrinkDeviceCountry.network,
        sim: String? = BrinkDeviceCountry.sim): String = region.ifEmpty {
        BrinkStorefrontCountry.resolve(network, sim, locale.country)
    }
    companion object {
        const val MAX_SHOWS = 5_000
        /** Inbox, Up Next, Playlists, Library, Search: the iPhone order. */
        val LAUNCH_TABS = listOf(0, 1, 5, 2, 3)
        private const val MAX_PLAYLIST_COLORS = 10_500
        private fun validId(id: String) = id.isNotBlank() && id.length <= 4096
    }
}

internal object BrinkLibrarySettingsCodec {
    fun encode(value: BrinkLibrarySettings): JSONObject = JSONObject().put("version", 1)
        .put("layout", value.layout.name).put("sort", value.sort.name).put("badge", value.badge.name)
        .put("presentation", value.presentation.name)
        .put("bottomPlayerStyle", value.bottomPlayerStyle.name)
        .put("customOrder", JSONArray(value.customOrder))
        .put("folderSorts", JSONObject().apply { value.folderSorts.toSortedMap().forEach { (id, sort) -> put(id, sort.name) } })
        .put("followedAt", JSONObject().apply { value.followedAt.toSortedMap().forEach { (id, at) -> put(id, at) } })
        .put("showArchived", value.showArchived).put("episodeArtwork", JSONArray(value.episodeArtwork.map { it.name }.sorted()))
        .put("theme", value.theme.name).put("darkUpNext", value.darkUpNext).put("region", value.region)
        .put("backgroundRefresh", value.backgroundRefresh).put("filesSort", value.filesSort.name).put("deleteFileAfterPlaying", value.deleteFileAfterPlaying)
        .put("bookmarkSortLibrary", value.bookmarkSortLibrary.name).put("bookmarkSortEpisode", value.bookmarkSortEpisode.name)
        .put("bookmarkSortShow", value.bookmarkSortShow.name)
        .put("bookmarkSortPlayer", value.bookmarkSortPlayer.name)
        .put("notifyRefresh", value.notifyRefresh)
        .put("hidePlayedPodcasts", value.hidePlayedPodcasts).put("addImportedFilesToQueue", value.addImportedFilesToQueue)
        .put("collectDetailedStats", value.collectDetailedStats).put("carShowPlayed", value.carShowPlayed)
        .put("inbox", BrinkInboxSettingsCodec.encode(value.inbox))
        .put("reminder", JSONObject().put("enabled", value.reminder.enabled).put("hour", value.reminder.hour).put("minute", value.reminder.minute))
        .put("folderColors", JSONObject().apply { value.folderColors.toSortedMap().forEach { (id, index) -> put(id, index) } })
        .put("playlistFolderColors", JSONObject().apply { value.playlistFolderColors.toSortedMap().forEach { (key, index) -> put(key, index) } })
        .put("playlistStartersInitialized", value.playlistStartersInitialized)
        .put("launchTab", value.launchTab)

    /** Strict for backups; unknown enum names and malformed rows are rejected rather than guessed. */
    fun decode(json: JSONObject, knownShow: (String) -> Boolean = { true }): BrinkLibrarySettings {
        require(json.optInt("version", 1) == 1) { "Unsupported library settings" }
        fun text(key: String, fallback: String) = if (!json.has(key)) fallback else json.opt(key) as? String ?: throw IllegalArgumentException("Library setting $key must be text")
        fun flag(key: String, fallback: Boolean) = if (!json.has(key)) fallback else json.opt(key) as? Boolean ?: throw IllegalArgumentException("Library setting $key must be true or false")
        fun array(key: String): List<String> = if (!json.has(key)) emptyList() else (json.opt(key) as? JSONArray ?: throw IllegalArgumentException("Library setting $key must be a list")).let { rows ->
            require(rows.length() <= BrinkLibrarySettings.MAX_SHOWS) { "Library setting $key is too long" }
            List(rows.length()) { rows.opt(it) as? String ?: throw IllegalArgumentException("Library setting $key must list text") }
        }
        fun obj(key: String): JSONObject = if (!json.has(key)) JSONObject() else json.opt(key) as? JSONObject ?: throw IllegalArgumentException("Library setting $key must be an object")
        val sorts = obj("folderSorts").let { rows -> rows.keys().asSequence().associateWith { BrinkLibrarySort.valueOf(rows.get(it) as? String ?: throw IllegalArgumentException("Invalid folder sort")) } }
        val followed = obj("followedAt").let { rows -> rows.keys().asSequence().filter(knownShow).associateWith {
            (rows.get(it) as? Number)?.toLong()?.takeIf { at -> at >= 0 } ?: throw IllegalArgumentException("Invalid follow date") } }
        val artwork = if (!json.has("episodeArtwork")) BrinkArtworkSurface.entries.toSet() else array("episodeArtwork").map(BrinkArtworkSurface::valueOf).toSet()
        val reminder = obj("reminder").let { row ->
            fun integer(key: String, fallback: Int): Int = if (!row.has(key)) fallback else (row.opt(key) as? Number)?.let {
                it.toInt().takeIf { value -> value.toDouble() == it.toDouble() }
            } ?: throw IllegalArgumentException("Invalid reminder $key")
            BrinkReminderSettings(if (!row.has("enabled")) false else row.opt("enabled") as? Boolean ?: throw IllegalArgumentException("Invalid reminder switch"),
                integer("hour", 8), integer("minute", 0)).validated()
        }
        return BrinkLibrarySettings(BrinkLibraryLayout.valueOf(text("layout", BrinkLibraryLayout.SmallGrid.name)),
            BrinkLibrarySort.valueOf(text("sort", BrinkLibrarySort.LatestRelease.name)), BrinkLibraryBadge.valueOf(text("badge", BrinkLibraryBadge.Unfinished.name)),
            array("customOrder").filter(knownShow).distinct(), sorts, followed, flag("showArchived", false), artwork,
            BrinkThemeMode.valueOf(text("theme", BrinkThemeMode.System.name)), flag("darkUpNext", false), text("region", ""),
            flag("backgroundRefresh", true), BrinkFilesSort.valueOf(text("filesSort", BrinkFilesSort.Newest.name)),
            flag("deleteFileAfterPlaying", false), BrinkBookmarkSort.valueOf(text("bookmarkSortLibrary", BrinkBookmarkSort.Newest.name)),
            BrinkBookmarkSort.valueOf(text("bookmarkSortEpisode", BrinkBookmarkSort.Timestamp.name)),
            obj("folderColors").let { rows -> rows.keys().asSequence().associateWith { id ->
                (rows.get(id) as? Number)?.toInt()?.takeIf { it in BrinkFolderColors.palette.indices } ?: throw IllegalArgumentException("Invalid folder colour") } },
            BrinkBookmarkSort.valueOf(text("bookmarkSortShow", BrinkBookmarkSort.Newest.name)),
            BrinkBookmarkSort.valueOf(text("bookmarkSortPlayer", text("bookmarkSortEpisode", BrinkBookmarkSort.Timestamp.name))),
            flag("notifyRefresh", false), reminder, flag("hidePlayedPodcasts", false), flag("addImportedFilesToQueue", false),
            flag("collectDetailedStats", true), flag("carShowPlayed", false), BrinkInboxSettingsCodec.decode(obj("inbox")),
            BrinkLibraryPresentation.valueOf(text("presentation", BrinkLibraryPresentation.Folders.name)),
            BrinkBottomPlayerStyle.valueOf(text("bottomPlayerStyle", BrinkBottomPlayerStyle.Classic.name)),
            obj("playlistFolderColors").let { rows -> rows.keys().asSequence().associateWith { key ->
                (rows.get(key) as? Number)?.let { index -> index.toInt().takeIf { it.toDouble() == index.toDouble() } }
                    ?: throw IllegalArgumentException("Invalid playlist folder colour")
            } }, flag("playlistStartersInitialized", false),
            // An unknown page (a newer build's choice) falls back to the Inbox rather than failing the restore.
            ((if (json.has("launchTab")) json.opt("launchTab") as? Number else null)?.toInt() ?: 0)
                .takeIf { it in BrinkLibrarySettings.LAUNCH_TABS } ?: 0).validated()
    }
}

/** One small record in brink-native. Read on the persistence worker; the UI keeps the last snapshot. */
internal class BrinkLibrarySettingsStore(context: Context) {
    private val preferences = BrinkStorage.preferences(context.applicationContext, "brink-native")
    // The launch settings read builds a store on a worker, so the one-time telephony read stays off the main thread.
    init { BrinkDeviceCountry.prime(context) }
    fun snapshot(): BrinkLibrarySettings = preferences.getString(KEY, null)?.let { raw ->
        runCatching { BrinkLibrarySettingsCodec.decode(JSONObject(raw)) }.getOrNull()
    } ?: BrinkLibrarySettings()
    fun save(value: BrinkLibrarySettings) {
        check(preferences.commitChanges { putString(KEY, BrinkLibrarySettingsCodec.encode(value.validated()).toString()) }) { "Library settings could not be saved" }
    }
    /** The Discover/search region without decoding the whole settings document on each search keystroke. */
    fun storefront(): String {
        val raw = preferences.getString(KEY, null)
        val locale = Locale.getDefault()
        storefrontMemo?.takeIf { it.raw == raw && it.locale == locale }?.let { return it.storefront }
        val settings = raw?.let { runCatching { BrinkLibrarySettingsCodec.decode(JSONObject(it)) }.getOrNull() } ?: BrinkLibrarySettings()
        return settings.storefront(locale).also { storefrontMemo = StorefrontMemo(raw, locale, it) }
    }
    private data class StorefrontMemo(val raw: String?, val locale: Locale, val storefront: String)
    companion object {
        const val KEY = "librarySettings"
        @Volatile private var storefrontMemo: StorefrontMemo? = null
    }
}

internal data class BrinkLibraryShowFacts(
    val latestRelease: Long, val lastPlayed: Long, val unplayed: Int, val newestUnplayed: Boolean, val unfinished: Int = 0,
    /** Unplayed episodes released inside the Inbox window (iPhone's "New episodes" badge); all unplayed without one. */
    val recentUnplayed: Int = unplayed,
)

internal data class BrinkGenreFolder(val key: String?, val name: String?, val shows: List<Show>)

internal object BrinkLibraryPolicy {
    fun hasFewFollowedShows(followed: Set<String>): Boolean =
        (followed.size - if ("local-files" in followed) 1 else 0) in 1..3

    /** Empty/new feeds stay visible. Inspect saved IDs, including episodes beyond the UI preview window. */
    fun hasOnlyPlayedEpisodes(ids: Sequence<String>, completed: Set<String>, archived: Set<String>, checkCurrent: () -> Unit = {}): Boolean {
        var found = false
        for (id in ids) {
            checkCurrent(); found = true
            if (id !in completed && id !in archived) return false
        }
        return found
    }
    fun facts(show: Show, completed: Set<String>, archived: Set<String>, lastPlayedByEpisode: Map<String, Long>,
        resumes: Map<String, ListeningEntry> = emptyMap()): BrinkLibraryShowFacts =
        facts(show.episodes.asSequence().map { it.id to it.publishedAt }, completed, archived, lastPlayedByEpisode, resumes)

    fun facts(rows: Sequence<Pair<String, Long>>, completed: Set<String>, archived: Set<String>, lastPlayedByEpisode: Map<String, Long>,
        resumes: Map<String, ListeningEntry>, recentSince: Long = Long.MIN_VALUE): BrinkLibraryShowFacts {
        var latest = 0L; var played = 0L; var unplayed = 0; var unfinished = 0; var recent = 0
        var newestId: String? = null
        var newestDate = Long.MIN_VALUE
        for ((id, published) in rows) {
            if (published > latest) latest = published
            lastPlayedByEpisode[id]?.let { if (it > played) played = it }
            if (id !in completed && id !in archived) {
                unplayed++
                if (published <= 0 || published >= recentSince) recent++
                if ((resumes[id]?.positionMs ?: 0L) > 0) unfinished++
            }
            if (newestId == null || published > newestDate) { newestId = id; newestDate = published }
        }
        val newestUnplayed = newestId != null && newestId !in completed && newestId !in archived
        return BrinkLibraryShowFacts(latest, played, unplayed, newestUnplayed, unfinished, recent)
    }
    /** A dot for an unplayed latest episode; [NEW_BADGE] (shown as "NEW") when it came out in the last seven days, as on iPhone. */
    fun badge(type: BrinkLibraryBadge, facts: BrinkLibraryShowFacts, now: Long? = null): String? = when (type) {
        BrinkLibraryBadge.Off -> null
        BrinkLibraryBadge.Count -> badgeCount(facts.recentUnplayed)
        BrinkLibraryBadge.Unfinished -> badgeCount(facts.unfinished)
        BrinkLibraryBadge.Latest -> if (!facts.newestUnplayed) null
            else if (now != null && facts.latestRelease > 0 && now - facts.latestRelease < 7 * 86_400_000L) NEW_BADGE else ""
    }
    const val NEW_BADGE = "new"
    private fun badgeCount(count: Int): String? = count.takeIf { it > 0 }?.let { if (it > 99) "99+" else it.toString() }
    fun sort(shows: List<Show>, sort: BrinkLibrarySort, settings: BrinkLibrarySettings, facts: (Show) -> BrinkLibraryShowFacts): List<Show> {
        val byName = compareBy<Show> { it.title.lowercase(Locale.ROOT) }.thenBy { it.id }
        return when (sort) {
            BrinkLibrarySort.Name -> shows.sortedWith(byName)
            BrinkLibrarySort.LatestRelease -> shows.sortedWith(compareByDescending<Show> { facts(it).latestRelease }.then(byName))
            BrinkLibrarySort.RecentlyPlayed -> shows.sortedWith(compareByDescending<Show> { facts(it).lastPlayed }.then(byName))
            // Shows followed before dates were recorded sort by name after dated follows.
            BrinkLibrarySort.DateFollowed -> shows.sortedWith(compareByDescending<Show> { settings.followedAt[it.id] ?: 0L }.then(byName))
            BrinkLibrarySort.Custom -> {
                val index = settings.customOrder.withIndex().associate { it.value to it.index }
                shows.sortedWith(compareBy<Show> { index[it.id] ?: Int.MAX_VALUE }.then(byName))
            }
        }
    }
    /** Custom order covers every followed show; new follows join the end. */
    fun customOrder(settings: BrinkLibrarySettings, followedInOrder: List<String>): List<String> {
        val known = followedInOrder.toSet()
        val kept = settings.customOrder.filter { it in known }
        val keptIds = kept.toHashSet()
        return kept + followedInOrder.filterNot(keptIds::contains)
    }
    /** Custom assignments take precedence. Each remaining show belongs to its primary genre. */
    fun automaticFolders(followed: List<Show>, folders: List<BrinkFolder>): List<BrinkGenreFolder> {
        val filed = folders.flatMapTo(HashSet()) { it.showIds }
        val groups = HashMap<String?, Pair<String?, MutableList<Show>>>()
        for (show in followed) {
            if (show.id in filed || show.id == "local-files") continue
            val genre = show.genres.firstNotNullOfOrNull(BrinkShowGenres::label)
                ?: BrinkShowGenres.label(show.category.substringBefore('/'))
            val key = genre?.lowercase(Locale.ROOT)
            groups.getOrPut(key) { genre to mutableListOf() }.second.add(show)
        }
        return groups.map { (key, group) -> BrinkGenreFolder(key, group.first, group.second) }
            .sortedWith(compareBy<BrinkGenreFolder> { it.key == null }.thenBy { it.key })
    }
}

/** Apple directory storefronts offered in Settings; blank means the device region. */
internal object BrinkRegions {
    val codes = listOf(
        "ar", "au", "br", "ca", "cn", "de", "dk", "es", "fi", "fr", "gb", "id", "ie", "il", "in", "it",
        "jp", "kr", "mx", "my", "nl", "no", "nz", "ph", "pl", "pt", "ru", "sa", "se", "sg", "th", "tr",
        "tw", "ua", "us", "vn", "za",
    )
    fun label(code: String): String = if (code.isEmpty()) "Device region" else Locale("", code.uppercase(Locale.ROOT)).displayCountry.ifBlank { code.uppercase(Locale.ROOT) }
}

internal object BrinkRefreshPolicy {
    /** Background workers skip feed refresh when the listener turned it off; manual refresh always works. */
    fun backgroundAllowed(context: Context): Boolean = runCatching { BrinkLibrarySettingsStore(context).snapshot().backgroundRefresh }.getOrDefault(true)
}

/** Pocket Casts folder colours. Opt-in per folder; Brink chrome stays monochrome when none is chosen. */
internal object BrinkFolderColors {
    val palette: List<Long> = listOf(0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047, 0xFF00897B, 0xFF1E88E5, 0xFF8E24AA, 0xFFD81B60)
    val names = listOf("Red", "Orange", "Yellow", "Green", "Teal", "Blue", "Purple", "Pink")
}

/** Widget wallpaper colours (Android 12+), opt-in and device-local: a plain flag so widget renders stay cheap. */
internal object BrinkWidgetColors {
    private const val KEY = "widgetDynamicColor"
    fun enabled(context: Context): Boolean = android.os.Build.VERSION.SDK_INT >= 31 &&
        BrinkStorage.preferences(context, "brink-native").getBoolean(KEY, false)
    fun set(context: Context, value: Boolean) { check(BrinkStorage.preferences(context, "brink-native").commitChanges { putBoolean(KEY, value) }) }
}

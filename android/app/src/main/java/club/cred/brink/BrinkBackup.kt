package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

/** Validates the complete restore document before any preference or catalog write. */
class BrinkBackup(context: Context, private val repository: BrinkRepository) {
    private val audioDirectory = File(context.filesDir, "audio")
    fun validate(json: JSONObject) {
        validateDocument(json, audioDirectory)
        repository.decodeShows(json.getJSONArray("catalog"))
    }

    companion object {
        internal fun validateCatalogRow(header: JSONObject, episode: JSONObject?, audioDirectory: File, cloudAudio: Boolean = false) {
            val show = JSONObject()
            header.keys().forEach { key -> if (key != "episodes") show.put(key, header.get(key)) }
            show.put("episodes", JSONArray().apply { if (episode != null) put(episode) })
            val skeleton = JSONObject().put("format", "brink-android").put("version", 1).put("catalog", JSONArray().put(show))
            for (key in listOf("liked", "followed", "queue", "bookmarks", "playlists")) skeleton.put(key, JSONArray())
            skeleton.put("progress", JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0))
            validateDocument(skeleton, audioDirectory, cloudAudio = cloudAudio)
        }
        private fun fail(path: String, reason: String): Nothing = throw IllegalArgumentException("Invalid backup: $path $reason")
        private fun text(obj: JSONObject, key: String, path: String, max: Int = 4096, required: Boolean = true): String {
            val value = obj.opt(key)
            if (value == null && !required) return ""
            if (value !is String || value.length > max || (required && value.isBlank())) fail(path, "must be text within $max characters")
            return value
        }
        private fun number(obj: JSONObject, key: String, path: String, max: Long = Long.MAX_VALUE, required: Boolean = true): Long {
            val value = obj.opt(key)
            if (value == null && !required) return 0
            if (value !is Number || !value.toDouble().isFinite() || value.toDouble() < 0 || value.toDouble() > max.toDouble() || value.toDouble() != value.toLong().toDouble()) fail(path, "must be a nonnegative whole number")
            return value.toLong()
        }
        private fun array(obj: JSONObject, key: String, path: String, max: Int = 100_000, required: Boolean = true): JSONArray {
            val value = obj.opt(key)
            if (value == null && !required) return JSONArray()
            if (value !is JSONArray || value.length() > max) fail(path, "must be a list with at most $max items")
            return value
        }
        private fun obj(rows: JSONArray, index: Int, path: String): JSONObject = rows.opt(index) as? JSONObject ?: fail(path, "must be an object")
        private fun flag(root: JSONObject, key: String) { if (root.has(key) && root.opt(key) !is Boolean) fail(key, "must be true or false") }
        private fun remote(value: String, path: String, optional: Boolean = false) {
            if (value.isBlank() && optional) return
            val uri = try { URI(value) } catch (_: Exception) { fail(path, "contains an invalid URL") }
            if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) fail(path, "must contain an HTTP or HTTPS URL")
        }
        private fun strings(rows: JSONArray, path: String, maxLength: Int = 4096): List<String> = (0 until rows.length()).map { index ->
            val value = rows.opt(index)
            if (value !is String || value.isBlank() || value.length > maxLength) fail("$path[$index]", "must be nonempty text")
            value
        }
        private fun unique(values: List<String>, path: String) { if (values.distinct().size != values.size) fail(path, "contains duplicate IDs") }
        /** One catalog episode of show [id]; the caller checks that episode IDs are unique across the document. */
        internal fun validateEpisode(episode: JSONObject, id: String, audioDirectory: File, cloudAudio: Boolean = false) {
            text(episode, "id", "episode ID")
            if (text(episode, "showId", "episode show ID") != id) fail("episode show ID", "does not match its show")
            text(episode, "title", "episode title", 20_000)
            for (key in listOf("showTitle", "description", "date", "guid")) text(episode, key, key, if (key == "description") 500_000 else 20_000, false)
            text(episode, "notesHtml", "episode show notes", 200_000, false)
            val audio = text(episode, "audio", "episode audio", 20_000)
            val uri = try { URI(audio) } catch (_: Exception) { fail("episode audio", "contains an invalid URL") }
            if (episode.has(BrinkCloudAudio.FIELD) && uri.scheme != BrinkCloudAudio.SCHEME)
                fail("episode audio", "contains an unexpected cloud file reference")
            if (uri.scheme == BrinkCloudAudio.SCHEME) {
                if (!cloudAudio || id != "local-files") fail("episode audio", "requires a Google Drive backup")
                BrinkCloudAudio.reference(episode)
            } else if (uri.scheme == "file") {
                val root = audioDirectory.canonicalFile
                val target = try { File(uri).canonicalFile } catch (_: Exception) { fail("episode audio", "contains an invalid local file") }
                if (!target.path.startsWith(root.path + File.separator) || !target.isFile) fail("episode audio", "is unavailable; re-import local audio on this device")
            } else {
                remote(audio, "episode audio")
                if (!uri.scheme.equals("https", true)) fail("episode audio", "must use HTTPS for Android playback")
            }
            number(episode, "duration", "duration", 31_536_000, false)
            if (!episode.isNull("seasonNumber") && number(episode, "seasonNumber", "season number", Int.MAX_VALUE.toLong()) <= 0)
                fail("season number", "must be a positive integer")
            number(episode, "publishedAt", "publication date", required = false)
            if (episode.has("artwork")) number(episode, "artwork", "episode artwork", Int.MAX_VALUE.toLong())
            val mime = text(episode, "mimeType", "media type", 100, false)
            if (mime.isNotEmpty() && BrinkMediaTypePolicy.normalize(mime) != mime && !BrinkPublisherVideo.isHlsType(mime))
                fail("mimeType", "must be a supported audio/video media type")
            val publisherHlsUrl = text(episode, "publisherHlsUrl", "publisher HLS URL", BrinkPublisherVideo.MAX_URL_LENGTH, false)
            if (publisherHlsUrl.isNotEmpty() && BrinkPublisherVideo.httpsUrl(publisherHlsUrl) != publisherHlsUrl)
                fail("publisherHlsUrl", "must contain an HTTPS publisher video URL")
            for (key in listOf("artworkUrl", "feedUrl", "link", "chaptersUrl")) remote(text(episode, key, key, 20_000, false), key, true)
            strings(array(episode, "transcripts", "transcripts", 100, false), "transcripts", 20_000).forEach { remote(it, "transcript URL") }
            val chapters = array(episode, "chapters", "chapters", 10_000, false)
            for (c in 0 until chapters.length()) {
                val chapter = obj(chapters, c, "chapter")
                number(chapter, "start", "chapter start")
                text(chapter, "title", "chapter title", 20_000, false)
                remote(text(chapter, "url", "chapter URL", 20_000, false), "chapter URL", true)
                remote(text(chapter, "artworkUrl", "chapter artwork URL", 20_000, false), "chapter artwork URL", true)
            }
        }
        internal fun validateDocument(json: JSONObject, audioDirectory: File,
            externalShow: ((String) -> Boolean)? = null, externalEpisode: ((String) -> Boolean)? = null, cloudAudio: Boolean = false) {
            if (json.opt("format") != "brink-android" || number(json, "version", "version", 1) != 1L) fail("format/version", "is not a supported Brink backup")
            val catalog = array(json, "catalog", "catalog", 10_000)
            val showIds = mutableSetOf<String>()
            val episodeIds = mutableSetOf<String>()
            for (i in 0 until catalog.length()) {
                val show = obj(catalog, i, "catalog[$i]")
                val id = text(show, "id", "show ID")
                if (!showIds.add(id)) fail("catalog", "contains duplicate show IDs")
                text(show, "title", "show title", 20_000)
                for (key in listOf("publisher", "category", "description", "feedUrl", "artworkUrl", "link")) text(show, key, key, if (key == "description") 500_000 else 20_000, false)
                if (show.optString("link").isNotEmpty() && BrinkShowLinksPolicy.web(show.optString("link")).isEmpty()) fail("link", "must be an https link")
                for (key in listOf("podroll", "publisherFeeds")) if (show.has(key)) {
                    val rows = show.opt(key) as? JSONArray ?: fail(key, "must be a list")
                    if (rows.length() > BrinkShowLinksPolicy.MAX_PODROLL || BrinkShowLinksPolicy.podroll(rows).size != rows.length()) fail(key, "has invalid recommendations")
                }
                remote(show.optString("feedUrl"), "feed URL", true)
                remote(show.optString("artworkUrl"), "show artwork", true)
                if (show.has("artwork")) number(show, "artwork", "show artwork", Int.MAX_VALUE.toLong())
                val episodes = array(show, "episodes", "show episodes", 100_000)
                for (j in 0 until episodes.length()) {
                    val episode = obj(episodes, j, "episode[$j]")
                    val episodeId = text(episode, "id", "episode ID")
                    if (!episodeIds.add(episodeId)) fail("catalog", "contains duplicate episode IDs")
                    validateEpisode(episode, id, audioDirectory, cloudAudio)
                }
            }
            fun refs(root: JSONObject, key: String, known: Set<String>, required: Boolean = true, external: ((String) -> Boolean)? = null): List<String> {
                val ids = strings(array(root, key, key, required = required), key)
                unique(ids, key)
                if (ids.any { if (external != null) !external(it) else it !in known }) fail(key, "references an item missing from the backup catalog")
                return ids
            }
            refs(json, "liked", episodeIds, external = externalEpisode); refs(json, "followed", showIds, external = externalShow); refs(json, "queue", episodeIds, external = externalEpisode)
            val bookmarkFolders = BrinkBookmarkFolderStore.foldersFromDocument(json).mapTo(HashSet()) { it.id }
            val bookmarks = array(json, "bookmarks", "bookmarks")
            for (i in 0 until bookmarks.length()) {
                val bookmark = obj(bookmarks, i, "bookmark")
                if (text(bookmark, "episode", "bookmark episode").let { if (externalEpisode != null) !externalEpisode(it) else it !in episodeIds }) fail("bookmark", "references a missing episode")
                number(bookmark, "position", "bookmark position")
                text(bookmark, "note", "bookmark note", 20_000, false)
                text(bookmark, "excerpt", "bookmark excerpt", 20_000, false)
                text(bookmark, "title", "bookmark title", Bookmark.TITLE_MAX, false)
                if (bookmark.has(BrinkBookmarkFolderStore.FOLDER_FIELD) &&
                    text(bookmark, BrinkBookmarkFolderStore.FOLDER_FIELD, "bookmark folder", 80) !in bookmarkFolders)
                    fail("bookmark folder", "references a missing folder")
            }
            val playlists = array(json, "playlists", "playlists", 10_000)
            val playlistIds = mutableSetOf<String>()
            for (i in 0 until playlists.length()) {
                val playlist = obj(playlists, i, "playlist")
                if (!playlistIds.add(text(playlist, "id", "playlist ID"))) fail("playlists", "contains duplicate IDs")
                text(playlist, "name", "playlist name", 4096)
                refs(playlist, "episodes", episodeIds, external = externalEpisode)
            }
            // Collections are optional for v1 compatibility; decode validates structure and
            // cross-folder exclusivity before any restore write can run.
            BrinkCollectionsStore.validate(BrinkCollectionsStore.decode(json)) { id ->
                externalShow?.invoke(id) ?: (id in showIds)
            }
            if (json.has("archive")) {
                val archive = json.opt("archive") as? JSONObject ?: fail("archive", "must be an object")
                BrinkArchiveStore.validate(archive, { externalEpisode?.invoke(it) ?: (it in episodeIds) }, { externalShow?.invoke(it) ?: (it in showIds) })
            }
            if (json.has("downloadAutomation")) {
                val automation = json.opt("downloadAutomation") as? JSONObject ?: fail("downloadAutomation", "must be an object")
                val decoded = BrinkDownloadAutomationCodec.decode(automation)
                val collections = BrinkCollectionsStore.decode(json)
                val validLists = playlistIds.map { "manual:$it" }.toSet() + collections.smartPlaylists.map { "smart:${it.id}" }
                if (decoded.playlistIds.any { it !in validLists }) fail("downloadAutomation", "references an unknown playlist")
            }
            val progress = json.opt("progress") as? JSONObject ?: fail("progress", "must be an object")
            number(progress, "total", "total listening time")
            strings(array(progress, "completed", "completed"), "completed")
            val history = array(progress, "history", "history", 100_000)
            val historyIds = mutableSetOf<String>()
            for (i in 0 until history.length()) {
                val entry = obj(history, i, "history entry")
                if (!historyIds.add(text(entry, "id", "history ID"))) fail("history", "contains duplicate IDs")
                for (key in listOf("position", "listened", "at")) number(entry, key, "history $key")
            }
            if (progress.has("resumes")) array(progress, "resumes", "resumes", 100_000)
            BrinkProgressPolicy.decode(progress)
            if (json.has("playback")) {
                val playback = PlaybackSnapshot.decode(json.getJSONObject("playback"))
                if (playback.currentId != null && (if (externalEpisode != null) !externalEpisode(playback.currentId) else playback.currentId !in episodeIds)) fail("playback", "references a missing current episode")
                if (playback.queue != strings(json.getJSONArray("queue"), "queue")) fail("playback", "does not match the pending queue")
            }
            if (json.has("showPreferences")) {
                val settings = json.opt("showPreferences") as? JSONObject ?: fail("showPreferences", "must be an object")
                BrinkShowPreferencesStore.decodeMap(settings).keys.forEach { id ->
                    if (!(externalShow?.invoke(id) ?: (id in showIds))) fail("showPreferences", "references an unknown show")
                }
            }
            for (key in listOf("haptics", "dynamicColor", "skipSilence", "volumeBoost", "meteredDownloads")) flag(json, key)
            if (json.has("showDisplay")) {
                val settings = json.opt("showDisplay") as? JSONObject ?: fail("showDisplay", "must be an object")
                BrinkShowDisplayStore.decode(settings) { id -> externalShow?.invoke(id) ?: (id in showIds) }
            }
            if (json.has("autoQueue")) {
                val settings = json.opt("autoQueue") as? JSONObject ?: fail("autoQueue", "must be an object")
                val decoded = BrinkAutoQueueStore.decodeRules(settings)
                (decoded.modes.keys + decoded.showLimits.keys).forEach { id ->
                    if (id == "local-files" || !(externalShow?.invoke(id) ?: (id in showIds))) fail("autoQueue", "references an unknown podcast")
                }
            }
            if (json.has("playbackSettings")) BrinkPlaybackSettingsBackupCodec.fromDocument(json)
            if (json.has("sleepSettings")) BrinkSleepStore.decodeSettings(json.getJSONObject("sleepSettings"))
            if (json.has(BrinkKeptPlayed.FIELD)) BrinkKeptPlayedPolicy.validate(json.opt(BrinkKeptPlayed.FIELD) as? JSONArray
                ?: fail(BrinkKeptPlayed.FIELD, "must be a list"))
            if (json.has("listeningStats")) {
                val stats = json.getJSONObject("listeningStats")
                require(stats.getInt("version") == 1) { "Unsupported listening statistics backup" }
                BrinkListeningStatsCodec.decode(stats)
            }
            if (json.has("librarySettings")) {
                val settings = json.opt("librarySettings") as? JSONObject ?: fail("librarySettings", "must be an object")
                runCatching { BrinkLibrarySettingsCodec.decode(settings) }.getOrElse { fail("librarySettings", it.message ?: "is invalid") }
            }
            if (json.has("speed")) {
                val speed = json.opt("speed")
                if (speed !is Number || !speed.toDouble().isFinite() || speed.toDouble() !in 0.5..5.0) fail("speed", "must be between 0.5 and 5")
            }
            if (json.has("extras")) {
                val extras = json.opt("extras") as? JSONObject ?: fail("extras", "must be an object")
                text(extras, "displayName", "profile name", 60, false)
                BrinkProfilePhoto.fromBackup(extras)
                for (key in listOf("topics", "publishers")) strings(array(extras, key, key, 1000, false), key, 100)
                flag(extras, "onboardingComplete")
                val articles = array(extras, "savedArticles", "saved articles", 10_000, false)
                for (i in 0 until articles.length()) {
                    val article = obj(articles, i, "saved article")
                    for (key in listOf("id", "title", "source", "category")) text(article, key, "article $key", 20_000)
                    text(article, "summary", "article summary", 500_000, false)
                    remote(text(article, "url", "article URL", 20_000), "article URL")
                    number(article, "publishedAt", "article date", required = false)
                }
            }
        }
    }
}

/** Optional v1 extension. Old files retain legacy audio choices and default new device controls. */
internal object BrinkPlaybackSettingsBackupCodec {
    fun encode(value: BrinkPlaybackSettings): JSONObject {
        value.validated()
        return JSONObject().put("speed", value.speed).put("trimMode", value.trimMode.name).put("volumeBoost", value.volumeBoost)
            .put("headphonePrevious", value.headphonePrevious.name).put("headphoneNext", value.headphoneNext.name)
            .put("bookmarkConfirmationSound", value.bookmarkConfirmationSound)
            .put("skipBackSeconds", value.skipBackSeconds).put("skipForwardSeconds", value.skipForwardSeconds)
            .put("keepScreenAwake", value.keepScreenAwake).put("autoOpenPlayer", value.autoOpenPlayer).put("adjustRemainingTime", value.adjustRemainingTime)
            .put("episodeRowDefault", value.episodeRowDefault.name).put("queueSwipeDefault", value.queueSwipeDefault.name).put("upNextTapToPlay", value.upNextTapToPlay)
            .put("intelligentResumption", value.intelligentResumption).put("prioritizeSeekAccuracy", value.prioritizeSeekAccuracy)
            .put("playOverNotifications", value.playOverNotifications.name).put("autoPlayOnEmpty", value.autoPlayOnEmpty)
            .put("autoFollowOnPlay", value.autoFollowOnPlay).put("cacheWholeEpisode", value.cacheWholeEpisode).put("upNextShuffle", value.upNextShuffle)
            .put("mediaActionsVisible", value.mediaActionsVisible).put("mediaActions", org.json.JSONArray(value.mediaActions.map { it.name }))
            .put("skipButtonsInNotification", value.skipButtonsInNotification).put("hideNotificationOnPause", value.hideNotificationOnPause)
            .put("lockScreenArtwork", value.lockScreenArtwork).put("shelf", org.json.JSONArray(value.shelf.map { it.name }))
            .put("newEpisodeActions", org.json.JSONArray(value.newEpisodeActions.map { it.name }))
            .put("warnBeforeStreaming", value.warnBeforeStreaming).put("videoAsAudio", value.videoAsAudio)
            .put("skipPublisherAds", value.skipPublisherAds)
            .put("skipRepeatedAds", value.skipRepeatedAds)
            .put("completionWindowSeconds", value.completionWindowSeconds)
            .put("resumeRewindShortSeconds", value.resumeRewindShortSeconds)
            .put("resumeRewindLongerSeconds", value.resumeRewindLongerSeconds)
            .put("resumeRewindDaySeconds", value.resumeRewindDaySeconds)
            .put("oneTapBookmark", value.oneTapBookmark)
            .put("autoBookmarks", value.autoBookmarks).put("flipToPause", value.flipToPause)
            .put("liveAlerts", value.liveAlerts)
            .put("swipeEdgeMarksPlayed", value.swipeEdgeMarksPlayed)
            .put("releaseAlerts", value.releaseAlerts).put("releaseBadge", value.releaseBadge)
            .put("releaseBadgeCount", value.releaseBadgeCount).put("releaseDigest", value.releaseDigest)
            .put("openInBrowser", value.openInBrowser).put("lockScreenChapters", value.lockScreenChapters)
            .put("lockScreenScrub", value.lockScreenScrub).put("legacyBluetooth", value.legacyBluetooth)
            .put("bedtimeReminder", value.bedtimeReminder).put("adSkipChime", value.adSkipChime).put("hidePlayedArchived", value.hidePlayedArchived)
            .put("keepPlayedInUpNext", value.keepPlayedInUpNext)
            .put("upNextToolbar", org.json.JSONArray(value.upNextToolbar.shown.map { it.name }))
            .put("upNextToolbarMore", org.json.JSONArray(value.upNextToolbar.more.map { it.name }))
    }
    fun decode(value: JSONObject): BrinkPlaybackSettings {
        fun number(key: String, default: Number): Number {
            if (!value.has(key)) return default
            return (value.opt(key) as? Number)?.also { require(it.toDouble().isFinite()) { "Invalid playback setting $key" } }
                ?: throw IllegalArgumentException("Playback setting $key must be a number")
        }
        fun count(key: String): Int = number(key, 30).let {
            require(it.toDouble() == it.toInt().toDouble()) { "Playback setting $key must be a whole number" }; it.toInt()
        }
        fun flag(key: String, fallback: Boolean): Boolean = if (!value.has(key)) fallback else value.opt(key) as? Boolean
            ?: throw IllegalArgumentException("Playback setting $key must be true or false")
        fun text(key: String, fallback: String): String = if (!value.has(key)) fallback else value.opt(key) as? String
            ?: throw IllegalArgumentException("Playback setting $key must be text")
        fun names(key: String): List<String>? = if (!value.has(key)) null else (value.opt(key) as? org.json.JSONArray)?.let { array ->
            require(array.length() <= 32) { "Playback setting $key has too many entries" }
            List(array.length()) { array.opt(it) as? String ?: throw IllegalArgumentException("Playback setting $key must list names") }
        } ?: throw IllegalArgumentException("Playback setting $key must be a list")
        fun option(key: String, fallback: Int, options: List<Int>): Int =
            (value.opt(key) as? Number)?.takeIf { it.toDouble() == it.toInt().toDouble() }?.toInt()?.takeIf { it in options } ?: fallback
        val speed = number("speed", 1f).toDouble()
        require(speed in .5..5.0) { "Playback speed must be between 0.5 and 5" }
        return BrinkPlaybackSettings(speed = speed.toFloat(),
            trimMode = BrinkTrimMode.valueOf(text("trimMode", BrinkTrimMode.Off.name)),
            volumeBoost = flag("volumeBoost", false),
            headphonePrevious = BrinkHeadphoneAction.valueOf(text("headphonePrevious", BrinkHeadphoneAction.SkipBack.name)),
            headphoneNext = BrinkHeadphoneAction.valueOf(text("headphoneNext", BrinkHeadphoneAction.SkipForward.name)),
            bookmarkConfirmationSound = flag("bookmarkConfirmationSound", true), skipBackSeconds = count("skipBackSeconds"),
            skipForwardSeconds = count("skipForwardSeconds"), keepScreenAwake = flag("keepScreenAwake", false),
            autoOpenPlayer = flag("autoOpenPlayer", true), adjustRemainingTime = flag("adjustRemainingTime", false),
            episodeRowDefault = BrinkEpisodeRowDefault.valueOf(text("episodeRowDefault", BrinkEpisodeRowDefault.Play.name)),
            queueSwipeDefault = BrinkQueueSwipeDefault.valueOf(text("queueSwipeDefault", BrinkQueueSwipeDefault.Next.name)),
            upNextTapToPlay = flag("upNextTapToPlay", true),
            intelligentResumption = flag("intelligentResumption", true), prioritizeSeekAccuracy = flag("prioritizeSeekAccuracy", false),
            playOverNotifications = BrinkPlayOverNotifications.valueOf(text("playOverNotifications", BrinkPlayOverNotifications.Never.name)),
            autoPlayOnEmpty = flag("autoPlayOnEmpty", true), autoFollowOnPlay = flag("autoFollowOnPlay", false),
            cacheWholeEpisode = flag("cacheWholeEpisode", false), upNextShuffle = flag("upNextShuffle", false),
            mediaActionsVisible = flag("mediaActionsVisible", true),
            mediaActions = names("mediaActions")?.let { BrinkOrderedChoices.strict<BrinkMediaAction>(it) } ?: BrinkMediaAction.defaultOrder,
            skipButtonsInNotification = flag("skipButtonsInNotification", true), hideNotificationOnPause = flag("hideNotificationOnPause", false),
            lockScreenArtwork = flag("lockScreenArtwork", true),
            shelf = names("shelf")?.let { BrinkOrderedChoices.strict<BrinkShelfItem>(it) } ?: BrinkShelfItem.defaultOrder,
            newEpisodeActions = names("newEpisodeActions")?.let { BrinkOrderedChoices.strict<BrinkNewEpisodeAction>(it) } ?: BrinkNewEpisodeAction.defaultSelection,
            warnBeforeStreaming = flag("warnBeforeStreaming", false), videoAsAudio = flag("videoAsAudio", false),
            skipPublisherAds = flag("skipPublisherAds", false),
            skipRepeatedAds = flag("skipRepeatedAds", false),
            // Newer choices fall back to their defaults when a backup carries a value this build does not offer.
            completionWindowSeconds = option("completionWindowSeconds", BrinkCompletionWindow.DEFAULT_SECONDS, BrinkCompletionWindow.OPTIONS),
            resumeRewindShortSeconds = option("resumeRewindShortSeconds", BrinkResumeRewind.DEFAULT_SHORT, BrinkResumeRewind.OPTIONS),
            resumeRewindLongerSeconds = option("resumeRewindLongerSeconds", BrinkResumeRewind.DEFAULT_LONGER, BrinkResumeRewind.OPTIONS),
            resumeRewindDaySeconds = option("resumeRewindDaySeconds", BrinkResumeRewind.DEFAULT_DAY, BrinkResumeRewind.OPTIONS),
            oneTapBookmark = flag("oneTapBookmark", false),
            autoBookmarks = flag("autoBookmarks", false), flipToPause = flag("flipToPause", false),
            liveAlerts = flag("liveAlerts", false),
            swipeEdgeMarksPlayed = flag("swipeEdgeMarksPlayed", false),
            releaseAlerts = flag("releaseAlerts", true), releaseBadge = flag("releaseBadge", false),
            releaseBadgeCount = flag("releaseBadgeCount", false), releaseDigest = flag("releaseDigest", false),
            openInBrowser = flag("openInBrowser", false), lockScreenChapters = flag("lockScreenChapters", true),
            lockScreenScrub = flag("lockScreenScrub", true), legacyBluetooth = flag("legacyBluetooth", false),
            bedtimeReminder = flag("bedtimeReminder", true), adSkipChime = flag("adSkipChime", true), hidePlayedArchived = flag("hidePlayedArchived", true),
            keepPlayedInUpNext = flag("keepPlayedInUpNext", false),
            // Lenient like the other newer choices: an action this build doesn't know is dropped, a missing one goes to More.
            upNextToolbar = BrinkUpNextToolbarLayout.decode(names("upNextToolbar"), names("upNextToolbarMore"))).validated()
    }
    fun fromDocument(document: JSONObject): BrinkPlaybackSettings {
        if (document.has("playbackSettings")) return decode(document.opt("playbackSettings") as? JSONObject
            ?: throw IllegalArgumentException("Playback settings must be an object"))
        val legacy = JSONObject()
        for (key in listOf("speed", "volumeBoost")) if (document.has(key)) legacy.put(key, document.get(key))
        val skip = document.opt("skipSilence")
        require(skip == null || skip is Boolean) { "Skip silence must be true or false" }
        legacy.put("trimMode", if (skip == true) BrinkTrimMode.Mild.name else BrinkTrimMode.Off.name)
        return decode(legacy)
    }
}

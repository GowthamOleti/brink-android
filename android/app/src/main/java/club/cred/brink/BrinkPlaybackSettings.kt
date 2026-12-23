package club.cred.brink

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Off and three strengths match the PCM presets exposed by Pocket Casts Android. */
enum class BrinkTrimMode { Off, Mild, Medium, Maximum }
/** iPhone Headphone Controls actions. New entries are appended, so saved names and backups keep their meaning. */
enum class BrinkHeadphoneAction { SkipBack, SkipForward, AddBookmark, PreviousChapter, NextChapter, PlayPause, Download, PlayNext, Nothing;
    val seeks: Boolean get() = this == SkipBack || this == SkipForward
}
enum class BrinkEpisodeRowDefault { Play, Download }
enum class BrinkQueueSwipeDefault { Next, Last }
/** Pocket Casts' play-over-notifications choices: pause, lower volume, or keep full volume. */
enum class BrinkPlayOverNotifications { Never, Duck, Always }

data class BrinkPlaybackSettings(
    val speed: Float = 1f,
    val trimMode: BrinkTrimMode = BrinkTrimMode.Off,
    val volumeBoost: Boolean = false,
    val headphonePrevious: BrinkHeadphoneAction = BrinkHeadphoneAction.SkipBack,
    val headphoneNext: BrinkHeadphoneAction = BrinkHeadphoneAction.SkipForward,
    val bookmarkConfirmationSound: Boolean = true,
    val skipBackSeconds: Int = 30,
    val skipForwardSeconds: Int = 30,
    val keepScreenAwake: Boolean = false,
    val autoOpenPlayer: Boolean = true,
    val adjustRemainingTime: Boolean = false,
    val episodeRowDefault: BrinkEpisodeRowDefault = BrinkEpisodeRowDefault.Play,
    val queueSwipeDefault: BrinkQueueSwipeDefault = BrinkQueueSwipeDefault.Next,
    val upNextTapToPlay: Boolean = true,
    val intelligentResumption: Boolean = true,
    val prioritizeSeekAccuracy: Boolean = false,
    val playOverNotifications: BrinkPlayOverNotifications = BrinkPlayOverNotifications.Never,
    val autoPlayOnEmpty: Boolean = true,
    val autoFollowOnPlay: Boolean = false,
    val cacheWholeEpisode: Boolean = false,
    val upNextShuffle: Boolean = false,
    val mediaActionsVisible: Boolean = true,
    val mediaActions: List<BrinkMediaAction> = BrinkMediaAction.defaultOrder,
    val skipButtonsInNotification: Boolean = true,
    val hideNotificationOnPause: Boolean = false,
    val lockScreenArtwork: Boolean = true,
    val shelf: List<BrinkShelfItem> = BrinkShelfItem.defaultOrder,
    val newEpisodeActions: List<BrinkNewEpisodeAction> = BrinkNewEpisodeAction.defaultSelection,
    /** Ask before streaming an episode that is not downloaded while on mobile data. */
    val warnBeforeStreaming: Boolean = false,
    /** Play video podcasts as audio only (no video decoding). */
    val videoAsAudio: Boolean = false,
    /** Jump past chapters the publisher labels as ads (see [BrinkPublisherAdPolicy]). */
    val skipPublisherAds: Boolean = false,
    val skipRepeatedAds: Boolean = false,
    /** iPhone "Mark as Played": seconds left at which a listened episode counts as finished; 0 is "At the end". */
    val completionWindowSeconds: Int = BrinkCompletionWindow.DEFAULT_SECONDS,
    /** iPhone "Rewind on Resume" amounts in seconds for a short pause, 30 minutes or more, and more than a day. */
    val resumeRewindShortSeconds: Int = BrinkResumeRewind.DEFAULT_SHORT,
    val resumeRewindLongerSeconds: Int = BrinkResumeRewind.DEFAULT_LONGER,
    val resumeRewindDaySeconds: Int = BrinkResumeRewind.DEFAULT_DAY,
    /** Save a bookmark straight from the player's Bookmark button; a long press still opens the sheet. */
    val oneTapBookmark: Boolean = false,
    /** iPhone "Swipe Actions": a full swipe left marks played instead of the list's own action (Archive, Remove). */
    val swipeEdgeMarksPlayed: Boolean = false,
    /** iPhone Notifications: "New Episode Alerts" pauses every show's alerts on this device and keeps each show's bell. */
    val releaseAlerts: Boolean = true,
    /** iPhone "New Episode Badge": a launcher dot, or with [releaseBadgeCount] the number of unread alerts. */
    val releaseBadge: Boolean = false,
    val releaseBadgeCount: Boolean = false,
    /** iPhone "Daily Release Digest": at 9 AM, how many followed shows are expected to release that day. */
    val releaseDigest: Boolean = false,
    /** iPhone "Open in Browser": podcast websites and episode links open in the default browser, not a Custom Tab. */
    val openInBrowser: Boolean = false,
    /** iPhone Lock Screen & Car: chapter title in the system media controls, scrubbing there, and simpler car metadata. */
    val lockScreenChapters: Boolean = true,
    val lockScreenScrub: Boolean = true,
    val legacyBluetooth: Boolean = false,
    /** iPhone "Bedtime Sleep Timer Reminder": late at night, offer a sleep timer at most once a night, every few nights. */
    val bedtimeReminder: Boolean = true,
    /** iPhone "Play a sound when skipping": a short chime when an ad chapter is skipped automatically. */
    val adSkipChime: Boolean = true,
    /** iPhone "Hide Played and Archived": finished and archived episodes stay out of shows, playlists and Liked. */
    val hidePlayedArchived: Boolean = true,
    /** iPhone "Keep Played Episodes": finished episodes stay in Up Next's Earlier group (see [BrinkKeptPlayed]). */
    val keepPlayedInUpNext: Boolean = false,
    /** iPhone Up Next "Selection Toolbar": up to three actions on the bar, the rest in More. */
    val upNextToolbar: BrinkUpNextToolbarLayout = BrinkUpNextToolbarLayout.Standard,
    val flipToPause: Boolean = false,
    val autoBookmarks: Boolean = false,
    val liveAlerts: Boolean = false,
) {
    val skipSilence: Boolean get() = trimMode != BrinkTrimMode.Off
    fun validated(): BrinkPlaybackSettings = apply {
        require(speed.isFinite() && speed in .5f..5f) { "Playback speed must be between 0.5× and 5×" }
        require(skipBackSeconds in 5..120 && skipForwardSeconds in 5..120) { "Skip interval must be between 5 and 120 seconds" }
        require(mediaActions.distinct().size == mediaActions.size && shelf.distinct().size == shelf.size) { "Duplicate shortcut" }
        require(newEpisodeActions.distinct().size == newEpisodeActions.size && newEpisodeActions.size <= BrinkNewEpisodeAction.MAX) { "Choose up to three notification actions" }
        require(completionWindowSeconds in BrinkCompletionWindow.OPTIONS) { "Invalid Mark as Played window" }
        require(listOf(resumeRewindShortSeconds, resumeRewindLongerSeconds, resumeRewindDaySeconds).all { it in BrinkResumeRewind.OPTIONS }) {
            "Invalid rewind amount"
        }
    }
}

/** Merge a sheet draft into the current settings without replaying untouched fields. */
internal fun BrinkPlaybackSettings.withPlaybackEdits(before: BrinkPlaybackSettings, after: BrinkPlaybackSettings) = copy(
    speed = if (before.speed != after.speed) after.speed else speed,
    trimMode = if (before.trimMode != after.trimMode) after.trimMode else trimMode,
    volumeBoost = if (before.volumeBoost != after.volumeBoost) after.volumeBoost else volumeBoost,
    skipBackSeconds = if (before.skipBackSeconds != after.skipBackSeconds) after.skipBackSeconds else skipBackSeconds,
    skipForwardSeconds = if (before.skipForwardSeconds != after.skipForwardSeconds) after.skipForwardSeconds else skipForwardSeconds,
    headphonePrevious = if (before.headphonePrevious != after.headphonePrevious) after.headphonePrevious else headphonePrevious,
    headphoneNext = if (before.headphoneNext != after.headphoneNext) after.headphoneNext else headphoneNext,
    bookmarkConfirmationSound = if (before.bookmarkConfirmationSound != after.bookmarkConfirmationSound)
        after.bookmarkConfirmationSound else bookmarkConfirmationSound,
)

internal fun BrinkShowPreferences.withPlaybackEdits(before: BrinkShowPreferences, after: BrinkShowPreferences): BrinkShowPreferences {
    val changeTrim = before.trimMode != after.trimMode || before.skipSilence != after.skipSilence
    val changeSkipOverride = before.hasCustomSkipIntervals != after.hasCustomSkipIntervals
    return copy(
        customPlayback = if (before.customPlayback != after.customPlayback) after.customPlayback else customPlayback,
        speed = if (before.speed != after.speed) after.speed else speed,
        volumeBoost = if (before.volumeBoost != after.volumeBoost) after.volumeBoost else volumeBoost,
        trimMode = if (changeTrim) after.trimMode else trimMode,
        skipSilence = if (changeTrim) after.skipSilence else skipSilence,
        customSkipIntervals = if (changeSkipOverride || before.customSkipIntervals != after.customSkipIntervals)
            after.customSkipIntervals else customSkipIntervals,
        skipBackSeconds = if (changeSkipOverride || before.skipBackSeconds != after.skipBackSeconds) after.skipBackSeconds else skipBackSeconds,
        skipForwardSeconds = if (changeSkipOverride || before.skipForwardSeconds != after.skipForwardSeconds) after.skipForwardSeconds else skipForwardSeconds,
        skipIntroSeconds = if (before.skipIntroSeconds != after.skipIntroSeconds) after.skipIntroSeconds else skipIntroSeconds,
        skipOutroSeconds = if (before.skipOutroSeconds != after.skipOutroSeconds) after.skipOutroSeconds else skipOutroSeconds,
        resumeRewind = if (before.resumeRewindMode != after.resumeRewindMode) after.resumeRewind else resumeRewind,
        resumeRewindOff = if (before.resumeRewindMode != after.resumeRewindMode) after.resumeRewindOff else resumeRewindOff,
        headphonePrevious = if (before.headphonePrevious != after.headphonePrevious) after.headphonePrevious else headphonePrevious,
        headphoneNext = if (before.headphoneNext != after.headphoneNext) after.headphoneNext else headphoneNext,
    )
}

/** Reads an already committed small preference snapshot; save on the ordered persistence writer. */
class BrinkPlaybackSettingsStore(private val context: Context) {
    private val preferences = BrinkStorage.preferences(context.applicationContext, "brink-native")
    fun snapshot(): BrinkPlaybackSettings {
        val speed = preferences.getFloat("speed", 1f).takeIf { it.isFinite() && it in .5f..5f } ?: 1f
        // Preserve legacy switches and backups. A missing level with trim enabled means Mild.
        val trim = if (!preferences.getBoolean("skipSilence", false)) BrinkTrimMode.Off else
            BrinkTrimMode.entries.firstOrNull { it.name == preferences.getString("trimMode", null) }
                ?.takeUnless { it == BrinkTrimMode.Off } ?: BrinkTrimMode.Mild
        fun action(key: String, fallback: BrinkHeadphoneAction) = BrinkHeadphoneAction.entries
            .firstOrNull { it.name == preferences.getString(key, null) } ?: fallback
        return BrinkPlaybackSettings(speed, trim, preferences.getBoolean("volumeBoost", false),
            action("headphonePrevious", BrinkHeadphoneAction.SkipBack),
            action("headphoneNext", BrinkHeadphoneAction.SkipForward),
            preferences.getBoolean("bookmarkConfirmationSound", true),
            preferences.getInt("skipBackSeconds", 30).takeIf { it in 5..120 } ?: 30,
            preferences.getInt("skipForwardSeconds", 30).takeIf { it in 5..120 } ?: 30,
            preferences.getBoolean("keepScreenAwake", false), preferences.getBoolean("autoOpenPlayer", true),
            preferences.getBoolean("adjustRemainingTime", false),
            BrinkEpisodeRowDefault.entries.firstOrNull { it.name == preferences.getString("episodeRowDefault", null) } ?: BrinkEpisodeRowDefault.Play,
            BrinkQueueSwipeDefault.entries.firstOrNull { it.name == preferences.getString("queueSwipeDefault", null) } ?: BrinkQueueSwipeDefault.Next,
            preferences.getBoolean("upNextTapToPlay", true),
            preferences.getBoolean("intelligentResumption", true), preferences.getBoolean("prioritizeSeekAccuracy", false),
            BrinkPlayOverNotifications.entries.firstOrNull { it.name == preferences.getString("playOverNotifications", null) } ?: BrinkPlayOverNotifications.Never,
            preferences.getBoolean("autoPlayOnEmpty", true), preferences.getBoolean("autoFollowOnPlay", false),
            preferences.getBoolean("cacheWholeEpisode", false), preferences.getBoolean("upNextShuffle", false),
            preferences.getBoolean("mediaActionsVisible", true),
            BrinkOrderedChoices.decode(preferences.getString("mediaActions", null), BrinkMediaAction.defaultOrder),
            preferences.getBoolean("skipButtonsInNotification", true), preferences.getBoolean("hideNotificationOnPause", false),
            preferences.getBoolean("lockScreenArtwork", true),
            BrinkOrderedChoices.decode(preferences.getString("shelf", null), BrinkShelfItem.defaultOrder),
            BrinkOrderedChoices.decode(preferences.getString("newEpisodeActions", null), BrinkNewEpisodeAction.defaultSelection).take(BrinkNewEpisodeAction.MAX),
            preferences.getBoolean("warnBeforeStreaming", false), preferences.getBoolean("videoAsAudio", false),
            preferences.getBoolean("skipPublisherAds", false),
            preferences.getBoolean("skipRepeatedAds", false),
            preferences.getInt("completionWindowSeconds", BrinkCompletionWindow.DEFAULT_SECONDS)
                .takeIf { it in BrinkCompletionWindow.OPTIONS } ?: BrinkCompletionWindow.DEFAULT_SECONDS,
            rewind("resumeRewindShortSeconds", BrinkResumeRewind.DEFAULT_SHORT),
            rewind("resumeRewindLongerSeconds", BrinkResumeRewind.DEFAULT_LONGER),
            rewind("resumeRewindDaySeconds", BrinkResumeRewind.DEFAULT_DAY),
            preferences.getBoolean("oneTapBookmark", false),
            preferences.getBoolean("swipeEdgeMarksPlayed", false),
            preferences.getBoolean("releaseAlerts", true), preferences.getBoolean("releaseBadge", false),
            preferences.getBoolean("releaseBadgeCount", false), preferences.getBoolean("releaseDigest", false),
            preferences.getBoolean("openInBrowser", false), preferences.getBoolean("lockScreenChapters", true),
            preferences.getBoolean("lockScreenScrub", true), preferences.getBoolean("legacyBluetooth", false),
            preferences.getBoolean("bedtimeReminder", true), preferences.getBoolean("adSkipChime", true), preferences.getBoolean("hidePlayedArchived", true),
            keepPlayedInUpNext = preferences.getBoolean(BrinkKeptPlayed.SETTING, false),
            flipToPause = preferences.getBoolean("flipToPause", false),
            autoBookmarks = preferences.getBoolean("autoBookmarks", false),
            liveAlerts = preferences.getBoolean("liveAlerts", false),
            upNextToolbar = BrinkUpNextToolbarLayout.decode(preferences.getString("upNextToolbar", null), preferences.getString("upNextToolbarMore", null)))
    }
    private fun rewind(key: String, fallback: Int) = preferences.getInt(key, fallback).takeIf { it in BrinkResumeRewind.OPTIONS } ?: fallback
    fun save(value: BrinkPlaybackSettings) {
        value.validated()
        val changed = preferences.getBoolean("skipRepeatedAds", false) != value.skipRepeatedAds
        check(preferences.commitChanges { putFloat("speed", value.speed).putBoolean("skipSilence", value.skipSilence)
            .putString("trimMode", value.trimMode.name).putBoolean("volumeBoost", value.volumeBoost)
            .putString("headphonePrevious", value.headphonePrevious.name).putString("headphoneNext", value.headphoneNext.name)
            .putBoolean("bookmarkConfirmationSound", value.bookmarkConfirmationSound)
            .putInt("skipBackSeconds", value.skipBackSeconds).putInt("skipForwardSeconds", value.skipForwardSeconds)
            .putBoolean("keepScreenAwake", value.keepScreenAwake).putBoolean("autoOpenPlayer", value.autoOpenPlayer)
            .putBoolean("adjustRemainingTime", value.adjustRemainingTime)
            .putString("episodeRowDefault", value.episodeRowDefault.name).putString("queueSwipeDefault", value.queueSwipeDefault.name)
            .putBoolean("upNextTapToPlay", value.upNextTapToPlay)
            .putBoolean("intelligentResumption", value.intelligentResumption).putBoolean("prioritizeSeekAccuracy", value.prioritizeSeekAccuracy)
            .putString("playOverNotifications", value.playOverNotifications.name).putBoolean("autoPlayOnEmpty", value.autoPlayOnEmpty)
            .putBoolean("autoFollowOnPlay", value.autoFollowOnPlay).putBoolean("cacheWholeEpisode", value.cacheWholeEpisode)
            .putBoolean("upNextShuffle", value.upNextShuffle)
            .putBoolean("mediaActionsVisible", value.mediaActionsVisible).putString("mediaActions", BrinkOrderedChoices.encode(value.mediaActions))
            .putBoolean("skipButtonsInNotification", value.skipButtonsInNotification).putBoolean("hideNotificationOnPause", value.hideNotificationOnPause)
            .putBoolean("lockScreenArtwork", value.lockScreenArtwork).putString("shelf", BrinkOrderedChoices.encode(value.shelf))
            .putString("newEpisodeActions", BrinkOrderedChoices.encode(value.newEpisodeActions))
            .putBoolean("warnBeforeStreaming", value.warnBeforeStreaming).putBoolean("videoAsAudio", value.videoAsAudio)
            .putBoolean("skipPublisherAds", value.skipPublisherAds)
            .putBoolean("skipRepeatedAds", value.skipRepeatedAds)
            .putInt("completionWindowSeconds", value.completionWindowSeconds)
            .putInt("resumeRewindShortSeconds", value.resumeRewindShortSeconds)
            .putInt("resumeRewindLongerSeconds", value.resumeRewindLongerSeconds)
            .putInt("resumeRewindDaySeconds", value.resumeRewindDaySeconds)
            .putBoolean("oneTapBookmark", value.oneTapBookmark)
            .putBoolean("flipToPause", value.flipToPause).putBoolean("autoBookmarks", value.autoBookmarks)
            .putBoolean("liveAlerts", value.liveAlerts)
            .putBoolean("swipeEdgeMarksPlayed", value.swipeEdgeMarksPlayed)
            .putBoolean("releaseAlerts", value.releaseAlerts).putBoolean("releaseBadge", value.releaseBadge)
            .putBoolean("releaseBadgeCount", value.releaseBadgeCount).putBoolean("releaseDigest", value.releaseDigest)
            .putBoolean("openInBrowser", value.openInBrowser).putBoolean("lockScreenChapters", value.lockScreenChapters)
            .putBoolean("lockScreenScrub", value.lockScreenScrub).putBoolean("legacyBluetooth", value.legacyBluetooth)
            .putBoolean("bedtimeReminder", value.bedtimeReminder).putBoolean("adSkipChime", value.adSkipChime).putBoolean("hidePlayedArchived", value.hidePlayedArchived)
            .putBoolean(BrinkKeptPlayed.SETTING, value.keepPlayedInUpNext)
            .putString("upNextToolbar", BrinkOrderedChoices.encode(value.upNextToolbar.shown))
            .putString("upNextToolbarMore", BrinkOrderedChoices.encode(value.upNextToolbar.more)) }) { "Playback settings could not be saved" }
        if (changed) BrinkAdPrintWorker.schedule(context.applicationContext)
    }
}

object BrinkPlaybackSettingsPolicy {
    /** A show's own headphone buttons and Rewind on Resume (iPhone show settings) override the app-wide ones. */
    fun effective(show: BrinkShowPreferences, global: BrinkPlaybackSettings,
        playbackEffectsAllowed: Boolean = true): BrinkPlaybackSettings =
        global.copy(
            headphonePrevious = show.headphonePrevious ?: global.headphonePrevious,
            headphoneNext = show.headphoneNext ?: global.headphoneNext,
            intelligentResumption = when (show.resumeRewindMode) {
                BrinkShowOverride.Default -> global.intelligentResumption
                BrinkShowOverride.On -> true
                BrinkShowOverride.Off -> false
            },
            speed = if (show.customPlayback) show.speed else global.speed,
            trimMode = when {
                !playbackEffectsAllowed -> BrinkTrimMode.Off
                show.customPlayback -> show.effectiveTrimMode
                else -> global.trimMode
            },
            volumeBoost = playbackEffectsAllowed && (if (show.customPlayback) show.volumeBoost else global.volumeBoost),
            skipPublisherAds = playbackEffectsAllowed && global.skipPublisherAds,
            skipRepeatedAds = playbackEffectsAllowed && global.skipRepeatedAds,
            skipBackSeconds = if (show.hasCustomSkipIntervals) show.skipBackSeconds else global.skipBackSeconds,
            skipForwardSeconds = if (show.hasCustomSkipIntervals) show.skipForwardSeconds else global.skipForwardSeconds,
        )
}

internal object BrinkHeadphoneControlPolicy {
    fun seekTarget(action: BrinkHeadphoneAction, positionMs: Long, durationMs: Long,
        backSeconds: Int, forwardSeconds: Int): Long? {
        if (!action.seeks) return null
        val position = positionMs.coerceAtLeast(0)
        val target = if (action == BrinkHeadphoneAction.SkipBack)
            (position - backSeconds.coerceIn(0, 600) * 1000L).coerceAtLeast(0)
        else position.let { start ->
            val amount = forwardSeconds.coerceIn(0, 600) * 1000L
            if (start > Long.MAX_VALUE - amount) Long.MAX_VALUE else start + amount
        }
        return if (durationMs > 0) target.coerceAtMost(durationMs) else target
    }
}

/** Call on the service/player thread. This handler never blocks for persistence or asks the UI to save. */
internal class BrinkHeadphoneControls(
    context: Context,
    private val player: Player,
    private val global: () -> BrinkPlaybackSettings,
    private val intervals: () -> Pair<Int, Int>,
    private val scope: CoroutineScope,
    /** Chapter steps, play/pause, download and next episode need the service; it runs them on the player thread. */
    private val special: (BrinkHeadphoneAction) -> Unit = {},
) {
    private val app = context.applicationContext
    private val bookmarks by lazy { BrinkBookmarksStore(app) }
    private var closed = false
    private var tone: ToneGenerator? = null
    private var releaseTone: Job? = null

    fun handle(action: BrinkHeadphoneAction) {
        if (closed || BrinkStorage.restoring) return
        val id = player.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() } ?: return
        val position = player.currentPosition.coerceAtLeast(0)
        if (action == BrinkHeadphoneAction.Nothing) return
        if (!action.seeks && action != BrinkHeadphoneAction.AddBookmark) { special(action); return }
        if (action != BrinkHeadphoneAction.AddBookmark) {
            val (back, forward) = intervals()
            BrinkHeadphoneControlPolicy.seekTarget(action, position, player.duration, back, forward)?.let(player::seekTo)
            return
        }
        if (!BrinkPlusAccess.unlocked.value) return
        val epoch = BrinkStorage.restoreEpoch()
        val confirmation = global().bookmarkConfirmationSound && BrinkExperience.soundsOnCached()
        BrinkPersistenceExecutor.mutate(app, epoch) { bookmarks.add(Bookmark(id, position)) }.whenComplete { added, failure ->
            scope.launch(Dispatchers.Main.immediate) {
                if (closed || epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring) return@launch
                if (failure != null) android.util.Log.w("BrinkPlayback", "A headphone bookmark could not be saved")
                else if (added == true) {
                    if (confirmation) playConfirmation()
                    BrinkBookmarkNotifications.show(app, Bookmark(id, position), player.currentMediaItem?.mediaMetadata?.title?.toString())
                }
            }
        }
    }

    private fun playConfirmation() {
        releaseTone?.cancel()
        runCatching { tone?.release() }
        var created: ToneGenerator? = null
        tone = try {
            created = ToneGenerator(AudioManager.STREAM_MUSIC, 55)
            created.startTone(ToneGenerator.TONE_PROP_ACK, 90)
            created
        } catch (_: RuntimeException) { runCatching { created?.release() }; null }
        releaseTone = scope.launch {
            delay(250)
            runCatching { tone?.release() }; tone = null
        }
    }
    fun release() {
        closed = true
        releaseTone?.cancel(); releaseTone = null
        runCatching { tone?.release() }; tone = null
    }
}

/**
 * Every "time left" label goes through here with the "Adjust remaining time" setting. Up Next used to divide by
 * speed regardless while the player followed the setting, so one episode read "56m left" in one place and
 * "−1:07:35" in the other.
 */
internal object BrinkPlaybackTimeDisplay {
    fun remaining(positionMs: Long, durationMs: Long, speed: Float, settings: BrinkPlaybackSettings): Long =
        remaining(positionMs, durationMs, speed, settings.adjustRemainingTime)

    fun remaining(positionMs: Long, durationMs: Long, speed: Float, adjust: Boolean): Long {
        val remaining = (durationMs.coerceAtLeast(0) - positionMs.coerceAtLeast(0)).coerceAtLeast(0)
        return if (adjust && speed.isFinite() && speed in .5f..5f) (remaining / speed.toDouble()).toLong() else remaining
    }
}

/**
 * iPhone "Mark as Played" window (PodcastEpisodeCompletionSettings). Reaching the window by listening marks the episode
 * played while it keeps playing. A seek into the window is not a listen, and a pause never counts.
 */
internal object BrinkCompletionWindow {
    const val DEFAULT_SECONDS = 180
    val OPTIONS = listOf(0, 60, 120, 180, 240, 300)
    private const val SHORT_EPISODE_MS = 600_000L
    private const val MINIMUM_MS = 2_000L
    const val REQUIRED_LISTENING_MS = 2_000L

    /** Milliseconds that may remain for the episode to count as finished. */
    fun remainingWindowMs(durationMs: Long, windowSeconds: Int): Long {
        if (durationMs <= 0) return MINIMUM_MS
        if (windowSeconds <= 0) return MINIMUM_MS.coerceAtMost(durationMs)
        // Under ten minutes a flat window would be most of the episode: 10% (90% played) applies instead.
        val window = if (durationMs < SHORT_EPISODE_MS) durationMs / 10 else windowSeconds * 1_000L
        return window.coerceAtLeast(MINIMUM_MS).coerceAtMost(durationMs)
    }

    fun requiredListeningMs(durationMs: Long, windowSeconds: Int): Long =
        minOf(REQUIRED_LISTENING_MS, remainingWindowMs(durationMs, windowSeconds))

    fun inWindow(positionMs: Long, durationMs: Long, windowSeconds: Int): Boolean =
        durationMs > 0 && positionMs > 0 && durationMs - positionMs.coerceAtMost(durationMs) <= remainingWindowMs(durationMs, windowSeconds)

    fun reached(positionMs: Long, durationMs: Long, listenedInWindowMs: Long, windowSeconds: Int): Boolean =
        inWindow(positionMs, durationMs, windowSeconds) && listenedInWindowMs >= requiredListeningMs(durationMs, windowSeconds)
}

/** iPhone "Rewind on Resume" bands (PodcastResumeRewindSettings): the amount depends on how long playback was paused. */
internal object BrinkResumeRewind {
    const val DEFAULT_SHORT = 10
    const val DEFAULT_LONGER = 30
    const val DEFAULT_DAY = 120
    val OPTIONS = listOf(0, 5, 10, 15, 30, 60, 120, 300)
    private const val LONGER_MS = 30 * 60_000L
    private const val DAY_MS = 24 * 60 * 60_000L

    fun rewindMs(pausedForMs: Long, settings: BrinkPlaybackSettings): Long =
        rewindMs(pausedForMs, settings.resumeRewindShortSeconds, settings.resumeRewindLongerSeconds, settings.resumeRewindDaySeconds)

    fun rewindMs(pausedForMs: Long, shortSeconds: Int, longerSeconds: Int, daySeconds: Int): Long = when {
        pausedForMs < 0 -> 0
        pausedForMs > DAY_MS -> daySeconds * 1_000L
        pausedForMs >= LONGER_MS -> longerSeconds * 1_000L
        else -> shortSeconds * 1_000L
    }
}

/** The short confirmation tone for a saved bookmark (iPhone "Bookmark Chime"); released as soon as it has played. */
internal object BrinkBookmarkChime {
    fun play() {
        if (!BrinkExperience.soundsOnCached()) return
        val tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 55) } catch (_: RuntimeException) { return }
        if (runCatching { tone.startTone(ToneGenerator.TONE_PROP_ACK, 90) }.isFailure) { runCatching { tone.release() }; return }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { tone.release() } }, 250)
    }
}

/** Headphone Previous/Next chapter: previous restarts the chapter after its first 3 seconds, as track buttons do. */
internal object BrinkHeadphoneChapterPolicy {
    private const val RESTART_AFTER_MS = 3_000L
    fun target(timeline: BrinkChapterTimeline, positionMs: Long, next: Boolean): Long? {
        if (timeline.chapters.isEmpty()) return null
        val at = timeline.at(positionMs)
        if (next) return at.next?.startMs
        val current = at.current ?: return 0L
        return if (positionMs - current.startMs > RESTART_AFTER_MS) current.startMs else at.previous?.startMs ?: current.startMs
    }
}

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
enum class BrinkHeadphoneAction { SkipBack, SkipForward, AddBookmark }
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
) {
    val skipSilence: Boolean get() = trimMode != BrinkTrimMode.Off
    fun validated(): BrinkPlaybackSettings = apply {
        require(speed.isFinite() && speed in .5f..5f) { "Playback speed must be between 0.5× and 5×" }
        require(skipBackSeconds in 5..120 && skipForwardSeconds in 5..120) { "Skip interval must be between 5 and 120 seconds" }
        require(mediaActions.distinct().size == mediaActions.size && shelf.distinct().size == shelf.size) { "Duplicate shortcut" }
        require(newEpisodeActions.distinct().size == newEpisodeActions.size && newEpisodeActions.size <= BrinkNewEpisodeAction.MAX) { "Choose up to three notification actions" }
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
        resumeRewind = if (before.resumeRewind != after.resumeRewind) after.resumeRewind else resumeRewind,
    )
}

/** Reads an already committed small preference snapshot; save on the ordered persistence writer. */
class BrinkPlaybackSettingsStore(context: Context) {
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
            preferences.getBoolean("skipPublisherAds", false))
    }
    fun save(value: BrinkPlaybackSettings) {
        value.validated()
        check(preferences.edit().putFloat("speed", value.speed).putBoolean("skipSilence", value.skipSilence)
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
            .putBoolean("skipPublisherAds", value.skipPublisherAds).commit()) { "Playback settings could not be saved" }
    }
}

object BrinkPlaybackSettingsPolicy {
    /** Headphone choices stay global even when this show has custom audio effects. */
    fun effective(show: BrinkShowPreferences, global: BrinkPlaybackSettings): BrinkPlaybackSettings =
        global.copy(
            speed = if (show.customPlayback) show.speed else global.speed,
            trimMode = if (show.customPlayback) show.effectiveTrimMode else global.trimMode,
            volumeBoost = if (show.customPlayback) show.volumeBoost else global.volumeBoost,
            skipBackSeconds = if (show.hasCustomSkipIntervals) show.skipBackSeconds else global.skipBackSeconds,
            skipForwardSeconds = if (show.hasCustomSkipIntervals) show.skipForwardSeconds else global.skipForwardSeconds,
        )
}

internal object BrinkHeadphoneControlPolicy {
    fun seekTarget(action: BrinkHeadphoneAction, positionMs: Long, durationMs: Long,
        backSeconds: Int, forwardSeconds: Int): Long? {
        if (action == BrinkHeadphoneAction.AddBookmark) return null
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
        if (action != BrinkHeadphoneAction.AddBookmark) {
            val (back, forward) = intervals()
            BrinkHeadphoneControlPolicy.seekTarget(action, position, player.duration, back, forward)?.let(player::seekTo)
            return
        }
        val epoch = BrinkStorage.restoreEpoch()
        val confirmation = global().bookmarkConfirmationSound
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

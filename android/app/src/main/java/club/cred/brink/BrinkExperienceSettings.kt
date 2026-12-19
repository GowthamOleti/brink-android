package club.cred.brink

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** iPhone "Tap an Episode Title": what tapping an episode's title (not its buttons) does. */
internal enum class BrinkEpisodeTapAction { Details, Play, Download }

/**
 * Device-local display and interaction choices (iPhone keeps these per device, unsynced): how a hand reaches
 * rows, how much motion a person wants and whether the app makes sounds belong to the phone in use.
 */
internal data class BrinkExperienceSettings(
    /** On top of the system's Remove animations: keeps Brink's own motion restrained. */
    val reduceAnimations: Boolean = false,
    /** Tuck the tab bar into the compact pill while scrolling down. Fresh installs get it on, as on iPhone. */
    val minimiseTabBar: Boolean = false,
    /** Carousel tick and the bookmark / sleep timer chimes. */
    val interfaceSounds: Boolean = true,
    /** Library lists (Downloads, Liked, Bookmarks, History, playlists) title tap. */
    val episodeTap: BrinkEpisodeTapAction = BrinkEpisodeTapAction.Details,
    /** Use [episodeTap] in the Inbox, Search and show pages too. */
    val episodeTapEverywhere: Boolean = false,
    val walkthroughSeen: Boolean = false,
    /** The What's New version last opened; an older one shows the unread dot. */
    val whatsNewSeen: String = "",
    val highContrast: Boolean = false,
    val boldText: Boolean = false,
    val manualTranscript: Boolean = false,
    val extendedUndo: Boolean = false,
    val voiceGlow: Boolean = true,
)

internal object BrinkExperience {
    const val FAMILY = "brink-experience"
    private const val INSTALL_DEFAULTS = "installDefaultsApplied"
    @Volatile private var state: MutableStateFlow<BrinkExperienceSettings>? = null

    private fun preferences(context: Context) = BrinkStorage.preferences(context.applicationContext, FAMILY)

    fun flow(context: Context): StateFlow<BrinkExperienceSettings> = state ?: synchronized(this) {
        state ?: MutableStateFlow(read(context)).also { state = it }
    }

    fun current(context: Context): BrinkExperienceSettings = flow(context).value

    private fun read(context: Context): BrinkExperienceSettings {
        val p = preferences(context)
        val defaults = BrinkExperienceSettings()
        return BrinkExperienceSettings(
            reduceAnimations = p.getBoolean("reduceAnimations", defaults.reduceAnimations),
            highContrast = p.getBoolean("highContrast", defaults.highContrast),
            boldText = p.getBoolean("boldText", defaults.boldText),
            manualTranscript = p.getBoolean("manualTranscript", defaults.manualTranscript),
            extendedUndo = p.getBoolean("extendedUndo", defaults.extendedUndo),
            voiceGlow = p.getBoolean("voiceGlow", defaults.voiceGlow),
            minimiseTabBar = p.getBoolean("minimiseTabBar", defaults.minimiseTabBar),
            interfaceSounds = p.getBoolean("interfaceSounds", defaults.interfaceSounds),
            episodeTap = BrinkEpisodeTapAction.entries.firstOrNull { it.name == p.getString("episodeTap", null) } ?: defaults.episodeTap,
            episodeTapEverywhere = p.getBoolean("episodeTapEverywhere", defaults.episodeTapEverywhere),
            walkthroughSeen = p.getBoolean("walkthroughSeen", defaults.walkthroughSeen),
            whatsNewSeen = p.getString("whatsNewSeen", null).orEmpty(),
        )
    }

    fun update(context: Context, transform: (BrinkExperienceSettings) -> BrinkExperienceSettings) {
        val before = current(context)
        val next = transform(before)
        if (next == before) return
        (flow(context) as MutableStateFlow).value = next
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            check(preferences(app).commitChanges { putBoolean("reduceAnimations", next.reduceAnimations)
                .putBoolean("highContrast", next.highContrast)
                .putBoolean("boldText", next.boldText)
                .putBoolean("manualTranscript", next.manualTranscript)
                .putBoolean("extendedUndo", next.extendedUndo)
                .putBoolean("voiceGlow", next.voiceGlow)
                .putBoolean("minimiseTabBar", next.minimiseTabBar).putBoolean("interfaceSounds", next.interfaceSounds)
                .putString("episodeTap", next.episodeTap.name).putBoolean("episodeTapEverywhere", next.episodeTapEverywhere)
                .putBoolean("walkthroughSeen", next.walkthroughSeen).putString("whatsNewSeen", next.whatsNewSeen) })
        }
    }

    /** Interface sounds as the chime call sites read them; outside composition. */
    fun soundsOn(context: Context): Boolean = current(context).interfaceSounds

    /** For tone call sites without a context (service threads): the loaded value, or on before the family opens. */
    fun soundsOnCached(): Boolean = state?.value?.interfaceSounds ?: true

    /**
     * Gives a fresh install the iPhone's defaults, once. A phone that already has a library or saved settings keeps
     * what it does today, so an update never silently changes how playback or the tab bar behaves. Runs on the
     * persistence queue right after the playback families open.
     */
    fun applyInstallDefaults(context: Context) {
        val experience = preferences(context)
        if (experience.contains(INSTALL_DEFAULTS)) return
        val native = BrinkStorage.preferences(context.applicationContext, "brink-native")
        val fresh = BrinkInstallDefaults.isFreshInstall(native.all.keys)
        if (fresh) {
            check(native.commitChanges { putBoolean("autoPlayOnEmpty", false).putBoolean("autoOpenPlayer", false)
                .putBoolean("upNextTapToPlay", false) })
        }
        check(experience.commitChanges { putBoolean("minimiseTabBar", fresh).putBoolean(INSTALL_DEFAULTS, true) })
        state?.value = read(context)
    }
}

internal object BrinkInstallDefaults {
    /** Keys some startup code writes before the person does anything; their presence alone isn't a library. */
    private val startupOnly = setOf("lastRefreshAt", "releasesRefreshedAt", "refillFeedsAfterRestore")
    fun isFreshInstall(nativeKeys: Set<String>): Boolean = nativeKeys.all { it in startupOnly }
}

internal val LocalBrinkExperience = androidx.compose.runtime.compositionLocalOf<State<BrinkExperienceSettings>?> { null }

@Composable
internal fun rememberBrinkExperience(): State<BrinkExperienceSettings> {
    LocalBrinkExperience.current?.let { return it }
    val context = LocalContext.current.applicationContext
    val flow = remember(context) { BrinkExperience.flow(context) }
    return flow.collectAsState()
}

/** Which list an episode row lives in. Library lists follow the picker; other lists follow it only when "Also use
 *  in Inbox, Search and Shows" is on (otherwise they keep opening details, as on iPhone). */
internal enum class BrinkEpisodeTapSurface { Library, Other }

internal object BrinkEpisodeTapPolicy {
    fun action(settings: BrinkExperienceSettings, surface: BrinkEpisodeTapSurface): BrinkEpisodeTapAction =
        if (surface == BrinkEpisodeTapSurface.Library || settings.episodeTapEverywhere) settings.episodeTap
        else BrinkEpisodeTapAction.Details

    /** Download plays instead when the episode is already downloaded, downloading or can't be downloaded. */
    fun downloadInstead(action: BrinkEpisodeTapAction, downloadable: Boolean, downloadStatus: Int?): Boolean =
        action == BrinkEpisodeTapAction.Download && downloadable &&
            (downloadStatus == null || downloadStatus == android.app.DownloadManager.STATUS_FAILED)
}

/** The title-tap override for one episode row or card, or null to keep opening details. */
@Composable
internal fun rememberBrinkEpisodeTap(episode: Episode, surface: BrinkEpisodeTapSurface, downloadStatus: Int?,
    model: BrinkViewModel?, onPlay: () -> Unit): (() -> Unit)? {
    val action = BrinkEpisodeTapPolicy.action(rememberBrinkExperience().value, surface)
    return when (action) {
        BrinkEpisodeTapAction.Details -> null
        BrinkEpisodeTapAction.Play -> onPlay
        BrinkEpisodeTapAction.Download -> if (model != null && BrinkEpisodeTapPolicy.downloadInstead(action,
                BrinkPublisherVideo.canDownload(episode) && episode.audio.startsWith("https://", true), downloadStatus))
            ({ model.download(episode) }) else onPlay
    }
}

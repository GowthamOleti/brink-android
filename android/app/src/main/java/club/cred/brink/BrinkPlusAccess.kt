package club.cred.brink

import androidx.core.content.edit

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why the paywall opened. Each reason gives the paywall a headline about the feature the listener tried. */
internal enum class BrinkPlusFeature(@StringRes val title: Int) {
    ListeningStats(R.string.brink_plus_feature_stats),
    SmartDownloads(R.string.brink_plus_feature_smart_downloads),
    SmartPlaylists(R.string.brink_plus_feature_smart_playlists),
    Transcripts(R.string.brink_plus_feature_transcripts),
    Bookmarks(R.string.brink_plus_feature_bookmarks),
    PlaybackEffects(R.string.brink_plus_feature_effects),
    AdSkipping(R.string.brink_plus_feature_ads),
    Chapters(R.string.brink_plus_feature_chapters),
    AppIcons(R.string.brink_plus_feature_icons),
}

/**
 * App-wide Brink+ access: a Google Play purchase on this device or a Brink+ purchase from iPhone (Apple sign-in).
 *
 * Each source keeps its last confirmed answer in a small preferences file, so a subscriber is never refused while
 * Play or the Brink service is still answering on a cold start or offline. A source changes only when it confirms
 * a result; a failed check keeps what was known. The file is excluded from Android backups, so a new device starts
 * locked until its own stores confirm access.
 *
 * Builds that cannot sell Brink+ (TV, Automotive, XR, and phone builds without Brink's Play Billing key) lock
 * nothing: there would be no way to unlock it.
 */
internal object BrinkPlusAccess {
    private val store = BrinkPlusAccessStore(brinkPlusLocksFeatures)

    /** True when the listener can use Brink+ features (always true in builds that cannot sell it). */
    val unlocked: StateFlow<Boolean> get() = store.unlocked

    /** Whether this build sells Brink+ and therefore locks its features. */
    val locksFeatures: Boolean get() = brinkPlusLocksFeatures

    fun install(context: Context) = store.install(context)
    fun reportPlay(active: Boolean, checked: Boolean) = store.reportPlay(active, checked)
    fun reportApple(active: Boolean?) = store.reportApple(active)
}

/** [BrinkPlusAccess]'s state, separate from the build's lock setting so tests can drive both cases. */
internal class BrinkPlusAccessStore(private val locks: Boolean) {
    private var prefs: SharedPreferences? = null
    private var play = false
    private var apple = false
    private val mutableUnlocked = MutableStateFlow(!locks)
    val unlocked: StateFlow<Boolean> = mutableUnlocked.asStateFlow()

    /** Reads the cached answers. A tiny file; Brink's other startup preferences are read the same way. */
    fun install(context: Context) {
        if (prefs != null) return
        val file = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = file
        play = file.getBoolean(PLAY, false)
        apple = file.getBoolean(APPLE, false)
        publish()
    }

    /** Google Play confirmed ownership (`checked`); an unchecked result keeps the cached answer. */
    fun reportPlay(active: Boolean, checked: Boolean) {
        if (!checked && !active) return
        if (play == active) return
        play = active
        prefs?.edit { putBoolean(PLAY, active) }
        publish()
    }

    /** The Brink service confirmed iPhone access, or the Apple session ended (`false`). Null keeps the cache. */
    fun reportApple(active: Boolean?) {
        if (active == null || apple == active) return
        apple = active
        prefs?.edit { putBoolean(APPLE, active) }
        publish()
    }

    private fun publish() {
        mutableUnlocked.value = !locks || play || apple
    }

    private companion object {
        const val PREFS = "brink-plus"
        const val PLAY = "play"
        const val APPLE = "apple"
    }
}

/** Opens the Brink+ paywall, for a feature or (null) in general. Hosts without a paywall provide a no-op. */
internal val LocalBrinkPlusPaywall = staticCompositionLocalOf<(BrinkPlusFeature?) -> Unit> { {} }

@Composable
internal fun rememberBrinkPlusUnlocked(): Boolean {
    val unlocked by BrinkPlusAccess.unlocked.collectAsStateWithLifecycle()
    return unlocked
}

/**
 * Wraps a Brink+ action: runs it when Brink+ is unlocked, otherwise opens the paywall for [feature].
 * Read the current access at click time so a purchase that lands while the screen is open takes effect at once.
 */
@Composable
internal fun brinkPlusGate(feature: BrinkPlusFeature, action: () -> Unit): () -> Unit {
    val paywall = LocalBrinkPlusPaywall.current
    return { if (BrinkPlusAccess.unlocked.value) action() else paywall(feature) }
}

/**
 * For change handlers (switches, choices) that turn on a Brink+ feature: true when allowed, otherwise opens the
 * paywall and returns false. Turning a feature off, and settings made before Brink+ locked, always keep working.
 */
internal fun brinkPlusAllows(paywall: (BrinkPlusFeature?) -> Unit, feature: BrinkPlusFeature): Boolean {
    if (BrinkPlusAccess.unlocked.value) return true
    paywall(feature)
    return false
}

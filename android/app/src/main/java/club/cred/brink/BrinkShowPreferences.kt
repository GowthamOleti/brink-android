package club.cred.brink

import android.content.Context
import org.json.JSONObject

enum class BrinkShowSortOrder { Newest, Oldest }

data class BrinkShowPreferences(
    val priority: Boolean = false,
    /**
     * New-episode alerts for a followed show: on unless the listener turns the bell off, as on iPhone.
     * Saved as `episodeAlerts`. The older `notifications` key meant opt-in (off unless turned on) and
     * could not tell "never touched" from "turned off", so it is no longer read.
     */
    val notifications: Boolean = true,
    val customPlayback: Boolean = false, val speed: Float = 1f,
    val skipSilence: Boolean = false, val volumeBoost: Boolean = false,
    val skipBackSeconds: Int = 30, val skipForwardSeconds: Int = 30,
    val skipIntroSeconds: Int = 0, val skipOutroSeconds: Int = 0,
    val resumeRewind: Boolean = false,
    val sortOrder: BrinkShowSortOrder = BrinkShowSortOrder.Newest,
    val includeCompleted: Boolean = true,
    val autoDownload: Boolean = false,
    val trimMode: BrinkTrimMode = BrinkTrimMode.Off,
    val customSkipIntervals: Boolean = false,
    val autoDownloadLimit: Int? = null,
) {
    /** Boolean compatibility keeps older show overrides/backups at the existing Mild strength. */
    val effectiveTrimMode: BrinkTrimMode get() = if (!skipSilence) BrinkTrimMode.Off
        else trimMode.takeUnless { it == BrinkTrimMode.Off } ?: BrinkTrimMode.Mild
    val hasCustomSkipIntervals: Boolean get() = customSkipIntervals || skipBackSeconds != 30 || skipForwardSeconds != 30
    fun validated(): BrinkShowPreferences = apply {
        require(autoDownloadLimit == null || autoDownloadLimit in club.cred.brink.thirdparty.PocketCastsDownloadAdmission.limits) { "Invalid show download limit" }
        require(speed.isFinite() && speed in .5f..5f) { "Playback speed must be between 0.5× and 5×" }
        require(skipBackSeconds in 5..120 && skipForwardSeconds in 5..120) { "Skip interval must be between 5 and 120 seconds" }
        require(skipIntroSeconds in 0..600 && skipOutroSeconds in 0..600) { "Intro/outro skip must be at most 600 seconds" }
    }
    internal fun json(): JSONObject = JSONObject().put("priority", priority).put("episodeAlerts", notifications)
        .put("customPlayback", customPlayback).put("speed", speed).put("skipSilence", skipSilence).put("volumeBoost", volumeBoost)
        .put("skipBackSeconds", skipBackSeconds).put("skipForwardSeconds", skipForwardSeconds)
        .put("skipIntroSeconds", skipIntroSeconds).put("skipOutroSeconds", skipOutroSeconds).put("resumeRewind", resumeRewind)
        .put("sortOrder", sortOrder.name).put("includeCompleted", includeCompleted).put("autoDownload", autoDownload).put("trimMode", trimMode.name).put("customSkipIntervals", customSkipIntervals).apply { autoDownloadLimit?.let { put("autoDownloadLimit", it) } }
    companion object {
        internal fun decode(json: JSONObject): BrinkShowPreferences {
            val booleans = listOf("priority", "notifications", "episodeAlerts", "customPlayback", "skipSilence", "volumeBoost", "resumeRewind", "includeCompleted", "autoDownload", "customSkipIntervals")
            booleans.forEach { require(!json.has(it) || json.get(it) is Boolean) { "Invalid show preference $it" } }
            listOf("autoDownloadLimit", "skipBackSeconds", "skipForwardSeconds", "skipIntroSeconds", "skipOutroSeconds").forEach {
                if (json.has(it)) { val n = json.get(it); require(n is Number && n.toDouble() == n.toInt().toDouble()) { "Invalid show preference $it" } }
            }
            require(!json.has("speed") || json.get("speed") is Number)
            require(!json.has("trimMode") || json.get("trimMode") is String) { "Invalid trim mode" }
            return BrinkShowPreferences(json.optBoolean("priority", false), json.optBoolean("episodeAlerts", true),
                json.optBoolean("customPlayback", false), json.optDouble("speed", 1.0).toFloat(),
                json.optBoolean("skipSilence", false), json.optBoolean("volumeBoost", false),
                json.optInt("skipBackSeconds", 30), json.optInt("skipForwardSeconds", 30),
                json.optInt("skipIntroSeconds", 0), json.optInt("skipOutroSeconds", 0), json.optBoolean("resumeRewind", false),
                if (json.has("sortOrder")) BrinkShowSortOrder.valueOf(json.getString("sortOrder")) else BrinkShowSortOrder.Newest,
                json.optBoolean("includeCompleted", true), json.optBoolean("autoDownload", false),
                if (json.has("trimMode")) BrinkTrimMode.valueOf(json.getString("trimMode"))
                    else if (json.optBoolean("skipSilence", false)) BrinkTrimMode.Mild else BrinkTrimMode.Off,
                json.optBoolean("customSkipIntervals", false), if (json.has("autoDownloadLimit")) json.getInt("autoDownloadLimit") else null).validated()
        }
    }
}

/** Call decoding/writes on the shared persistence worker, never from composition or audio processing. */
internal class BrinkShowPreferencesStore(context: Context) {
    val preferences = BrinkStorage.preferences(context.applicationContext, FAMILY)
    fun snapshot(): Map<String, BrinkShowPreferences> = preferences.all.mapValues { (_, raw) ->
        val text = raw as? String ?: error("Invalid saved show preferences")
        require(text.length <= 4096)
        BrinkShowPreferences.decode(JSONObject(text))
    }
    fun get(id: String): BrinkShowPreferences = preferences.getString(id, null)?.let {
        require(it.length <= 4096); BrinkShowPreferences.decode(JSONObject(it))
    } ?: BrinkShowPreferences()
    fun save(id: String, value: BrinkShowPreferences) {
        require(id.isNotBlank() && id.length <= 4096)
        val editor = preferences.edit()
        if (value.validated() == BrinkShowPreferences()) editor.remove(id) else editor.putString(id, value.json().toString())
        check(editor.commit())
    }
    fun restore(json: JSONObject) {
        val decoded = decodeMap(json)
        val editor = preferences.edit().clear()
        decoded.forEach { (id, value) -> if (value != BrinkShowPreferences()) editor.putString(id, value.json().toString()) }
        check(editor.commit())
    }
    companion object {
        const val FAMILY = "brink-show-preferences"
        fun encodeMap(values: Map<String, BrinkShowPreferences>): JSONObject = JSONObject().apply {
            values.forEach { (id, value) -> if (value != BrinkShowPreferences()) put(id, value.json()) }
        }
        fun decodeMap(json: JSONObject): Map<String, BrinkShowPreferences> {
            require(json.length() <= 10_000) { "Too many show settings" }
            return json.keys().asSequence().associateWith { id ->
                require(id.isNotBlank() && id.length <= 4096)
                BrinkShowPreferences.decode(json.getJSONObject(id))
            }
        }
    }
}

internal object BrinkShowPlaybackPolicy {
    fun effective(show: BrinkShowPreferences, speed: Float, trim: Boolean, boost: Boolean): BrinkShowPreferences =
        if (show.customPlayback) show else show.copy(speed = speed, skipSilence = trim, volumeBoost = boost, trimMode = if (trim) BrinkTrimMode.Mild else BrinkTrimMode.Off)
    fun initialPosition(position: Long, introSeconds: Int): Long = if (position == 0L) introSeconds * 1000L else position
    fun resumePosition(position: Long, pausedForMs: Long, enabled: Boolean): Long =
        if (enabled && pausedForMs >= 30_000 && position > 0) (position - 5_000).coerceAtLeast(0) else position
    fun reachesOutro(position: Long, duration: Long, seconds: Int): Boolean =
        seconds > 0 && duration > seconds * 1000L && position >= duration - seconds * 1000L
}

/** Restore completion is a separate event: SQL preference callbacks can precede gate release. */
internal object BrinkShowPreferencesEvents {
    private val restoreListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    fun addRestoreListener(listener: () -> Unit) { restoreListeners.add(listener) }
    fun removeRestoreListener(listener: () -> Unit) { restoreListeners.remove(listener) }
    fun restoreCompleted() { restoreListeners.forEach { it() } }
}

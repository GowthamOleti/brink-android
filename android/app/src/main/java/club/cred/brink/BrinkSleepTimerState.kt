package club.cred.brink

import android.content.Context
import org.json.JSONObject
import java.util.UUID

enum class BrinkSleepMode { Off, Time, Episodes, Chapters }
data class BrinkSleepTimerState(
    val mode: BrinkSleepMode = BrinkSleepMode.Off,
    val deadlineMs: Long = 0,
    val durationMs: Long = 0,
    val remainingCount: Int = 0,
    val requestedCount: Int = 0,
    val finishedAtMs: Long = 0,
    val lastMode: BrinkSleepMode = BrinkSleepMode.Off,
    val generation: String = "",
    val lastEndedEpisodeId: String? = null,
) { val active: Boolean get() = mode != BrinkSleepMode.Off }
data class BrinkSleepSettings(
    val autoRestart: Boolean = false,
    val shakeToRestart: Boolean = false,
    val customMinutes: Int = 30,
    val episodeCount: Int = 1,
    val chapterCount: Int = 1,
) {
    fun validated(): BrinkSleepSettings = apply {
        require(customMinutes in 1..240 && episodeCount in 1..240 && chapterCount in 1..240) { "Bedtime values must be between 1 and 240" }
    }
}

/** Durable commands and boundary state, not a per-second countdown writer. Call mutations on the shared writer. */
object BrinkSleepStore {
    private fun prefs(context: Context) = BrinkStorage.preferences(context.applicationContext, "brink-native")
    fun snapshot(context: Context): BrinkSleepTimerState {
        val prefs = prefs(context)
        val value = prefs.getString("sleepTimer", null)
        if (value != null) return decode(JSONObject(value))
        // Existing installations have only the legacy time deadline. Never discard an armed timer.
        val legacy = prefs.getLong("sleepUntil", 0)
        return if (legacy <= 0) BrinkSleepTimerState() else BrinkSleepTimerState(BrinkSleepMode.Time, legacy,
            (legacy - System.currentTimeMillis()).coerceIn(1, 240 * 60_000L), lastMode = BrinkSleepMode.Time, generation = "legacy:$legacy")
    }
    fun settings(context: Context): BrinkSleepSettings {
        val raw = prefs(context).getString("sleepSettings", null) ?: return BrinkSleepSettings()
        return decodeSettings(JSONObject(raw))
    }
    internal fun decodeSettings(value: JSONObject): BrinkSleepSettings {
        for (key in listOf("autoRestart", "shakeToRestart")) require(!value.has(key) || value.get(key) is Boolean)
        fun count(key: String, default: Int): Int {
            if (!value.has(key)) return default
            val number = value.get(key); require(number is Number && number.toDouble() == number.toInt().toDouble())
            return number.toInt()
        }
        return BrinkSleepSettings(value.optBoolean("autoRestart"), value.optBoolean("shakeToRestart"),
            count("customMinutes", 30), count("episodeCount", 1), count("chapterCount", 1)).validated()
    }
    internal fun encodeSettings(value: BrinkSleepSettings): JSONObject = JSONObject()
        .put("autoRestart", value.autoRestart).put("shakeToRestart", value.shakeToRestart)
        .put("customMinutes", value.customMinutes).put("episodeCount", value.episodeCount).put("chapterCount", value.chapterCount)

    fun saveSettings(context: Context, value: BrinkSleepSettings) {
        check(prefs(context).edit().putString("sleepSettings", encodeSettings(value.validated()).toString()).commit())
    }
    fun startMinutes(context: Context, minutes: Int) = BrinkStorage.transaction(context) {
        require(minutes in 1..240)
        write(context, BrinkSleepTimerState(mode = BrinkSleepMode.Time, deadlineMs = System.currentTimeMillis() + minutes * 60_000L,
            durationMs = minutes * 60_000L, lastMode = BrinkSleepMode.Time, generation = UUID.randomUUID().toString()))
    }
    fun startEpisodes(context: Context, count: Int) = startCount(context, count, BrinkSleepMode.Episodes)
    fun startChapters(context: Context, count: Int) = startCount(context, count, BrinkSleepMode.Chapters)
    private fun startCount(context: Context, count: Int, mode: BrinkSleepMode) = BrinkStorage.transaction(context) {
        require(count in 1..240)
        val previous = settings(context)
        saveSettings(context, if (mode == BrinkSleepMode.Episodes) previous.copy(episodeCount = count) else previous.copy(chapterCount = count))
        write(context, BrinkSleepTimerState(mode = mode, remainingCount = count, requestedCount = count,
            lastMode = mode, generation = UUID.randomUUID().toString()))
    }
    fun addMinutes(context: Context, minutes: Int) = BrinkStorage.transaction(context) {
        require(minutes in 1..240)
        val value = snapshot(context)
        if (value.mode == BrinkSleepMode.Time) write(context, value.copy(deadlineMs = Math.addExact(value.deadlineMs, minutes * 60_000L),
            generation = UUID.randomUUID().toString()))
    }
    fun restart(context: Context) = BrinkStorage.transaction(context) {
        val value = snapshot(context)
        val mode = if (value.active) value.mode else value.lastMode
        when (mode) {
            BrinkSleepMode.Time -> if (value.durationMs > 0) write(context, value.copy(mode = mode, deadlineMs = System.currentTimeMillis() + value.durationMs,
                finishedAtMs = 0, generation = UUID.randomUUID().toString()))
            BrinkSleepMode.Episodes, BrinkSleepMode.Chapters -> if (value.requestedCount > 0) write(context,
                value.copy(mode = mode, remainingCount = value.requestedCount, finishedAtMs = 0, generation = UUID.randomUUID().toString()))
            BrinkSleepMode.Off -> Unit
        }
    }
    fun cancel(context: Context) = write(context, BrinkSleepTimerState(generation = UUID.randomUUID().toString()))
    internal fun update(context: Context, generation: String, transform: (BrinkSleepTimerState) -> BrinkSleepTimerState): Boolean = BrinkStorage.transaction(context) {
        val current = snapshot(context)
        if (current.generation != generation) return@transaction false
        write(context, transform(current)); true
    }
    private fun write(context: Context, value: BrinkSleepTimerState) {
        val editor = prefs(context).edit().putString("sleepTimer", encode(value).toString())
        if (value.mode == BrinkSleepMode.Time) editor.putLong("sleepUntil", value.deadlineMs) else editor.remove("sleepUntil")
        check(editor.commit())
    }
    internal fun encode(value: BrinkSleepTimerState): JSONObject = JSONObject().put("mode", value.mode.name).put("deadlineMs", value.deadlineMs)
        .put("durationMs", value.durationMs).put("remainingCount", value.remainingCount).put("requestedCount", value.requestedCount)
        .put("finishedAtMs", value.finishedAtMs).put("lastMode", value.lastMode.name).put("generation", value.generation)
        .put("lastEndedEpisodeId", value.lastEndedEpisodeId ?: JSONObject.NULL)
    internal fun decode(json: JSONObject): BrinkSleepTimerState {
        fun number(key: String): Long {
            val raw = json.opt(key) ?: return 0
            require(raw is Number && raw.toDouble().isFinite() && raw.toDouble() >= 0 && raw.toDouble() == raw.toLong().toDouble())
            return raw.toLong()
        }
        val remaining = number("remainingCount"); val requested = number("requestedCount")
        require(remaining in 0..240 && requested in 0..240)
        val mode = BrinkSleepMode.valueOf(json.getString("mode"))
        val duration = number("durationMs"); require(duration <= 240 * 60_000L)
        val value = BrinkSleepTimerState(mode, number("deadlineMs"), duration, remaining.toInt(), requested.toInt(), number("finishedAtMs"),
            BrinkSleepMode.valueOf(json.optString("lastMode", "Off")), json.optString("generation"),
            if (json.isNull("lastEndedEpisodeId")) null else json.getString("lastEndedEpisodeId"))
        require(value.generation.length <= 200)
        require(mode != BrinkSleepMode.Time || value.deadlineMs > 0 && duration > 0)
        require(mode !in setOf(BrinkSleepMode.Episodes, BrinkSleepMode.Chapters) || remaining > 0 && requested > 0)
        return value
    }
}

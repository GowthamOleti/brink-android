package club.cred.brink

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.net.ConnectivityManager
import org.json.JSONArray
import org.json.JSONObject

enum class BrinkDownloadManagementAction { CancelActive, ClearFailed, RetryFailed, DeletePlayed, DeleteAll, DeleteUnplayed, DeleteInProgress }
data class BrinkDownloadManagementResult(val processed: Int, val skipped: Int, val remaining: Int = 0)

internal object BrinkDownloadManagementPolicy {
    /** Deletion actions also honour [keepLiked] (Pocket Casts manual cleanup "include starred" off). */
    fun matches(action: BrinkDownloadManagementAction, status: Int, pendingSlot: Boolean, completed: Boolean,
        inProgress: Boolean = false, liked: Boolean = false, keepLiked: Boolean = false): Boolean =
        !(keepLiked && liked && action in deletions) && when (action) {
        BrinkDownloadManagementAction.CancelActive -> pendingSlot || status in BrinkDownloads.ACTIVE_PHASES
        BrinkDownloadManagementAction.ClearFailed, BrinkDownloadManagementAction.RetryFailed -> status == DownloadManager.STATUS_FAILED
        BrinkDownloadManagementAction.DeletePlayed -> status == DownloadManager.STATUS_SUCCESSFUL && completed
        BrinkDownloadManagementAction.DeleteAll -> status == DownloadManager.STATUS_SUCCESSFUL
        BrinkDownloadManagementAction.DeleteUnplayed -> status == DownloadManager.STATUS_SUCCESSFUL && !completed && !inProgress
        BrinkDownloadManagementAction.DeleteInProgress -> status == DownloadManager.STATUS_SUCCESSFUL && !completed && inProgress
    }
    val deletions = setOf(BrinkDownloadManagementAction.DeletePlayed, BrinkDownloadManagementAction.DeleteAll,
        BrinkDownloadManagementAction.DeleteUnplayed, BrinkDownloadManagementAction.DeleteInProgress)
    /** Lexicographic cursor advances across protected rows so an old protected prefix cannot starve cleanup. */
    fun page(ids: Collection<String>, after: String, limit: Int = 32): List<String> = ids.sorted().filter { it > after }.take(limit.coerceIn(1, 32))
    fun rotating(ids: Collection<String>, cursor: Int, limit: Int): List<String> {
        val sorted = ids.sorted(); if (sorted.isEmpty()) return emptyList()
        return List(minOf(limit, sorted.size)) { sorted[(cursor.mod(sorted.size) + it) % sorted.size] }
    }
}

internal object BrinkDownloadConstraints {
    fun chargingAllowed(context: Context, required: Boolean): Boolean {
        if (!required) return true
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1) in setOf(BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL)
    }
    fun dataSaverBlocks(context: Context): Boolean = try {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        manager.isActiveNetworkMetered && manager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    } catch (_: SecurityException) { true }
}

/** Additive strict codec shared by settings persistence and portable backups. Active transfers stay device-local. */
internal object BrinkDownloadAutomationCodec {
    fun encode(value: BrinkDownloadAutomationSettings): JSONObject = value.validated().let {
        JSONObject().put("autoDownloadUpNext", it.autoDownloadUpNext).put("cleanupPlayed", it.cleanupPlayed)
            .put("wifiOnly", it.wifiOnly).put("perShowLimit", it.perShowLimit).put("enabled", it.enabled)
            .put("autoDownloadOnFollow", it.autoDownloadOnFollow).put("onlyWhenCharging", it.onlyWhenCharging).put("playlistIds", JSONArray(it.playlistIds.sorted()))
            .apply { if (it.playlistLimits.isNotEmpty()) put("playlistLimits", JSONObject().apply { it.playlistLimits.toSortedMap().forEach { (id, n) -> put(id, n) } }) }
            .put("allFollowedShows", it.allFollowedShows).put("followDownloadCount", it.followDownloadCount)
            .put("cleanupAfterDays", it.cleanupAfterDays).put("keepAtMost", it.keepAtMost).put("addDownloadsToUpNext", it.addDownloadsToUpNext)
            .apply {
                if (it.allFollowedOptOuts.isNotEmpty()) put("allFollowedOptOuts", JSONArray(it.allFollowedOptOuts.sorted()))
                it.storageLimitMb?.let { mb -> put("storageLimitMb", mb) }
            }
    }
    fun decode(json: JSONObject): BrinkDownloadAutomationSettings {
        listOf("autoDownloadUpNext", "cleanupPlayed", "wifiOnly", "enabled", "onlyWhenCharging", "autoDownloadOnFollow",
            "allFollowedShows", "addDownloadsToUpNext").forEach {
            require(!json.has(it) || json.get(it) is Boolean) { "Invalid download setting $it" }
        }
        if (json.has("perShowLimit")) { val n = json.get("perShowLimit"); require(n is Number && n.toDouble() == n.toInt().toDouble()) }
        val ids = json.optJSONArray("playlistIds") ?: if (json.has("playlistIds")) error("Invalid download playlists") else JSONArray()
        require(ids.length() <= 500)
        val selected = LinkedHashSet<String>()
        repeat(ids.length()) { val id = ids.get(it); require(id is String && selected.add(id)) { "Invalid download playlist" } }
        val limits = if (!json.has("playlistLimits")) emptyMap() else (json.opt("playlistLimits") as? JSONObject ?: error("Invalid playlist download limits")).let { rows ->
            rows.keys().asSequence().associateWith { id -> (rows.get(id) as? Number)?.takeIf { n -> n.toDouble() == n.toInt().toDouble() }?.toInt() ?: error("Invalid playlist download limit") }
        }
        val optOuts = json.optJSONArray("allFollowedOptOuts")?.let { rows -> (0 until minOf(rows.length(), 5000)).mapNotNull { rows.opt(it) as? String }
            .filter { it.isNotBlank() && it.length <= 4096 }.toSet() }.orEmpty()
        // Newer settings fall back to their defaults rather than failing an older or hand-edited backup.
        fun choice(key: String, options: List<Int>, fallback: Int) = (json.opt(key) as? Number)?.toInt()?.takeIf { it in options } ?: fallback
        return BrinkDownloadAutomationSettings(json.optBoolean("autoDownloadUpNext"), json.optBoolean("cleanupPlayed"), json.optBoolean("wifiOnly", true),
            json.optInt("perShowLimit", 3), json.optBoolean("enabled", true), json.optBoolean("onlyWhenCharging"), selected, json.optBoolean("autoDownloadOnFollow"), limits,
            allFollowedShows = json.optBoolean("allFollowedShows"), allFollowedOptOuts = optOuts,
            followDownloadCount = choice("followDownloadCount", BrinkDownloadAutomationSettings.FOLLOW_COUNTS, 1),
            cleanupAfterDays = choice("cleanupAfterDays", BrinkDownloadAutomationSettings.CLEANUP_DAYS, 0),
            keepAtMost = choice("keepAtMost", BrinkDownloadAutomationSettings.KEEP_LIMITS, 0),
            storageLimitMb = (json.opt("storageLimitMb") as? Number)?.toInt()?.takeIf { it in BrinkDownloadAutomationSettings.STORAGE_LIMITS_MB },
            addDownloadsToUpNext = json.optBoolean("addDownloadsToUpNext")).validated()
    }
}

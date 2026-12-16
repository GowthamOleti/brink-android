package club.cred.brink

import androidx.core.content.edit

import android.app.DownloadManager
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.TreeMap

/** A device-local migration for DownloadManager requests made before the enqueue journal. */
internal class BrinkLegacyDownloadRecovery(
    private val context: Context,
    private val device: SharedPreferences,
    private val manager: DownloadManager,
    private val owner: String,
) {
    // A null unresolved set is an overflow marker. A targeted retry can still stream the OS cursor.
    data class Scan(val afterId: Long, val ceiling: Long, val unresolved: Set<Long>?, val complete: Boolean)
    data class Page(val scan: Scan, val rows: List<BrinkDownloadRepairInventory.Row>)
    data class Match(val row: BrinkDownloadRepairInventory.Row, val hasPath: Boolean, val ambiguous: Boolean = false)

    companion object {
        private const val KEY = "legacy-download-scan-v1"
        private const val PAGE_SIZE = BrinkDownloadRepairInventory.CHUNK_SIZE
        private val filename = Regex("([0-9a-f]{64})(?:-[0-9]+)?\\.audio")
    }

    private fun state(): Scan {
        val value = device.getString(KEY, null)?.let(::JSONObject)
        if (value == null || value.optString("owner") != owner) return Scan(0L, Long.MAX_VALUE, emptySet(), false)
        val unresolved = value.optJSONArray("unresolved")?.let { rows ->
            (0 until rows.length()).mapTo(mutableSetOf()) { rows.getLong(it) }
        }
        return Scan(value.getLong("after"), value.getLong("ceiling"), unresolved, value.getBoolean("complete"))
    }

    fun hasUnscannedTransfers(): Boolean = !state().complete
    fun needsAdmissionCheck(): Boolean = state().let { !it.complete || it.unresolved?.isEmpty() != true }
    fun mayOwn(downloadId: Long): Boolean = state().let {
        downloadId <= it.ceiling && (!it.complete || it.unresolved == null || downloadId in it.unresolved)
    }

    fun invalidate() {
        device.edit { remove(KEY) }
    }

    /** Keeps a bounded page even though the platform cursor is ordered by last modification time. */
    fun nextPage(claimed: Set<Long>): Page? {
        val state = state()
        if (state.complete) return null
        val rows = TreeMap<Long, BrinkDownloadRepairInventory.Row>()
        var more = false
        val latest = BrinkDownloadRepairInventory.visitLegacyRows(manager, claimed) { row ->
            if (row.id > state.afterId && row.id <= state.ceiling &&
                (pathHash(row) != null || secureSource(row) || labels(row) != null)) {
                rows[row.id] = row
                if (rows.size > PAGE_SIZE) {
                    rows.pollLastEntry()
                    more = true
                }
            }
        }
        return Page(Scan(if (rows.isEmpty()) state.afterId else rows.lastKey(), minOf(state.ceiling, latest), state.unresolved, !more),
            rows.values.toList())
    }

    fun commit(page: Page, unresolved: Set<Long>) {
        val retained = page.scan.unresolved?.let { (it + unresolved).takeIf { ids -> ids.size <= PAGE_SIZE } }
        check(editor(page.scan.copy(unresolved = retained)).commit())
    }

    fun settled(downloadIds: Set<Long>) {
        val scan = state()
        if (scan.complete && scan.unresolved != null && scan.unresolved.any(downloadIds::contains)) {
            editor(scan.copy(unresolved = scan.unresolved - downloadIds)).apply()
        }
    }

    private fun editor(scan: Scan): SharedPreferences.Editor = device.edit().putString(KEY,
        JSONObject().put("owner", owner).put("after", scan.afterId).put("ceiling", scan.ceiling)
            .put("unresolved", scan.unresolved?.let(::JSONArray) ?: JSONObject.NULL).put("complete", scan.complete).toString())

    /** One scan for the entire page or one explicit request, with at most one row retained per episode. */
    fun matches(episodes: List<Episode>, claimed: Set<Long>, ceiling: Long? = null): Map<String, Match> {
        if (episodes.isEmpty()) return emptyMap()
        val state = state()
        if (state.complete && state.unresolved?.isEmpty() == true) return emptyMap()
        val upperId = ceiling ?: state.ceiling
        val byHash = episodes.associateBy { BrinkDownloadCopyStore.filename(it.id).removeSuffix(".audio") }
        val bySource = episodes.groupBy { it.audio }
        val byLabels = episodes.groupBy { it.title.take(512) to it.showTitle.take(512) }
        val matches = mutableMapOf<String, Match>()
        fun add(episode: Episode, row: BrinkDownloadRepairInventory.Row, hasPath: Boolean) {
            val previous = matches[episode.id]
            if (previous == null || hasPath && !previous.hasPath) matches[episode.id] = Match(row, hasPath)
            else if (hasPath == previous.hasPath && row.id != previous.row.id) matches[episode.id] = previous.copy(ambiguous = true)
        }
        BrinkDownloadRepairInventory.visitLegacyRows(manager, claimed, state.unresolved.takeIf { state.complete }) { row ->
            if (row.id > upperId) return@visitLegacyRows
            val hash = pathHash(row)
            if (hash != null) byHash[hash]?.let { add(it, row, hasPath = true) }
            else {
                // A redirect or refreshed feed can change the URL before the destination is visible.
                // Labels can hold off a duplicate request until stronger evidence is available.
                bySource[row.sourceUri]?.forEach { add(it, row, hasPath = false) }
                byLabels[labels(row)]?.forEach { add(it, row, hasPath = false) }
            }
        }
        return matches
    }

    fun resolve(row: BrinkDownloadRepairInventory.Row): Episode? {
        val hash = pathHash(row)
        if (hash != null) return BrinkCatalogStore.previewForDownloadHash(context, hash)
        if (row.localUri != null || !row.hasActive || !secureSource(row)) return null
        val title = row.title?.takeIf { it.isNotBlank() } ?: return null
        val showTitle = row.description?.takeIf { it.isNotBlank() } ?: return null
        if (!BrinkCatalogStore.isPresent(context)) return null
        var matched: String? = null
        for (showId in BrinkCatalogStore.showIds(context)) {
            if (showId == "local-files" || !sameLabel(showTitle, BrinkCatalogStore.header(context, showId).getString("title"))) continue
            for (key in BrinkCatalogStore.browseKeys(context, showId)) {
                if (key.audio == row.sourceUri && sameLabel(title, key.title)) {
                    if (matched != null && matched != key.id) return null
                    matched = key.id
                }
            }
        }
        return matched?.let { BrinkCatalogStore.preview(context, it) }
    }

    fun identifies(episode: Episode, row: BrinkDownloadRepairInventory.Row): Boolean =
        if (row.localUri == null) row.hasActive && row.sourceUri == episode.audio && resolve(row)?.id == episode.id
        else trustedFile(episode.id, row) != null

    fun stillIdentifies(episodeId: String, candidate: BrinkDownloadRepairInventory.Row, fresh: BrinkDownloadRepairInventory.Row): Boolean =
        if (fresh.localUri != null) trustedFile(episodeId, fresh) != null
        else fresh.hasActive && candidate.localUri == null && fresh.sourceUri == candidate.sourceUri &&
            fresh.title == candidate.title && fresh.description == candidate.description

    fun trustedFile(episodeId: String, row: BrinkDownloadRepairInventory.Row): File? {
        val file = BrinkDownloadReconciliationPolicy.filePath(row.localUri)?.let(::File) ?: return null
        val expected = BrinkDownloadCopyStore.filename(episodeId)
        if (pathHash(row) != expected.removeSuffix(".audio")) return null
        val parent = file.parentFile ?: return null
        val verifiedRoot = BrinkDownloadCopyStore.fileForUri(context, episodeId, android.net.Uri.fromFile(File(parent, expected)).toString())
            ?.parentFile ?: return null
        return File(verifiedRoot, file.name)
    }

    private fun pathHash(row: BrinkDownloadRepairInventory.Row): String? = BrinkDownloadReconciliationPolicy.filePath(row.localUri)
        ?.substringAfterLast('/')?.let { filename.matchEntire(it)?.groupValues?.get(1) }

    private fun secureSource(row: BrinkDownloadRepairInventory.Row): Boolean = row.sourceUri?.let(BrinkDownloadRedirects::secureUri) != null

    private fun labels(row: BrinkDownloadRepairInventory.Row): Pair<String, String>? {
        val title = row.title?.takeIf { it.isNotBlank() } ?: return null
        val description = row.description?.takeIf { it.isNotBlank() } ?: return null
        return title.take(512) to description.take(512)
    }

    private fun sameLabel(saved: String, current: String): Boolean = saved == current || saved == current.take(512)
}

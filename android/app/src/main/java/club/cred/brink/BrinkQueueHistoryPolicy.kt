package club.cred.brink

import java.security.MessageDigest

/** Device-local undo metadata. Limits reject a capture; they never truncate the real queue. */
internal object BrinkQueueHistoryPolicy {
    const val MAX_ENTRIES = 16
    const val MAX_IDS = 10_000
    const val MAX_ID_CHARS = 4096
    const val MAX_TOTAL_CHARS = 256 * 1024
    const val PAGE_IDS = 100
    const val PAGE_CHARS = 16 * 1024
    const val MAX_PAGES = 128

    fun accepts(ids: List<String>): Boolean = ids.size <= MAX_IDS &&
        ids.all { it.isNotBlank() && it.length <= MAX_ID_CHARS } &&
        ids.sumOf { it.length.toLong() } <= MAX_TOTAL_CHARS && ids.distinct().size == ids.size

    fun missing(saved: List<String>, pending: Collection<String>, current: String?): List<String> {
        val seen = pending.toHashSet()
        current?.let(seen::add)
        return saved.filter(seen::add)
    }

    fun digest(ids: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        ids.forEach { id ->
            val bytes = id.toByteArray(Charsets.UTF_8)
            digest.update(byteArrayOf((bytes.size ushr 24).toByte(), (bytes.size ushr 16).toByte(), (bytes.size ushr 8).toByte(), bytes.size.toByte()))
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun pages(ids: List<String>): List<List<String>> {
        require(accepts(ids))
        val pages = mutableListOf<List<String>>()
        var page = mutableListOf<String>(); var chars = 0
        ids.forEach { id ->
            if (page.isNotEmpty() && (page.size == PAGE_IDS || chars + id.length > PAGE_CHARS)) {
                pages += page; page = mutableListOf(); chars = 0
            }
            page += id; chars += id.length
        }
        if (page.isNotEmpty()) pages += page
        require(pages.size <= MAX_PAGES)
        return pages
    }
}

internal data class BrinkQueueHistoryHeader(val id: String, val label: String, val createdAt: Long, val count: Int)
internal data class BrinkQueueHistoryPage(val generation: String, val entries: List<BrinkQueueHistoryHeader>, val nextOffset: Int?)
internal data class BrinkQueueHistoryIdsPage(val generation: String, val header: BrinkQueueHistoryHeader, val ids: List<String>, val nextOffset: Int?)
internal data class BrinkQueueHistorySnapshot(val generation: String, val header: BrinkQueueHistoryHeader, val pendingIds: List<String>)
internal data class BrinkQueueHistoryResolved(val generation: String, val header: BrinkQueueHistoryHeader,
    val restoreEpoch: Long, val pendingIds: List<String>, val missingIdsCount: Int)

internal enum class BrinkQueueHistoryAction { Replace, AddMissing }

internal sealed interface BrinkQueueHistoryCapture {
    data class Saved(val header: BrinkQueueHistoryHeader) : BrinkQueueHistoryCapture
    data object Duplicate : BrinkQueueHistoryCapture
    data object Stale : BrinkQueueHistoryCapture
    data object TooLarge : BrinkQueueHistoryCapture
    data object Failed : BrinkQueueHistoryCapture
}

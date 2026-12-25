package club.cred.brink

import java.net.URI
import java.util.Locale

/**
 * Matches the same podcast release across exact episode IDs, shared `(showId, guid)`,
 * and alternate http/https or host-cased audio URLs without conflating local files or distinct editions.
 */
internal object BrinkQueueIdentity {
    fun normalizedAudioKey(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val upgraded = if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else trimmed
        if (!upgraded.startsWith("https://", ignoreCase = true)) return ""
        return runCatching {
            val uri = URI(upgraded)
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return ""
            val port = if (uri.port == 443 || uri.port == 80) -1 else uri.port
            URI("https", uri.userInfo, host, port, uri.path.orEmpty(), uri.query, null).toASCIIString()
        }.getOrDefault("")
    }

    fun sameRelease(a: Episode, b: Episode): Boolean {
        if (a.id == b.id) return true
        if (a.guid.isNotBlank() && b.guid.isNotBlank() && a.showId == b.showId && a.guid == b.guid) return true
        val keyA = normalizedAudioKey(a.audio)
        if (keyA.isEmpty()) return false
        return keyA == normalizedAudioKey(b.audio)
    }

    fun findMatchingId(target: Episode, candidates: List<Episode>): String? =
        candidates.firstOrNull { sameRelease(target, it) }?.id

    fun deduplicatePending(current: Episode?, pending: List<Episode>): List<String> {
        val kept = mutableListOf<Episode>()
        for (episode in pending) {
            if (current != null && sameRelease(current, episode)) continue
            if (kept.any { sameRelease(it, episode) }) continue
            kept.add(episode)
        }
        return kept.map { it.id }
    }
}

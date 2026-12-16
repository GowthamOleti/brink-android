package club.cred.brink

import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Match the publisher's primary language, allowing regional and script variants. */
internal fun onboardingLanguageMatches(selected: String, declared: String): Boolean {
    if (declared.isBlank() || declared.length > 35) return false
    val tag = runCatching {
        Locale.Builder().setLanguageTag(declared.trim().replace('_', '-')).build().language
    }.getOrNull() ?: return false
    if (tag.isBlank() || tag in setOf("und", "mul", "zxx", "mis")) return false
    val language = Locale.forLanguageTag(selected)
    return tag == language.language || (tag.length == 3 && runCatching { language.isO3Language }.getOrNull() == tag)
}

/** The directory has no reliable language field. Only cache small feed declarations,
 * never episode bodies or a pass/fail decision tied to a previous app language. */
internal class BrinkOnboardingLanguages(private val probe: suspend (String) -> String) {
    private val declarations = BrinkDirectoryCache<String>(capacity = 192)
    private val permits = Semaphore(4)

    private suspend fun verified(show: Show, code: String): Show? {
        val url = show.feedUrl
        val tag = declarations.get(url) ?: permits.withPermit {
            declarations.get(url) ?: try {
                withTimeoutOrNull(3_000) { probe(url) }?.also { declarations.put(url, it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } ?: return null
        return if (onboardingLanguageMatches(code, tag)) show.copy(language = tag) else null
    }

    suspend fun filter(shows: List<Show>, code: String, limit: Int): List<Show> = coroutineScope {
        val matches = mutableListOf<Show>()
        // Preserve directory order and stop as soon as the shelf is full.
        for (batch in shows.chunked(4)) {
            matches += batch.map { async { verified(it, code) } }.awaitAll().filterNotNull()
            if (matches.size >= limit) break
        }
        matches.take(limit)
    }
}

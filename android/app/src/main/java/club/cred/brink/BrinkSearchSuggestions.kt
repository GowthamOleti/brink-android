@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.core.content.edit

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Type-ahead query suggestions (iPhone BrinkSearchQuerySuggester). Completions come from the listener's recent
 * searches and followed shows, plus the Brink edge's terms and the live results' show names once those land.
 * Pure ranking; the composable debounces and merges.
 */
internal object BrinkSearchSuggester {
    enum class Source(val weight: Int) { Recent(30), Followed(20), RemoteTerm(15), LiveResult(5) }

    /** Normalized once at construction, so a keystroke only pays for prefix and contains checks. */
    class Candidate(text: String, val source: Source) {
        val text: String = text.trim()
        val key: String = normalized(this.text)
    }

    const val DEFAULT_LIMIT = 5

    /** Ranked completions for [query]; never the query itself. */
    fun suggestions(query: String, candidates: List<Candidate>, additional: List<Candidate> = emptyList(),
        limit: Int = DEFAULT_LIMIT): List<String> {
        val match = Match(query)
        if (match.needle.isEmpty() || limit <= 0) return emptyList()
        data class Hit(val text: String, val score: Int, val length: Int, val order: Int)
        val best = HashMap<String, Hit>()
        var order = 0
        for (candidate in candidates.asSequence() + additional.asSequence()) {
            val index = order++
            val base = match.score(candidate.key) ?: continue
            val score = base + candidate.source.weight
            val existing = best[candidate.key]
            if (existing != null && existing.score >= score) continue
            best[candidate.key] = Hit(candidate.text, score, candidate.text.length, existing?.order ?: index)
        }
        return best.values.sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.length }.thenBy { it.order })
            .take(limit).map { it.text }
    }

    /** What still matches the instant a key is pressed, so typing never blanks the list or shows a stale miss. */
    fun narrowing(current: List<String>, query: String): List<String> {
        val match = Match(query)
        if (match.needle.isEmpty()) return emptyList()
        return current.filter { match.score(normalized(it)) != null }
    }

    /** 100 for a whole-string prefix, 70 for a word prefix, 40 for a substring once the needle is 3+ characters. */
    private class Match(query: String) {
        val needle = normalized(query)
        private val wordPrefix = " $needle"
        private val allowSubstring = needle.length >= 3
        fun score(candidate: String): Int? = when {
            candidate.isEmpty() || candidate == needle -> null
            candidate.startsWith(needle) -> 100
            candidate.contains(wordPrefix) -> 70
            allowSubstring && candidate.contains(needle) -> 40
            else -> null
        }
    }

    fun normalized(raw: String): String = BrinkSettingsSearch.fold(raw).split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")
}

/** The Brink edge's predictive terms (`/v1/search-suggestions`, the route the iPhone calls). */
internal object BrinkSearchSuggestionsClient {
    private const val ORIGIN = "https://brink-recent-releases.oletigowtham8803.workers.dev"
    @Volatile private var routeMissing = false
    private val cache = object : LinkedHashMap<String, List<String>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > 24
    }

    suspend fun terms(query: String, region: String, limit: Int = 8): List<String>? {
        val term = query.trim()
        if (term.length < 2 || routeMissing) return null
        val key = "$region|${term.lowercase(Locale.ROOT)}"
        synchronized(cache) { cache[key] }?.let { return it }
        return withContext(Dispatchers.IO) {
            val url = URL("$ORIGIN/v1/search-suggestions?q=${URLEncoder.encode(term, "UTF-8")}&limit=${limit.coerceIn(1, 12)}" +
                "&country=${region.lowercase(Locale.ROOT)}")
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000; connection.readTimeout = 5_000
                connection.setRequestProperty("Accept", "application/json")
                val status = connection.responseCode
                if (status in listOf(404, 410, 501)) { routeMissing = true; return@withContext null }
                if (status !in 200..299) return@withContext null
                // Small answers; a cap keeps a misbehaving edge from filling memory.
                val body = connection.inputStream.use { it.readNBytesCompat(64 * 1024) }.toString(Charsets.UTF_8)
                val json = JSONObject(body)
                if (!json.optBoolean("ok")) return@withContext null
                val rows = json.optJSONArray("terms") ?: JSONArray()
                val result = List(minOf(rows.length(), 12)) { rows.optString(it) }.map(String::trim).filter { it.length in 1..120 }
                synchronized(cache) { cache[key] = result }
                result
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            finally { connection.disconnect() }
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (out.size() < limit) {
            val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}

/**
 * Suggestions for the field while it is being typed in. Local completions follow each key at once; the edge's
 * terms arrive after a 250 ms pause. All ranking runs off the main thread.
 */
@Composable
internal fun rememberBrinkSearchSuggestions(query: String, enabled: Boolean, recent: List<String>, shows: List<Show>,
    followed: Set<String>, liveShows: List<Show>, region: String): List<String> {
    val corpus by produceState(emptyList<BrinkSearchSuggester.Candidate>(), recent, shows, followed, enabled) {
        if (!enabled) return@produceState
        value = withContext(Dispatchers.Default) {
            recent.map { BrinkSearchSuggester.Candidate(it, BrinkSearchSuggester.Source.Recent) } +
                shows.asSequence().filter { it.id in followed && it.title.isNotBlank() }
                    .map { BrinkSearchSuggester.Candidate(it.title, BrinkSearchSuggester.Source.Followed) }.toList()
        }
    }
    var remote by remember { mutableStateOf("" to emptyList<String>()) }
    LaunchedEffect(query, enabled, region) {
        if (!enabled || query.length < 2) return@LaunchedEffect
        delay(250)
        BrinkSearchSuggestionsClient.terms(query, region)?.let { remote = query to it }
    }
    val live = remember(liveShows) { liveShows.take(12).map { BrinkSearchSuggester.Candidate(it.title, BrinkSearchSuggester.Source.LiveResult) } }
    var shown by remember { mutableStateOf(emptyList<String>()) }
    // Each key narrows the last ranked list at once; the ranked pass follows.
    val visible = remember(query, shown) { BrinkSearchSuggester.narrowing(shown, query) }
    LaunchedEffect(query, corpus, remote, live, enabled) {
        if (!enabled || query.isBlank()) { shown = emptyList(); return@LaunchedEffect }
        delay(80)
        shown = withContext(Dispatchers.Default) {
            // The edge's answer for an earlier prefix still helps while it matches.
            val remoteTerms = if (remote.first.isNotEmpty() && BrinkSearchSuggester.normalized(query)
                    .startsWith(BrinkSearchSuggester.normalized(remote.first)))
                remote.second.map { BrinkSearchSuggester.Candidate(it, BrinkSearchSuggester.Source.RemoteTerm) } else emptyList()
            BrinkSearchSuggester.suggestions(query, corpus, remoteTerms + live)
        }
    }
    return if (enabled && query.isNotBlank()) visible else emptyList()
}

internal fun LazyListScope.brinkSearchSuggestions(suggestions: List<String>, pick: (String) -> Unit) {
    if (suggestions.isEmpty()) return
    items(suggestions, key = { "suggestion:$it" }, contentType = { "suggestion" }) { suggestion ->
        val feedback = LocalBrinkFeedback.current
        val label = stringResource(R.string.brink_p15_search_for, suggestion)
        ListItem(content = { Text(suggestion, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(BrinkSymbols.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.CallMade, null, Modifier.rotate(-90f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            onClick = { feedback(BrinkHaptic.Selection); pick(suggestion) },
            modifier = Modifier.semantics { contentDescription = label })
    }
}

/** A show or episode opened from Search (iPhone SearchHistoryStore). Small: names and an artwork link only. */
internal data class BrinkRecentOpen(val episode: Boolean, val id: String, val title: String, val subtitle: String,
    val artworkUrl: String, val feedUrl: String)

internal object BrinkSearchRecents {
    const val MAX = 20
    private const val FAMILY = "brink-search-recents"
    private const val KEY = "opens"

    fun add(current: List<BrinkRecentOpen>, open: BrinkRecentOpen): List<BrinkRecentOpen> =
        (listOf(open) + current.filterNot { it.episode == open.episode && it.id == open.id }).take(MAX)

    fun read(context: Context): List<BrinkRecentOpen> = runCatching {
        val rows = JSONArray(BrinkStorage.preferences(context, FAMILY).getString(KEY, "[]"))
        (0 until minOf(rows.length(), MAX)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id").takeIf { it.isNotBlank() && it.length <= 2048 } ?: return@mapNotNull null
            BrinkRecentOpen(row.optBoolean("episode"), id, row.optString("title").take(300), row.optString("subtitle").take(300),
                row.optString("artwork").takeIf { it.startsWith("https://") }.orEmpty().take(2048),
                row.optString("feed").take(2048))
        }
    }.getOrDefault(emptyList())

    fun write(context: Context, opens: List<BrinkRecentOpen>) {
        val rows = JSONArray()
        opens.take(MAX).forEach { rows.put(JSONObject().put("episode", it.episode).put("id", it.id).put("title", it.title)
            .put("subtitle", it.subtitle).put("artwork", it.artworkUrl).put("feed", it.feedUrl)) }
        BrinkStorage.preferences(context, FAMILY).edit { putString(KEY, rows.toString()) }
    }

    fun show(show: Show) = BrinkRecentOpen(false, show.id, show.title, show.publisher, show.artworkUrl, show.feedUrl)
    fun episode(episode: Episode) = BrinkRecentOpen(true, episode.id, episode.title, episode.showTitle,
        episode.artworkUrl, episode.feedUrl)
}

/** The search page's recently opened shows and episodes, read once off the main thread. */
@Stable
internal class BrinkSearchRecentsState(private val context: Context, private val scope: kotlinx.coroutines.CoroutineScope) {
    var opens by mutableStateOf(emptyList<BrinkRecentOpen>())
        private set
    fun load() { scope.launch { opens = withContext(Dispatchers.IO) { BrinkSearchRecents.read(context) } } }
    fun record(open: BrinkRecentOpen) = save(BrinkSearchRecents.add(opens, open))
    fun remove(open: BrinkRecentOpen) = save(opens - open)
    fun clear() = save(emptyList())
    private fun save(next: List<BrinkRecentOpen>) {
        opens = next
        scope.launch(Dispatchers.IO) { BrinkSearchRecents.write(context, next) }
    }
}

@Composable
internal fun rememberBrinkSearchRecents(): BrinkSearchRecentsState {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember { BrinkSearchRecentsState(context, scope).also { it.load() } }
}

internal fun LazyListScope.brinkRecentOpens(opens: List<BrinkRecentOpen>, open: (BrinkRecentOpen) -> Unit,
    remove: (BrinkRecentOpen) -> Unit) {
    items(opens.take(8), key = { "recent-open:${it.episode}:${it.id}" }, contentType = { "recent-open" }) { item ->
        val feedback = LocalBrinkFeedback.current
        ListItem(onClick = { feedback(BrinkHaptic.Selection); open(item) },
            content = { Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(listOf(stringResource(if (item.episode) R.string.brink_p15_recent_episode
                else R.string.brink_p15_recent_show), item.subtitle).filter(String::isNotBlank).joinToString(" · "),
                maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Cover(R.drawable.brink_podcast_placeholder, size = 48.dp, artworkUrl = item.artworkUrl) },
            trailingContent = { IconButton(shapes = IconButtonDefaults.shapes(), onClick = { remove(item) }) {
                Icon(BrinkSymbols.Close, stringResource(R.string.brink_ui_remove_from_recent_searches_389121, item.title))
            } })
    }
}

/** Reads text from a picked or captured image and turns it into a search (iPhone "Search using a photo"). */
@Stable
internal class BrinkPhotoSearchState {
    var choosing by mutableStateOf(false)
    var analyzing by mutableStateOf(false)
    var failure by mutableStateOf<Int?>(null)
}

@Composable
internal fun BrinkPhotoSearch(state: BrinkPhotoSearchState, search: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val hasCamera = remember { app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var captureFile by remember { mutableStateOf<File?>(null) }
    fun analyze(uri: Uri, cleanup: () -> Unit = {}) {
        state.analyzing = true
        scope.launch {
            val query = try { BrinkImageText.searchQuery(app, uri) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { state.failure = R.string.brink_p15_photo_unreadable; null }
                finally { withContext(Dispatchers.IO) { cleanup() } }
            state.analyzing = false
            when {
                query != null -> search(query)
                state.failure == null -> state.failure = R.string.brink_p15_photo_nothing
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(::analyze) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = captureFile
        captureFile = null
        if (saved && file != null) analyze(Uri.fromFile(file)) { file.delete() } else file?.delete()
    }
    if (state.choosing) BrinkAlertDialog(onDismissRequest = { state.choosing = false },
        title = { Text(stringResource(R.string.brink_p15_photo_title)) },
        text = { Text(stringResource(R.string.brink_p15_photo_body)) },
        confirmButton = {
            BrinkConnectedRow(if (hasCamera) 2 else 1) { index, segment ->
                if (hasCamera && index == 0) FilledTonalButton(onClick = {
                    state.choosing = false
                    // A temporary photo in the share cache (the only FileProvider root); deleted once read.
                    val file = File(File(app.cacheDir, "shares").apply { mkdirs() }, "search-photo.jpg")
                    captureFile = file
                    runCatching { camera.launch(FileProvider.getUriForFile(app, app.packageName + ".shares", file)) }
                        .onFailure { captureFile = null; state.failure = R.string.brink_p15_photo_unreadable }
                }, modifier = segment.modifier, interactionSource = segment.source, shapes = segment.buttonShapes) {
                    Text(stringResource(R.string.brink_p15_photo_take))
                } else FilledTonalButton(onClick = {
                    state.choosing = false
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }, modifier = segment.modifier, interactionSource = segment.source, shapes = segment.buttonShapes) {
                    Text(stringResource(R.string.brink_p15_photo_choose))
                }
            }
        },
        dismissButton = { TextButton(onClick = { state.choosing = false }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_ui_cancel_19766e))
        } })
    state.failure?.let { message ->
        BrinkAlertDialog(onDismissRequest = { state.failure = null },
            title = { Text(stringResource(R.string.brink_p15_photo_error_title)) },
            text = { Text(stringResource(message)) },
            confirmButton = { TextButton(onClick = { state.failure = null }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(android.R.string.ok))
            } })
    }
}

@Composable
internal fun BrinkPhotoSearchButton(state: BrinkPhotoSearchState, enabled: Boolean) {
    val feedback = LocalBrinkFeedback.current
    if (state.analyzing) LoadingIndicator(Modifier.size(40.dp))
    else IconButton(onClick = { feedback(BrinkHaptic.Press); state.choosing = true }, enabled = enabled,
        shapes = IconButtonDefaults.shapes()) {
        Icon(Icons.Default.PhotoCamera, stringResource(R.string.brink_p15_photo_title))
    }
}

/** On-device text recognition for one image, shared by onboarding screenshots and Search. */
internal object BrinkImageText {
    /** The likeliest show name or topic in the image, or null when it holds no searchable text. */
    suspend fun searchQuery(context: Context, uri: Uri): String? {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val lines = BrinkOnboardingScreenshots.recognize(context, recognizer, uri)
            return BrinkOnboardingScreenshots.candidates(lines).firstOrNull()
        } finally { recognizer.close() }
    }
}

/** iPhone Search's Bookmarks scope: saved passages and notes on this phone, searched without the network. */
internal data class BrinkBookmarkSearch(val query: String, val matches: List<Pair<Bookmark, Episode?>>, val total: Int)

@Composable
internal fun rememberBrinkBookmarkSearch(model: BrinkViewModel, bookmarks: List<Bookmark>, query: String, enabled: Boolean): BrinkBookmarkSearch? {
    val result by produceState<BrinkBookmarkSearch?>(null, model, bookmarks, query, enabled) {
        if (!enabled) { value = null; return@produceState }
        if (query.isNotBlank()) delay(200)
        value = try {
            val order = model.bookmarkIndex(bookmarks, BrinkBookmarkQuery(text = query))
            val shown = order.take(BOOKMARK_SEARCH_LIMIT).map { bookmarks[it] }
            val previews = model.bookmarkPreviews(shown.map(Bookmark::episodeId).distinct())
            BrinkBookmarkSearch(query, shown.map { it to previews[it.episodeId] }, order.size)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { BrinkBookmarkSearch(query, emptyList(), 0) }
    }
    return result
}

private const val BOOKMARK_SEARCH_LIMIT = 60

internal fun LazyListScope.brinkBookmarkSearchResults(search: BrinkBookmarkSearch?, totalBookmarks: Int, query: String,
    playable: Boolean, play: (Bookmark, Episode) -> Unit) {
    if (search == null) { item(key = "bookmark-search-loading") { BrinkRowSkeletons() }; return }
    item(key = "bookmark-search-count") {
        Text(pluralStringResource(R.plurals.brink_p15_bookmarks_showing, totalBookmarks, search.total, totalBookmarks),
            Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (search.matches.isEmpty()) item(key = "bookmark-search-empty") {
        EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), stringResource(R.string.brink_p15_bookmarks_none),
            icon = BrinkSymbols.BookmarkBorder, style = BrinkEmptyStyle.Search, centerInList = true)
    }
    items(search.matches, key = { (bookmark, _) -> "bookmark-search:${bookmark.episodeId}:${bookmark.positionMs}" },
        contentType = { "bookmark-search" }) { (bookmark, episode) ->
        val feedback = LocalBrinkFeedback.current
        val origin = when {
            query.isBlank() -> null
            bookmark.note.contains(query.trim(), true) -> R.string.brink_p15_bookmark_match_note
            bookmark.excerpt.contains(query.trim(), true) -> R.string.brink_p15_bookmark_match_passage
            else -> null
        }
        val text = bookmark.note.ifBlank { bookmark.excerpt }.ifBlank { episode?.title.orEmpty() }
        ListItem(onClick = { if (episode != null && playable) { feedback(BrinkHaptic.Press); play(bookmark, episode) } },
            enabled = episode != null && playable,
            overlineContent = { Text(listOfNotNull(timestamp(bookmarkPlaybackTimeMs(bookmark.positionMs)),
                origin?.let { stringResource(it) }).joinToString(" · ")) },
            content = { Text(rememberBrinkSearchHighlight(text, query), maxLines = 3, overflow = TextOverflow.Ellipsis) },
            supportingContent = episode?.let { { Text(listOf(it.title, it.showTitle).filter(String::isNotBlank).joinToString(" · "),
                maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            leadingContent = { Cover(episode?.artwork ?: R.drawable.brink_podcast_placeholder, size = 48.dp,
                artworkUrl = episode?.let { brinkEpisodeArtwork(it, BrinkArtworkSurface.Home) }.orEmpty()) },
            trailingContent = { Icon(BrinkSymbols.PlayArrow, null) })
    }
}

/** All Podcasts or Bookmarks, as a connected pair under the field. */
@Composable
internal fun BrinkSearchScopePicker(bookmarks: Boolean, choose: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val feedback = LocalBrinkFeedback.current
    BrinkConnectedRow(2, modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) { index, segment ->
        val option = index == 1
        ToggleButton(checked = bookmarks == option, onCheckedChange = { feedback(BrinkHaptic.Selection); choose(option) },
            modifier = segment.modifier, interactionSource = segment.source, shapes = segment.shapes) {
            Text(stringResource(if (option) R.string.brink_p15_scope_bookmarks else R.string.brink_p15_scope_all_podcasts), maxLines = 1)
        }
    }
}

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import androidx.compose.ui.res.stringResource
import androidx.core.text.util.LinkifyCompat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import club.cred.brink.thirdparty.PocketCastsShowNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

/** HTML is parsed once off-main. No WebView, scripts, image fetching, or per-playback-tick parsing. */
@Composable
internal fun BrinkShowNotes(episode: Episode, onSeek: (Long) -> Unit) {
    key(episode.id) {
        val context = LocalContext.current.applicationContext
        val repository = remember(context) { BrinkRepository(context) }
        var attempt by remember { mutableIntStateOf(0) }
        val detail by produceState<NotesDetailState>(
            // Notes already on the episode show in the first frame instead of after a skeleton frame.
            if (episode.detailsLoaded) NotesDetailState.Ready(episode) else NotesDetailState.Loading, episode, attempt) {
            value = try {
                val full = if (episode.detailsLoaded) episode else withContext(Dispatchers.IO) { repository.episodeDetails(episode.id) }
                if (full == null) NotesDetailState.Failed else NotesDetailState.Ready(full)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { NotesDetailState.Failed }
        }
        when (val ready = detail) {
            NotesDetailState.Loading -> BrinkTextSkeleton(paragraphs = 2)
            NotesDetailState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Text(stringResource(R.string.brink_ui_episode_notes_could_not_load_your_saved_library_is_f8e6d2))
                TextButton(onClick = { attempt++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_retry_942087)) }
            }
            is NotesDetailState.Ready -> Column {
                BrinkBooks(ready.episode, emptyList(), onSeek)
                EpisodeNotes(ready.episode, onSeek)
            }
        }
    }
}

private sealed interface NotesDetailState {
    data object Loading : NotesDetailState
    data object Failed : NotesDetailState
    data class Ready(val episode: Episode) : NotesDetailState
}

@Composable
private fun EpisodeNotes(episode: Episode, onSeek: (Long) -> Unit) {
    val html = episode.notesHtml.ifBlank { episode.description }
    if (html.isBlank()) {
        Text(stringResource(R.string.brink_ui_the_publisher_has_not_included_episode_notes_3c193b), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    // Keyed on the episode, not the text: the page shows the description until the full notes load, and
    // resetting on that swap flashed a skeleton between them. The parse below keeps the old text until ready.
    key(episode.id) {
        val seek by rememberUpdatedState(onSeek)
        val duration by rememberUpdatedState(episode.durationSeconds)
        val uri by rememberUpdatedState(LocalUriHandler.current)
        val listener = remember { LinkInteractionListener { annotation ->
            val url = (annotation as? LinkAnnotation.Url)?.url ?: return@LinkInteractionListener
            val position = PocketCastsShowNotes.seekPosition(url)
            if (position != null) seek(position.coerceAtMost(duration.takeIf { it > 0 }?.times(1000) ?: Long.MAX_VALUE))
            else if (runCatching { URI(url).scheme?.lowercase() in setOf("http", "https", "mailto") }.getOrDefault(false)) {
                runCatching { uri.openUri(url) }
            }
        } }
        val chunks by produceState<List<AnnotatedString>?>(null, html) {
            value = withContext(Dispatchers.Default) {
                brinkShowNotesChunks(brinkShowNotesText(html, listener))
            }
        }
        val ready = chunks
        if (ready == null) BrinkTextSkeleton(paragraphs = 2)
        else if (ready.size <= 1) Text(ready.firstOrNull() ?: AnnotatedString(""), style = MaterialTheme.typography.bodyLarge)
        else Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            val style = MaterialTheme.typography.bodyLarge
            ready.forEach { paragraph -> Text(paragraph, style = style) }
        }
    }
}

private const val SHOW_NOTES_CHUNK_THRESHOLD = 4_000

/** Split very long show notes on paragraph breaks so layout never builds one giant StaticLayout. */
internal fun brinkShowNotesChunks(notes: AnnotatedString): List<AnnotatedString> {
    if (notes.length <= SHOW_NOTES_CHUNK_THRESHOLD) return listOf(notes)
    val text = notes.text
    val result = ArrayList<AnnotatedString>()
    var start = 0
    while (start < text.length) {
        val split = text.indexOf("\n\n", start)
        if (split < 0) {
            if (start < text.length) result.add(notes.subSequence(start, text.length))
            break
        }
        if (split > start) result.add(notes.subSequence(start, split))
        start = split + 2
        while (start < text.length && text[start] == '\n') start++
    }
    return if (result.isEmpty()) listOf(notes) else result
}

private val showNotesLinkStyle = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))

internal fun brinkShowNotesText(html: String, onLink: LinkInteractionListener): AnnotatedString {
    val parsed = AnnotatedString.fromHtml(PocketCastsShowNotes.convertTimesToLinks(html),
        linkStyles = showNotesLinkStyle, linkInteractionListener = onLink)
    val first = parsed.text.indexOfFirst { !it.isWhitespace() }
    if (first < 0) return AnnotatedString("")
    val notes = parsed.subSequence(first, parsed.text.indexOfLast { !it.isWhitespace() } + 1)
    val plain = SpannableString(notes.text)
    if (!LinkifyCompat.addLinks(plain, Linkify.WEB_URLS)) return notes
    val builder = AnnotatedString.Builder(notes)
    plain.getSpans(0, plain.length, URLSpan::class.java).forEach { webLink ->
        val start = plain.getSpanStart(webLink)
        val end = plain.getSpanEnd(webLink)
        if (notes.getLinkAnnotations(start, end).isEmpty()) {
            builder.addLink(LinkAnnotation.Url(webLink.url, showNotesLinkStyle, onLink), start, end)
        }
    }
    return builder.toAnnotatedString()
}

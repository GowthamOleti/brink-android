@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.itemsIndexed

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

internal data class BrinkBook(val title: String, val at: Long?, val author: String? = null)

internal object BrinkBookMentions {
    private val marker = Regex("""(?i)\b(?:books? (?:called|titled|named|mentioned|recommended)|book|novel|memoir|reading list|just read|recommend reading)\b[ :,–—-]*""")
    private val title = Regex("""^(?:["“‘]([^"”’\n]{2,100})["”’]|([\p{Lu}\d][\p{L}\d’'-]*(?: +(?:(?:of|the|and|in|to|on|for|a|with) +)?[\p{Lu}\d][\p{L}\d’'-]*){0,11}))""")
    private val author = Regex("""^\s*,?\s*by +([\p{Lu}][\p{L}.’'-]*(?: +[\p{Lu}][\p{L}.’'-]*){1,4})""")
    private val by = Regex("""^(.{2,96}?) +by +([\p{Lu}][\p{L}.’'-]*(?: +[\p{Lu}][\p{L}.’'-]*){1,4})""")
    private val sentenceBreak = Regex("[.!?] +")
    private val stopWords = setOf("i", "it", "the", "that", "is", "my", "we", "this", "a", "you", "what", "and", "he", "she")
    fun find(notes: String, cues: List<TranscriptCue>, check: () -> Unit = {}): List<BrinkBook> {
        val found = linkedMapOf<String, BrinkBook>()
        fun scan(text: String, at: Long?, markerLimit: Int = text.length) {
            for (match in marker.findAll(text)) {
                if (found.size >= 24 || match.range.first >= markerLimit) break
                val start = match.range.last + 1
                val part = text.substring(start, minOf(text.length, start + 180))
                val pair = by.find(part)?.takeIf { !sentenceBreak.containsMatchIn(it.groupValues[1]) }
                val name = title.find(part)
                val raw = pair?.groupValues?.get(1) ?: name?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: continue
                val clean = raw.trim(' ', '"', '“', '”', '‘', '’', ',', '.')
                if (clean.length !in 2..100 || clean.lowercase() in stopWords) continue
                val writer = pair?.groupValues?.get(2) ?: name?.let { author.find(part.drop(it.value.length))?.groupValues?.get(1) }
                val key = clean.lowercase()
                val previous = found[key]
                if (previous == null || previous.at == null && at != null) found[key] = BrinkBook(clean, at, writer ?: previous?.author)
            }
        }
        for ((i, cue) in cues.withIndex()) {
            if (i % 32 == 0) check()
            if (found.size >= 24) break
            val text = cue.text.take(2048)
            if (!marker.containsMatchIn(text)) continue
            val span = buildString {
                append(text)
                for (j in i + 1 until minOf(i + 13, cues.size)) {
                    if (length - text.length >= 180 || cues[j].startMs - cues[j - 1].endMs > 3000) break
                    append(' ').append(cues[j].text.take(180))
                }
            }
            scan(span, cue.startMs.takeIf { it >= 0 }, text.length)
        }
        notes.take(100_000).lineSequence().forEach { check(); scan(it.take(4096), null) }
        return found.values.toList()
    }

    /** Local, discardable index. One vote per title per episode, no transcript text. */
    @Synchronized fun index(dir: File, show: String, episode: String, books: List<BrinkBook>, transcript: Boolean): List<Pair<String, Int>> {
        val root = File(dir, "book-mentions")
        val file = File(root, BrinkAdPrints.hash(show))
        if (books.isEmpty() && !file.exists()) return emptyList()
        if (!root.exists()) root.mkdirs()
        val data = runCatching { if (file.length() in 1..300_000) JSONObject(file.readText()) else JSONObject() }.getOrElse { JSONObject() }
        val id = BrinkAdPrints.hash(episode) + if (transcript) "-t" else "-n"
        if (books.isNotEmpty() || data.has(id)) {
            data.remove(id)
            data.put(id, org.json.JSONArray(books.map { it.title }))
            while (data.length() > 48) data.remove(data.keys().next())
            val tmp = File(root, "pending")
            tmp.writeText(data.toString())
            check(tmp.renameTo(file))
            root.listFiles()?.sortedByDescending { it.lastModified() }?.drop(48)?.forEach { it.delete() }
        }
        val votes = mutableMapOf<String, MutableSet<String>>()
        for (key in data.keys()) {
            val titles = data.getJSONArray(key)
            for (i in 0 until titles.length()) votes.getOrPut(titles.getString(i)) { mutableSetOf() }.add(key.take(64))
        }
        return votes.map { it.key to it.value.size }.filter { it.second > 1 }.sortedByDescending { it.second }.take(5)
    }
}

@Composable
internal fun BrinkBooks(episode: Episode, cues: List<TranscriptCue>, onSeek: (Long) -> Unit, showStatus: Boolean = false) {
    val context = LocalContext.current
    var open by remember(episode.id) { mutableStateOf(false) }
    var lookupFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val result by produceState<Result<Pair<List<BrinkBook>, List<Pair<String, Int>>>>?>(null, episode.id, cues, episode.description, episode.notesHtml, retry) {
        value = null
        try {
            value = withContext(Dispatchers.IO) {
                val notes = android.text.Html.fromHtml(episode.notesHtml.ifBlank { episode.description }.take(100_000),
                    android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                val books = BrinkBookMentions.find(notes, cues) { ensureActive() }
                val ranking = runCatching { BrinkBookMentions.index(context.cacheDir, episode.showId, episode.id, books, cues.isNotEmpty()) }
                    .getOrDefault(emptyList())
                Result.success(books to ranking)
            }
        } catch (c: CancellationException) { throw c }
        catch (e: Exception) { value = Result.failure(e) }
    }
    val books = result?.getOrNull()
    if (result?.isFailure == true) TextButton(onClick = { retry++ }) { Text(stringResource(R.string.brink_books_retry)) }
    if (books == null || books.first.isEmpty() && books.second.isEmpty()) {
        if (showStatus && result == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (showStatus && books != null) BrinkListeningHint(stringResource(R.string.brink_books_empty))
        return
    }
    TextButton(onClick = { open = true }, shapes = ButtonDefaults.shapes()) {
        Icon(BrinkSymbols.ViewList, null, Modifier.size(20.dp))
        Spacer(Modifier.width(BrinkSpacing.space75))
        Text(stringResource(R.string.brink_books), style = MaterialTheme.typography.labelLarge)
        Icon(BrinkSymbols.KeyboardArrowRight, null, Modifier.size(20.dp))
    }
    if (open) BrinkPlaybackModalSheet(stringResource(R.string.brink_books), { open = false },
        headerIcon = BrinkSymbols.ViewList, itemSpacing = BrinkSpacing.space25) { dismiss ->
        item {
            Column {
                BrinkListeningEpisode(episode)
                BrinkListeningHint(stringResource(R.string.brink_books_help))
            }
        }
        itemsIndexed(books.first) { index, book ->
            val at = book.at
            fun lookup() {
                val query = Uri.encode(listOfNotNull(book.title, book.author).joinToString(" "))
                lookupFailed = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://openlibrary.org/search?q=$query"))) }.isFailure
            }
            BrinkListeningRow(book.title, book.author.orEmpty(), index, books.first.size,
                leading = { Icon(BrinkSymbols.OpenInNew, stringResource(R.string.brink_books_open)) },
                trailing = {
                    if (at != null) FilledTonalButton(onClick = { dismiss(); onSeek(at) }, shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = BrinkSpacing.space100, vertical = BrinkSpacing.space75)) {
                        Icon(BrinkSymbols.PlayArrow, stringResource(R.string.brink_ui_play_436e61), Modifier.size(18.dp))
                        Text(BrinkShareLinks.clock(at), style = MaterialTheme.typography.labelLarge.brinkTabular())
                    }
                }, onClick = ::lookup)
        }
        if (lookupFailed) item { BrinkListeningHint(stringResource(R.string.brink_books_error)) }
        if (books.second.isNotEmpty()) {
            item { Box(Modifier.padding(vertical = BrinkSpacing.space150)) {
                BrinkSettingsHeading(stringResource(R.string.brink_books_popular))
            } }
            itemsIndexed(books.second) { _, (title, n) ->
                Row(Modifier.fillMaxWidth().padding(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text("×$n", style = MaterialTheme.typography.titleLargeEmphasized.brinkTabular())
                }
            }
        }
    }
}

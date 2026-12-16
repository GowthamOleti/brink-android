@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * iPhone Folder History: the layouts before the last [LIMIT] folder edits, so an earlier arrangement can come back.
 * Device-local, in one small file read only when the history opens or a folder edit is saved. Shows only by ID.
 */
internal object BrinkFolderHistory {
    const val LIMIT = 10
    /** Keeps the file small even for a large library; the oldest layouts go first. */
    private const val MAX_CHARS = 256 * 1024
    private const val FILE = "brink-folder-history.json"

    data class Entry(val savedAt: Long, val folders: List<BrinkFolder>) {
        val shows: Int get() = folders.sumOf { it.showIds.size }
    }

    private fun file(context: Context) = AtomicFile(File(context.applicationContext.filesDir, FILE))

    fun read(context: Context): List<Entry> = runCatching {
        val raw = file(context).readFully().toString(Charsets.UTF_8)
        decode(JSONArray(raw))
    }.getOrDefault(emptyList())

    /** Call on the persistence writer with the layout an edit is about to replace. */
    fun record(context: Context, before: List<BrinkFolder>, after: List<BrinkFolder>, now: Long = System.currentTimeMillis()) {
        if (before == after || before.isEmpty()) return
        val next = trimmed(listOf(Entry(now, before)) + read(context).filterNot { it.folders == before })
        val target = file(context)
        val stream = target.startWrite()
        try {
            stream.write(encode(next).toString().toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
        } catch (failure: Exception) { target.failWrite(stream); throw failure }
    }

    fun clear(context: Context) { file(context).delete() }

    /** Newest first, at most [LIMIT] layouts and [MAX_CHARS] of JSON. */
    fun trimmed(entries: List<Entry>): List<Entry> {
        val kept = ArrayList<Entry>()
        var chars = 2
        for (entry in entries.take(LIMIT)) {
            chars += encodeEntry(entry).toString().length + 1
            if (chars > MAX_CHARS && kept.isNotEmpty()) break
            kept += entry
        }
        return kept
    }

    /**
     * The layout to save when restoring [entry]: shows no longer in the library drop out, folders a smart playlist
     * still points at stay so the playlist keeps its source, and each show sits in one folder only.
     */
    fun restorable(entry: Entry, current: List<BrinkFolder>, referenced: Set<String>, known: (String) -> Boolean): List<BrinkFolder> {
        val placed = HashSet<String>()
        val restored = entry.folders.map { folder -> folder.copy(showIds = folder.showIds.filter { known(it) && placed.add(it) }) }
        val ids = restored.mapTo(HashSet()) { it.id }
        val kept = current.filter { it.id in referenced && it.id !in ids }
            .map { folder -> folder.copy(showIds = folder.showIds.filter { placed.add(it) }) }
        return restored + kept
    }

    private fun encodeEntry(entry: Entry) = JSONObject().put("at", entry.savedAt).put("folders", JSONArray().apply {
        entry.folders.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("shows", JSONArray(it.showIds))) }
    })

    fun encode(entries: List<Entry>): JSONArray = JSONArray().apply { entries.forEach { put(encodeEntry(it)) } }

    fun decode(array: JSONArray): List<Entry> = (0 until minOf(array.length(), LIMIT)).mapNotNull { index ->
        runCatching {
            val row = array.getJSONObject(index)
            val folders = row.getJSONArray("folders")
            Entry(row.getLong("at"), (0 until folders.length()).map { at ->
                val folder = folders.getJSONObject(at)
                val shows = folder.getJSONArray("shows")
                BrinkFolder(folder.getString("id"), folder.getString("name"), List(shows.length()) { shows.getString(it) })
            })
        }.getOrNull()
    }
}

/** Settings → Import & export → Folder history. */
@Composable
internal fun BrinkFolderHistoryAction(model: BrinkViewModel, enabled: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    BrinkSettingsAction(stringResource(R.string.brink_p15_au_folder_history), stringResource(R.string.brink_p15_au_folder_history_help),
        BrinkSymbols.History, enabled) { open = true }
    if (open) BrinkFolderHistorySheet(model, enabled) { open = false }
}

@Composable
private fun BrinkFolderHistorySheet(model: BrinkViewModel, enabled: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val feedback = LocalBrinkFeedback.current
    var reload by remember { mutableIntStateOf(0) }
    val entries by produceState<List<BrinkFolderHistory.Entry>?>(null, reload) {
        value = withContext(Dispatchers.IO) { BrinkFolderHistory.read(context) }
    }
    var confirm by remember { mutableStateOf<BrinkFolderHistory.Entry?>(null) }
    val format = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT) }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_au_folder_history), onDismiss, headerIcon = BrinkSymbols.History) { _ ->
        item { Text(stringResource(R.string.brink_p15_au_folder_history_body), style = MaterialTheme.typography.bodyMedium) }
        val list = entries
        when {
            list == null -> item { BrinkInlineLoadingIndicator() }
            list.isEmpty() -> item {
                Text(stringResource(R.string.brink_p15_au_folder_history_empty), Modifier.padding(vertical = BrinkSpacing.space200),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> item { BrinkSettingsSection(stringResource(R.string.brink_p15_au_folder_history_earlier)) {
                list.forEach { entry ->
                    ListItem(content = { Text(format.format(java.util.Date(entry.savedAt))) },
                        supportingContent = { Text(pluralStringResource(R.plurals.brink_p15_au_folder_history_row, entry.folders.size,
                            entry.folders.size, entry.folders.take(3).joinToString(", ") { it.name })) },
                        leadingContent = { Icon(BrinkSymbols.History, null) },
                        enabled = enabled, onClick = { feedback(BrinkHaptic.Press); confirm = entry },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                }
            } }
        }
    }
    confirm?.let { entry ->
        BrinkAlertDialog(onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.brink_p15_au_folder_restore_title)) },
            text = { Text(stringResource(R.string.brink_p15_au_folder_restore_body)) },
            confirmButton = { TextButton(onClick = {
                confirm = null; feedback(BrinkHaptic.Confirm)
                if (model.restoreFolderLayout(entry)) { reload++; onDismiss() }
            }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_au_folder_restore)) } },
            dismissButton = { TextButton(onClick = { confirm = null }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

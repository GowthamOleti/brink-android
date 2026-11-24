package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BrinkOpenSourceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = LocalBrinkFeedback.current
    var sources by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val files = remember(sources) { listOf(
        "Notices" to "licenses/pocketcasts/NOTICES.txt", "MPL 2.0" to "licenses/pocketcasts/MPL-2.0.txt",
        "Google Sans Flex" to "licenses/google-sans/OFL.txt",
        "Haze (Apache 2.0)" to "licenses/haze/LICENSE.txt",
        "Haze notices" to "licenses/haze/NOTICE.txt",
        "ZXing (Apache 2.0)" to "licenses/zxing/LICENSE.txt", "ZXing notices" to "licenses/zxing/NOTICE.txt") + sources }
    LaunchedEffect(Unit) {
        sources = withContext(Dispatchers.IO) {
            context.assets.list("licenses/pocketcasts/sources").orEmpty().filter { it.endsWith(".kt.txt") || it.endsWith(".xml.txt") }.sorted().map {
                it.removeSuffix(".txt").removeSuffix(".kt") to "licenses/pocketcasts/sources/$it"
            }
        }
    }
    var selected by remember { mutableIntStateOf(0) }
    var document by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = document
        if (uri != null && text != null) scope.launch {
            try {
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(text) }
                    ?: error("The file could not be opened") }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "The document could not be exported. Please try again." }
        }
    }
    LaunchedEffect(selected, files) {
        document = null; error = null
        try { document = withContext(Dispatchers.IO) { context.assets.open(files[selected].second).bufferedReader().use { it.readText() } } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "This license document could not be loaded." }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = LocalBrinkPageTopInset.current + 16.dp, bottom = LocalBrinkPageBottomInset.current + 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { TextButton(onClick = { feedback(BrinkHaptic.Press); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null); Text(stringResource(R.string.brink_ui_back_to_settings_ea37ec)) } }
        item { Text(stringResource(R.string.brink_ui_open_source_licenses_1a1b83), style = MaterialTheme.typography.headlineSmall) }
        item { Text(stringResource(R.string.brink_ui_licences_and_notices_for_open_source_software_incl_88d6da)) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                files.forEachIndexed { index, file -> BrinkSelectionChip(selected = selected == index, onClick = { selected = index }, label = { Text(file.first) }) }
            }
        }
        item { OutlinedButton(onClick = { feedback(BrinkHaptic.Press); export.launch(files[selected].second.substringAfterLast('/')) }, enabled = document != null) { Text(stringResource(R.string.brink_ui_save_a_copy_2c2a76)) } }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        item {
            if (document == null && error == null) CircularProgressIndicator()
            document?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall,
                fontFamily = if (files[selected].second.endsWith(".kt.txt")) FontFamily.Monospace else BrinkGoogleSans) } }
        }
    }
}

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.material3.ButtonDefaults

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

private data class BrinkLanguageOption(
    val tag: String,
    val native: String,
    val localized: String,
) {
    val searchable = languageSearchKey("$native $localized ${BrinkAppLanguages.label(tag, Locale.ENGLISH)} $tag")
}

private val languageSearchMarks = Regex("\\p{M}")

private fun languageSearchKey(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFD).replace(languageSearchMarks, "").lowercase(Locale.ROOT)

@Composable
internal fun BrinkLanguageSettings(enabled: Boolean) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val selected = BrinkAppLanguages.current(context)
    val title = stringResource(R.string.brink_ui_app_language_b8352b)
    val deviceLabel = stringResource(R.string.brink_ui_device_language_1dd661)
    val feedback = LocalBrinkFeedback.current
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) open = false }
    ListItem(
        content = { Text(title, style = MaterialTheme.typography.titleMedium) },
        supportingContent = { BrinkSettingsTag(if (selected.isEmpty()) deviceLabel else BrinkAppLanguages.nativeLabel(selected), enabled) },
        trailingContent = { Icon(BrinkSymbols.ArrowDropDown, null) },
        enabled = enabled,
        modifier = Modifier.heightIn(min = 72.dp).brinkSettingsTarget(title),
        onClick = { feedback(BrinkHaptic.Press); open = true },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
    if (open && enabled) {
        val languages = remember(context, locale) {
            val collator = Collator.getInstance(locale)
            BrinkAppLanguages.tags(context).map { tag ->
                BrinkLanguageOption(tag, BrinkAppLanguages.nativeLabel(tag), BrinkAppLanguages.label(tag, locale))
            }.sortedWith(compareBy(collator) { it.localized })
        }
        BrinkLanguagePicker(title, deviceLabel, languages, selected, onDismiss = { open = false }) { tag ->
            open = false
            if (tag != selected) {
                feedback(BrinkHaptic.Selection)
                BrinkAppLanguages.apply(context, tag)
            }
        }
    }
}

@Composable
private fun BrinkLanguagePicker(
    title: String,
    deviceLabel: String,
    languages: List<BrinkLanguageOption>,
    selected: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val filter = languageSearchKey(query.trim())
    val showDevice = filter.isEmpty() || languageSearchKey(deviceLabel).contains(filter)
    val matches = remember(languages, filter) {
        if (filter.isEmpty()) languages else languages.filter { it.searchable.contains(filter) }
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (languages.indexOfFirst { it.tag == selected } + 1).coerceAtLeast(0),
    )
    BrinkDialog(onDismiss) {
        Surface(
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
        ) {
            Column(Modifier.heightIn(max = 560.dp).padding(BrinkSpacing.space250), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                val searchLabel = stringResource(R.string.brink_search_languages)
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        listState.requestScrollToItem(0)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(searchLabel) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), shape = brinkInputShape(),
                )
                LazyColumn(Modifier.weight(1f).selectableGroup(), state = listState) {
                    if (showDevice) item {
                        BrinkLanguageRow(deviceLabel, null, selected.isEmpty()) { onSelect("") }
                    }
                    items(matches, key = { it.tag }) { option ->
                        BrinkLanguageRow(option.native, option.localized.takeIf { it != option.native },
                            selected == option.tag) { onSelect(option.tag) }
                    }
                    if (matches.isEmpty() && !showDevice) item {
                        Text(stringResource(R.string.brink_ui_no_results_a43619), Modifier.padding(vertical = BrinkSpacing.space150))
                    }
                }
                TextButton(shapes = ButtonDefaults.shapes(), onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.brink_ui_cancel_19766e))
                }
            }
        }
    }
}

@Composable
private fun BrinkLanguageRow(label: String, subtitle: String?, selected: Boolean, onSelect: () -> Unit) {
    ListItem(
        content = { Text(label) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { RadioButton(selected = selected, onClick = null) },
        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        colors = ListItemDefaults.colors(containerColor = AlertDialogDefaults.containerColor),
    )
}

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink.automotive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import club.cred.brink.BrinkSpacing
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.annotation.StringRes
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import club.cred.brink.BrinkGoogleAuthorizationHost
import club.cred.brink.BrinkGoogleSync
import club.cred.brink.BrinkRestoreConfirmation
import club.cred.brink.BrinkSegmentedColumn
import club.cred.brink.BrinkState
import club.cred.brink.BrinkTheme
import club.cred.brink.BrinkTrimMode
import club.cred.brink.BrinkViewModel
import club.cred.brink.R
import club.cred.brink.Show
import club.cred.brink.brinkPastelPair
import club.cred.brink.rememberBrinkLocalNetworkAccess
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/**
 * Parked-only settings for the Automotive OS build, opened from the media center's settings
 * button. The shared MediaLibraryService handles browsing and playback. While parked, the
 * listener can set up their library, connect Google sync and adjust playback preferences.
 *
 * It reuses the phone's BrinkViewModel so follow, search, refresh and settings writes go
 * through the same ordered persistence and backup-validated stores as the phone app.
 */
class BrinkCarSettingsActivity : ComponentActivity() {
    private val model: BrinkViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.observeVisible() } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) {
            club.cred.brink.BrinkGoogleSyncRenewal.renewIfDue(this@BrinkCarSettingsActivity)
        } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { BrinkGoogleSync.observe(application, model) } }
        setContent {
            BrinkGoogleAuthorizationHost()
            BrinkCarDriveAuthorizationHost()
            val state by model.state.collectAsStateWithLifecycle()
            val playbackPosition = model.playbackPosition.collectAsStateWithLifecycle()
            BrinkTheme(state, playbackPosition) {
                BrinkRestoreConfirmation(state, model, minActionHeight = 76.dp)
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { CarSettings(model, state) }
            }
        }
    }
}

internal enum class CarSection(@StringRes val label: Int) {
    Add(R.string.brink_ui2_car_add_podcasts), Library(R.string.brink_library_your_podcasts), Sync(R.string.brink_car_section_sync),
    Playback(R.string.brink_ui_playback_2db1db), Downloads(R.string.brink_ui_downloads_d5fdc1), About(R.string.brink_ui_about_4efca0)
}

/** Car touch targets: Automotive design guidance asks for at least 76dp. */
internal val CarRow = 88.dp

@Composable
internal fun CarSettings(model: BrinkViewModel, state: BrinkState) {
    var section by rememberSaveable { mutableStateOf(CarSection.Add) }
    var showMenu by rememberSaveable { mutableStateOf(true) }
    val (accent, onAccent) = brinkPastelPair(0)
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth >= 840.dp
        BackHandler(enabled = !wide && !showMenu) { showMenu = true }
        Row(Modifier.fillMaxSize()) {
            if (wide || showMenu) {
                val navigation = if (wide) Modifier.width(292.dp) else Modifier.fillMaxWidth()
                LazyColumn(navigation.fillMaxHeight().selectableGroup(), contentPadding = PaddingValues(BrinkSpacing.space250),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                    item { Text(stringResource(R.string.brink_car_settings_label), style = MaterialTheme.typography.headlineLargeEmphasized) }
                    item {
                        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                            CarSection.entries.forEach { entry ->
                                val selected = wide && entry == section
                                Box(Modifier.fillMaxWidth().heightIn(min = CarRow)
                                    .background(if (selected) accent else MaterialTheme.colorScheme.surfaceContainer)
                                    .selectable(selected, role = Role.Tab) { section = entry; showMenu = false }
                                    .padding(horizontal = BrinkSpacing.space300), contentAlignment = Alignment.CenterStart) {
                                    Text(stringResource(entry.label), style = MaterialTheme.typography.titleLargeEmphasized,
                                        color = if (selected) onAccent else MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    }
                }
            }
            if (wide || !showMenu) Column(Modifier.weight(1f).fillMaxHeight().padding(BrinkSpacing.space250), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                if (!wide) TextButton(onClick = { showMenu = true }, modifier = Modifier.heightIn(min = 76.dp)) {
                    Text(stringResource(R.string.brink_car_settings_label), style = MaterialTheme.typography.titleMedium)
                }
                Text(stringResource(section.label), style = MaterialTheme.typography.headlineMediumEmphasized)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (!state.loaded && !state.loadFailed) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    else if (state.restoring) CarMessage(stringResource(R.string.brink_ui_restoring_your_library_3400af))
                    else if (state.loadFailed) CarMessage(stringResource(R.string.brink_car_library_load_failed))
                    else when (section) {
                        CarSection.Add -> AddPodcasts(model, state)
                        CarSection.Library -> YourPodcasts(model, state)
                        CarSection.Sync -> BrinkCarSync(model)
                        CarSection.Playback -> PlaybackOptions(model, state)
                        CarSection.Downloads -> DownloadOptions(model, state)
                        CarSection.About -> CarAbout()
                    }
                }
            }
        }
    }
}

@Composable
internal fun CarMessage(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Follow saves the show in the shared catalogue and refreshes its feed so the car's browse tree fills in. */
private fun followFromDirectory(model: BrinkViewModel, state: BrinkState, show: Show) {
    val id = model.openShow(show.id) ?: return
    // openShow's own refresh is tied to a visible phone page; run an independent refresh instead.
    model.closeShowExcept()
    if (id !in state.followed) model.follow(id)
    model.refreshShow(id)
}

@Composable
private fun AddPodcasts(model: BrinkViewModel, state: BrinkState) {
    var query by rememberSaveable { mutableStateOf("") }
    var importOpen by rememberSaveable { mutableStateOf(false) }
    var importLink by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) {
        if (query.trim().length < 2) model.loadDiscover() else model.searchRemote(query, immediate = true)
    }
    DisposableEffect(Unit) { onDispose { model.stopSearch() } }
    val showingSearch = query.trim().length >= 2
    val rows = if (showingSearch) state.searchShows else state.discoveryShows
    if (importOpen) {
        BackHandler { importOpen = false }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            item {
                OutlinedTextField(importLink, { importLink = it.take(2048) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.brink_car_opml_link)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri))
            }
            item {
                val cancel = { importOpen = false }
                val startImport = { model.importOpmlUrl(importLink.trim()); Unit }
                val canImport = importLink.trim().startsWith("https://", ignoreCase = true) && !state.subscriptionImport.running
                ButtonGroup(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
                    customItem(buttonGroupContent = {
                        FilledTonalButton(onClick = cancel, modifier = Modifier.heightIn(min = 76.dp),
                            shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape, ButtonGroupDefaults.connectedLeadingButtonPressShape)) {
                            Text(stringResource(R.string.brink_ui_cancel_19766e))
                        }
                    }, menuContent = { menu ->
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_cancel_19766e)) }, onClick = { menu.dismiss(); cancel() })
                    })
                    customItem(buttonGroupContent = {
                        Button(onClick = startImport, modifier = Modifier.heightIn(min = 76.dp), enabled = canImport,
                            shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedTrailingButtonShape, ButtonGroupDefaults.connectedTrailingButtonPressShape)) {
                            Text(stringResource(R.string.brink_car_import_podcasts))
                        }
                    }, menuContent = { menu ->
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_car_import_podcasts)) }, enabled = canImport,
                            onClick = { menu.dismiss(); startImport() })
                    })
                }
            }
            if (state.subscriptionImport.running) item { CircularProgressIndicator() }
            state.error?.let { item { CarMessage(it) } }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        OutlinedTextField(query, { query = it; model.searchRemote(it); if (it.trim().length < 2) model.loadDiscover() }, Modifier.fillMaxWidth(),
            trailingIcon = if (query.isEmpty()) null else ({
                TextButton(onClick = { query = ""; model.searchRemote(""); model.loadDiscover() }) {
                    Text(stringResource(R.string.brink_ui_clear_83b12c))
                }
            }),
            label = { Text(stringResource(R.string.brink_onboarding_search)) }, singleLine = true, textStyle = MaterialTheme.typography.titleLarge,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { model.searchRemote(query, immediate = true) }))
        val error = if (showingSearch) state.searchError else state.discoveryError
        val busy = if (showingSearch) state.searching else state.discovering
        when {
            busy && rows.isEmpty() -> CircularProgressIndicator()
            error != null && rows.isEmpty() -> CarMessage(stringResource(error))
            rows.isEmpty() -> CarMessage(if (showingSearch) stringResource(R.string.brink_car_search_no_results, query.trim())
                else stringResource(R.string.brink_car_search_prompt))
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            if (!showingSearch) item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    items(listOf(R.string.brink_ui_news_34c808, R.string.brink_ui_comedy_11381a,
                        R.string.brink_ui_science_d2d066, R.string.brink_ui2_topic_sports, R.string.brink_ui_business_d6663d,
                        R.string.brink_ui_technology_d018b0, R.string.brink_ui_true_crime_7a3f06)) { res ->
                        val topic = stringResource(res)
                        SuggestionChip(onClick = { query = topic; model.searchRemote(topic, immediate = true) },
                            label = { Text(topic, style = MaterialTheme.typography.titleMedium) },
                            modifier = Modifier.heightIn(min = CarRow))
                    }
                }
            }
            if (!showingSearch) item {
                FilledTonalButton(onClick = { importOpen = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp)) {
                    Text(stringResource(R.string.brink_car_import_podcasts), style = MaterialTheme.typography.titleMedium)
                }
            }
            items(rows.take(50), key = { it.id }) { show ->
                ShowRow(show, followed = show.id in state.followed,
                    onToggle = { if (show.id in state.followed) model.follow(show.id) else followFromDirectory(model, state, show) })
            }
        }
    }
}

@Composable
private fun YourPodcasts(model: BrinkViewModel, state: BrinkState) {
    val followed = remember(state.shows, state.followed) { state.shows.filter { it.id in state.followed }.sortedBy { it.title.lowercase() } }
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            Text(pluralStringResource(R.plurals.brink_msg_followed_podcasts_f6c5a5, followed.size, followed.size), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = { model.refreshLibrary() }, enabled = !state.refreshing, modifier = Modifier.heightIn(min = CarRow)) {
                Text(stringResource(if (state.refreshing) R.string.brink_ui_refreshing_961411 else R.string.brink_car_refresh_episodes), style = MaterialTheme.typography.titleMedium)
            }
        }
        if (followed.isEmpty()) CarMessage(stringResource(R.string.brink_car_library_empty))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            items(followed, key = { it.id }) { show -> ShowRow(show, followed = true, onToggle = { model.follow(show.id) }) }
        }
    }
}

@Composable
private fun ShowRow(show: Show, followed: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = CarRow).clip(RoundedCornerShape(20.dp))
        .background(MaterialTheme.colorScheme.surfaceContainer).padding(BrinkSpacing.space150),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        AsyncImage(model = show.artworkUrl.ifBlank { null } ?: show.artwork, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh))
        Column(Modifier.weight(1f)) {
            Text(show.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (followed) OutlinedButton(onClick = onToggle, modifier = Modifier.heightIn(min = 76.dp)) { Text(stringResource(R.string.brink_ui_unfollow_e3a6fe), style = MaterialTheme.typography.titleMedium) }
        else Button(onClick = onToggle, modifier = Modifier.heightIn(min = 76.dp)) { Text(stringResource(R.string.brink_ui_follow_641d1e), style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun <T> ChoiceRow(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            options.forEach { option ->
                val active = option == selected
                Box(Modifier.heightIn(min = 76.dp).widthIn(min = 96.dp).clip(RoundedCornerShape(38.dp))
                    .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .selectable(active, role = Role.RadioButton) { onSelect(option) }.padding(horizontal = BrinkSpacing.space250), contentAlignment = Alignment.Center) {
                    Text(label(option), style = MaterialTheme.typography.titleMedium,
                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = CarRow).clip(RoundedCornerShape(20.dp))
        .background(MaterialTheme.colorScheme.surfaceContainer).toggleable(checked, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(detail, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun PlaybackOptions(model: BrinkViewModel, state: BrinkState) {
    val settings = state.playbackSettings
    val skips = listOf(10, 15, 30, 45, 60)
    val (networkAllowed, requestNetwork) = rememberBrinkLocalNetworkAccess()
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    val speedFormat = remember(locale) { NumberFormat.getNumberInstance(locale).apply { minimumFractionDigits = 0; maximumFractionDigits = 1 } }
    val secondsLabel: (Int) -> String = { resources.getString(R.string.brink_playback_seconds, it) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space300)) {
        item { ChoiceRow(stringResource(R.string.brink_ui_skip_back_2876c1), skips, settings.skipBackSeconds, secondsLabel) { value -> model.updatePlaybackSettings { it.copy(skipBackSeconds = value) } } }
        item { ChoiceRow(stringResource(R.string.brink_ui_skip_forward_328404), skips, settings.skipForwardSeconds, secondsLabel) { value -> model.updatePlaybackSettings { it.copy(skipForwardSeconds = value) } } }
        item { ChoiceRow(stringResource(R.string.brink_car_speed), listOf(.8f, 1f, 1.2f, 1.5f, 2f), settings.speed,
            { resources.getString(R.string.brink_car_speed_value, speedFormat.format(it)) }) { value -> model.updatePlaybackSettings { it.copy(speed = value) } } }
        item { SwitchRow(stringResource(R.string.brink_ui_trim_silence_f521df), stringResource(R.string.brink_car_trim_silence_detail), settings.trimMode != BrinkTrimMode.Off) { model.skipSilence(it) } }
        item { SwitchRow(stringResource(R.string.brink_car_volume_boost), stringResource(R.string.brink_car_volume_boost_detail), settings.volumeBoost) { model.volumeBoost(it) } }
        item { SwitchRow(stringResource(R.string.brink_car_show_played), stringResource(R.string.brink_car_show_played_detail), state.librarySettings.carShowPlayed) { shown ->
            model.updateLibrarySettings { it.copy(carShowPlayed = shown) }
        } }
        if (!networkAllowed) item {
            FilledTonalButton(onClick = requestNetwork, modifier = Modifier.heightIn(min = CarRow)) {
                Text(stringResource(R.string.brink_local_network_allow), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun DownloadOptions(model: BrinkViewModel, state: BrinkState) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        item { SwitchRow(stringResource(R.string.brink_car_metered_downloads), stringResource(R.string.brink_car_metered_downloads_detail), state.meteredDownloads) { model.meteredDownloads(it) } }
        item { CarMessage(stringResource(R.string.brink_car_downloads_note)) }
    }
}

/** License titles; the library and font names are proper nouns and stay as written. */
@Composable
private fun carLicenses(): List<Pair<String, String>> = listOf(
    stringResource(R.string.brink_car_notices) to "licenses/pocketcasts/NOTICES.txt", "MPL 2.0" to "licenses/pocketcasts/MPL-2.0.txt",
    "Google Sans Flex" to "licenses/google-sans/OFL.txt", "Haze" to "licenses/haze/LICENSE.txt",
    stringResource(R.string.brink_car_library_notices, "Haze") to "licenses/haze/NOTICE.txt",
    "ZXing" to "licenses/zxing/LICENSE.txt", stringResource(R.string.brink_car_library_notices, "ZXing") to "licenses/zxing/NOTICE.txt")

/** Read-only notices. Unlike the phone screen there is no "Save a copy": cars have no document picker. */
@Composable
private fun CarAbout() {
    val context = LocalContext.current
    var open by remember { mutableStateOf<Pair<String, String>?>(null) }
    var sources by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    LaunchedEffect(Unit) {
        sources = withContext(Dispatchers.IO) {
            context.assets.list("licenses/pocketcasts/sources").orEmpty().filter { it.endsWith(".kt.txt") }.sorted()
                .map { it.removeSuffix(".kt.txt") to "licenses/pocketcasts/sources/$it" }
        }
    }
    val document = open
    if (document != null) {
        BackHandler { open = null }
        var text by remember(document) { mutableStateOf<String?>(null) }
        val loadFailed = stringResource(R.string.brink_car_document_load_failed)
        LaunchedEffect(document) {
            text = try { withContext(Dispatchers.IO) { context.assets.open(document.second).bufferedReader().use { it.readText() } } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { loadFailed }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            item { OutlinedButton(onClick = { open = null }, modifier = Modifier.heightIn(min = 76.dp)) { Text(stringResource(R.string.brink_ui_back_76900f), style = MaterialTheme.typography.titleMedium) } }
            item { Text(document.first, style = MaterialTheme.typography.headlineSmall) }
            item { text?.let { Text(it, style = MaterialTheme.typography.bodyLarge, fontFamily = if (document.second.endsWith(".kt.txt")) FontFamily.Monospace else null) } ?: CircularProgressIndicator() }
        }
        return
    }
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    val licenses = carLicenses()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        item { Text(stringResource(R.string.brink_car_about_version, version), style = MaterialTheme.typography.titleLarge) }
        item { CarMessage(stringResource(R.string.brink_car_about_guest)) }
        item { Text(stringResource(R.string.brink_car_open_source_licences), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = BrinkSpacing.space200)) }
        items(licenses + sources, key = { it.second }) { entry ->
            Box(Modifier.fillMaxWidth().heightIn(min = CarRow).clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer).clickable(role = Role.Button) { open = entry }
                .padding(horizontal = BrinkSpacing.space300), contentAlignment = Alignment.CenterStart) {
                Text(entry.first, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

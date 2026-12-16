@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** The show page's season chip: "All seasons" or the chosen season, opening a picker with each season's count. */
@Composable
internal fun BrinkShowSeasonPill(seasons: List<BrinkShowSeason>, selected: Int?, select: (Int?) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    var open by remember { mutableStateOf(false) }
    Box {
        BrinkFilterPill(selected = selected != null, onClick = { feedback(BrinkHaptic.Press); open = true },
            label = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Text(if (selected == null) stringResource(R.string.brink_p15_seasons_all)
                        else stringResource(R.string.brink_p15_season_number, selected))
                    Icon(BrinkSymbols.ExpandMore, null, Modifier.size(18.dp))
                }
            }, artwork = true)
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.brink_p15_seasons_all)) },
                trailingIcon = if (selected == null) ({ Icon(BrinkSymbols.Check, null) }) else null,
                onClick = { open = false; if (selected != null) { feedback(BrinkHaptic.Selection); select(null) } })
            seasons.forEach { season ->
                DropdownMenuItem(text = { BrinkTwoLineMenuText(stringResource(R.string.brink_p15_season_number, season.number),
                    pluralStringResource(R.plurals.brink_p15_season_episodes, season.count, season.count)) },
                    trailingIcon = if (selected == season.number) ({ Icon(BrinkSymbols.Check, null) }) else null,
                    onClick = { open = false; if (selected != season.number) { feedback(BrinkHaptic.Selection); select(season.number) } })
            }
        }
    }
}

@Composable
internal fun brinkPersonRole(role: String): String = when (role) {
    "", "host" -> stringResource(R.string.brink_p15_role_host)
    "co-host", "cohost" -> stringResource(R.string.brink_p15_role_cohost)
    "guest" -> stringResource(R.string.brink_p15_role_guest)
    else -> role.replaceFirstChar { if (it.isLowerCase()) it.titlecase(LocalConfiguration.current.locales[0]) else it.toString() }
}

/** "A", "A and B", "A and 3 others". */
@Composable
internal fun brinkPeopleNames(persons: List<BrinkPerson>): String = when (persons.size) {
    0 -> ""
    1 -> persons[0].name
    2 -> stringResource(R.string.brink_p15_people_two, persons[0].name, persons[1].name)
    else -> pluralStringResource(R.plurals.brink_p15_people_more, persons.size - 1, persons[0].name, persons.size - 1)
}

@Composable
private fun BrinkPersonAvatar(person: BrinkPerson, size: androidx.compose.ui.unit.Dp) {
    if (person.image.isNotBlank()) {
        Cover(R.drawable.brink_podcast_placeholder, Modifier.clearAndSetSemantics {}, size = size, artworkUrl = person.image,
            cornerRadius = size / 2, decodeSizePx = 96)
    } else {
        Surface(Modifier.size(size), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
            Box(contentAlignment = Alignment.Center) {
                Text(person.name.take(1).uppercase(LocalConfiguration.current.locales[0]), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/**
 * iPhone's host stack: overlapping avatars and "Hosted by …". Tapping lists everyone with their role; a person
 * with a link opens it. [hostsOnly] keeps the show page to hosts, as iPhone does; the episode page lists everyone.
 */
@Composable
internal fun BrinkPersonStack(persons: List<BrinkPerson>, modifier: Modifier = Modifier, hostsOnly: Boolean = true,
    textAlign: TextAlign = TextAlign.Start) {
    val shown = remember(persons, hostsOnly) {
        if (!hostsOnly) persons else persons.filter { it.role == "" || it.role == "host" || it.role == "co-host" }.ifEmpty { persons }
    }
    if (shown.isEmpty()) return
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    var open by remember { mutableStateOf(false) }
    val names = brinkPeopleNames(shown)
    val label = if (hostsOnly) stringResource(R.string.brink_p15_hosted_by, names) else names
    Box(modifier) {
        Row(Modifier.clickable(role = Role.Button) { feedback(BrinkHaptic.Press); open = true }
            .heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = label },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Box(Modifier.width((24 + 16 * (minOf(shown.size, 3) - 1)).dp)) {
                shown.take(3).forEachIndexed { index, person ->
                    Box(Modifier.padding(start = (16 * index).dp)) { BrinkPersonAvatar(person, 24.dp) }
                }
            }
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = textAlign)
        }
        DropdownMenu(open, { open = false }) {
            persons.forEach { person ->
                DropdownMenuItem(text = { BrinkTwoLineMenuText(person.name, brinkPersonRole(person.role)) },
                    leadingIcon = { BrinkPersonAvatar(person, 32.dp) },
                    trailingIcon = if (person.href.isNotBlank()) ({ Icon(BrinkSymbols.OpenInNew, null) }) else null,
                    enabled = person.href.isNotBlank(),
                    onClick = { open = false; feedback(BrinkHaptic.Press); openBrinkLink(context, person.href) })
            }
        }
    }
}

/** "Support this show": one link opens at once; several open a menu. Only for followed shows, as on iPhone. */
@Composable
internal fun BrinkSupportShowButton(funding: List<BrinkFunding>, modifier: Modifier = Modifier) {
    if (funding.isEmpty()) return
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        FilledTonalButton(onClick = {
            feedback(BrinkHaptic.Press)
            if (funding.size == 1) openBrinkLink(context, funding[0].url) else open = true
        }, shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Outlined.VolunteerActivism, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.brink_p15_support_show))
        }
        DropdownMenu(open, { open = false }) {
            Text(stringResource(R.string.brink_p15_support_choose), Modifier.padding(horizontal = BrinkSpacing.space200,
                vertical = BrinkSpacing.space100), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            funding.forEach { link ->
                DropdownMenuItem(text = { Text(link.label.ifBlank { brinkLinkHost(link.url) }, maxLines = 2) },
                    trailingIcon = { Icon(BrinkSymbols.OpenInNew, null) },
                    onClick = { open = false; feedback(BrinkHaptic.Press); openBrinkLink(context, link.url) })
            }
        }
    }
}

@Composable
private fun BrinkTwoLineMenuText(title: String, detail: String) {
    Column {
        Text(title)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun brinkLinkHost(url: String): String =
    runCatching { java.net.URI(url).host }.getOrNull().orEmpty().removePrefix("www.").ifBlank { url }

/** The show details sheet's facts: hosts, language, category, rating and creator support. */
@Composable
internal fun BrinkShowDetailFacts(show: Show) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    val facts = buildList {
        if (show.persons.isNotEmpty()) add(stringResource(R.string.brink_p15_details_hosts) to show.persons.joinToString(", ") { it.name })
        show.language.takeIf { it.isNotBlank() }?.let { tag ->
            val name = Locale.forLanguageTag(tag.replace('_', '-')).getDisplayName(LocalConfiguration.current.locales[0]).ifBlank { tag }
            add(stringResource(R.string.brink_p15_details_language) to name)
        }
        val category = show.genres.firstOrNull() ?: BrinkShowGenres.label(show.category)
        if (category != null) add(stringResource(R.string.brink_p15_details_category) to show.genres.ifEmpty { listOf(category) }.joinToString(", "))
        show.explicit?.let { add(stringResource(R.string.brink_p15_details_rating) to
            stringResource(if (it) R.string.brink_p15_rating_explicit else R.string.brink_p15_rating_clean)) }
    }
    if (facts.isEmpty() && show.funding.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
        facts.forEach { (title, value) ->
            ListItem(content = { Text(value) }, overlineContent = { Text(title) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
        if (show.funding.isNotEmpty()) {
            Text(stringResource(R.string.brink_p15_details_support), Modifier.padding(top = BrinkSpacing.space200, bottom = BrinkSpacing.space50)
                .semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            show.funding.forEach { link ->
                ListItem(content = { Text(link.label.ifBlank { brinkLinkHost(link.url) }) },
                    supportingContent = { Text(brinkLinkHost(link.url)) },
                    leadingContent = { Icon(Icons.Outlined.VolunteerActivism, null) },
                    trailingContent = { Icon(BrinkSymbols.OpenInNew, null) },
                    onClick = { feedback(BrinkHaptic.Press); openBrinkLink(context, link.url) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            }
        }
    }
}

/** Episode credits from the full record, read on demand and holding only the people and the place. */
internal data class BrinkEpisodeCredits(val persons: List<BrinkPerson>, val location: String)

@Composable
internal fun rememberBrinkEpisodeCredits(episode: Episode): BrinkEpisodeCredits? {
    val context = LocalContext.current.applicationContext
    val credits by produceState<BrinkEpisodeCredits?>(
        if (episode.detailsLoaded) BrinkEpisodeCredits(episode.persons, episode.location) else null, episode.id, episode.detailsLoaded) {
        if (episode.detailsLoaded) return@produceState
        value = try {
            withContext(Dispatchers.IO) { BrinkRepository(context).episodeDetails(episode.id) }
                ?.let { BrinkEpisodeCredits(it.persons, it.location) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    return credits?.takeIf { it.persons.isNotEmpty() || it.location.isNotBlank() }
}

/** iPhone EpisodePageCredits: everyone on the episode with their role, and where it was recorded. */
@Composable
internal fun BrinkEpisodeCreditsSection(credits: BrinkEpisodeCredits, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
        Text(stringResource(R.string.brink_p15_credits), Modifier.semantics { heading() }.padding(bottom = BrinkSpacing.space50),
            style = MaterialTheme.typography.titleMediumEmphasized)
        credits.persons.forEach { person ->
            val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
            if (person.href.isNotBlank()) ListItem(content = { Text(person.name) }, supportingContent = { Text(brinkPersonRole(person.role)) },
                leadingContent = { BrinkPersonAvatar(person, 40.dp) }, trailingContent = { Icon(BrinkSymbols.OpenInNew, null) },
                onClick = { feedback(BrinkHaptic.Press); openBrinkLink(context, person.href) }, colors = colors)
            else ListItem(content = { Text(person.name) }, supportingContent = { Text(brinkPersonRole(person.role)) },
                leadingContent = { BrinkPersonAvatar(person, 40.dp) }, colors = colors)
        }
        if (credits.location.isNotBlank()) ListItem(content = { Text(stringResource(R.string.brink_p15_recorded_at, credits.location)) },
            leadingContent = { Icon(Icons.Outlined.Place, null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
    }
}

private sealed interface TranscriptExcerptState {
    data object Idle : TranscriptExcerptState
    data object Loading : TranscriptExcerptState
    data object Failed : TranscriptExcerptState
    data class Ready(val cues: List<TranscriptCue>) : TranscriptExcerptState
}

/**
 * iPhone's transcript excerpt on the episode page. A transcript already saved on the phone shows at once; otherwise
 * nothing is fetched until "Show transcript" is tapped. The cues live only while this page is open.
 */
@Composable
internal fun BrinkEpisodeTranscriptExcerpt(episode: Episode, connected: Boolean, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    if (episode.transcriptUrls.none { it.isNotBlank() }) return
    val context = LocalContext.current.applicationContext
    val feedback = LocalBrinkFeedback.current
    var request by remember(episode.id) { mutableIntStateOf(0) }
    var full by remember(episode.id) { mutableStateOf(false) }
    val transcript by produceState<TranscriptExcerptState>(TranscriptExcerptState.Idle, episode.id, request) {
        val repository = BrinkRepository(context)
        val cached = withContext(Dispatchers.IO) {
            runCatching { brinkCachedTranscript(context, episode.id) }.getOrNull().orEmpty()
        }
        if (cached.isNotEmpty()) { value = TranscriptExcerptState.Ready(cached); return@produceState }
        if (request == 0) { value = TranscriptExcerptState.Idle; return@produceState }
        value = TranscriptExcerptState.Loading
        value = try { TranscriptExcerptState.Ready(repository.transcript(episode)) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { TranscriptExcerptState.Failed }
    }
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Icon(BrinkSymbols.Subtitles, null)
                Text(stringResource(R.string.brink_p15_transcript), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized)
            }
            when (val ready = transcript) {
                TranscriptExcerptState.Idle -> FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); request++ },
                    enabled = connected, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_show_transcript)) }
                TranscriptExcerptState.Loading -> BrinkTextSkeleton(paragraphs = 1)
                TranscriptExcerptState.Failed -> {
                    Text(stringResource(R.string.brink_p15_transcript_failed), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { request++ }, enabled = connected, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                }
                is TranscriptExcerptState.Ready -> {
                    val excerpt = remember(ready.cues) { brinkTranscriptExcerpt(ready.cues) }
                    Text(excerpt.ifBlank { stringResource(R.string.brink_p15_transcript_empty) }, style = MaterialTheme.typography.bodyLarge,
                        maxLines = 5, overflow = TextOverflow.Ellipsis)
                    if (ready.cues.isNotEmpty()) FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); full = true },
                        shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_read_full_transcript)) }
                    if (full) BrinkTranscriptReader(episode.title, ready.cues, onSeek = { position -> full = false; onSeek(position) }) { full = false }
                }
            }
        }
    }
}

/** The transcript the player already saved for [episodeId], without touching the network. */
private fun brinkCachedTranscript(context: android.content.Context, episodeId: String): List<TranscriptCue> {
    val file = java.io.File(context.cacheDir, "transcript-v2-${BrinkFeedParser.stableId(episodeId)}.json")
    return if (!file.exists()) emptyList() else BrinkRepository.parseTranscript(BrinkTranscriptCache.read(file))
}

/** The first few lines, about 320 characters, joined as prose. */
internal fun brinkTranscriptExcerpt(cues: List<TranscriptCue>): String {
    val text = StringBuilder()
    for (cue in cues) {
        val line = cue.text.trim()
        if (line.isEmpty()) continue
        if (text.isNotEmpty()) text.append(' ')
        text.append(line)
        if (text.length >= 320) break
    }
    return text.toString().take(400)
}

@Composable
private fun BrinkTranscriptReader(title: String, cues: List<TranscriptCue>, onSeek: (Long) -> Unit, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val timed = remember(cues) { !BrinkTranscriptSources.untimed(cues) }
    BrinkSheet(onDismiss) { close ->
        BrinkSheetHeader(stringResource(R.string.brink_p15_transcript), close, headerIcon = BrinkSymbols.Subtitles, subtitle = title)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = BrinkSpacing.space300, end = BrinkSpacing.space300,
            bottom = BrinkSpacing.space400), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            itemsIndexed(cues, key = { index, _ -> index }) { _, cue ->
                Row(Modifier.fillMaxWidth().then(if (timed) Modifier.clickable(role = Role.Button) {
                    feedback(BrinkHaptic.Press); onSeek(cue.startMs)
                } else Modifier), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    if (timed) Text(BrinkShareLinks.clock(cue.startMs), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(56.dp))
                    Text(cue.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

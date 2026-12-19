@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
        BrinkMoreMenu(open, { open = false }) {
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_seasons_all)) },
                trailingIcon = if (selected == null) ({ Icon(BrinkSymbols.Check, null) }) else null,
                onClick = { open = false; if (selected != null) { feedback(BrinkHaptic.Selection); select(null) } })
            seasons.forEach { season ->
                BrinkMoreItem(text = { BrinkTwoLineMenuText(stringResource(R.string.brink_p15_season_number, season.number),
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
                    Box(Modifier.padding(start = BrinkSpacing.space200 * index)) { BrinkPersonAvatar(person, 24.dp) }
                }
            }
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = textAlign)
        }
        BrinkMoreMenu(open, { open = false }) {
            persons.forEach { person ->
                BrinkMoreItem(text = { BrinkTwoLineMenuText(person.name, brinkPersonRole(person.role)) },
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
        BrinkMoreMenu(open, { open = false }) {
            Text(stringResource(R.string.brink_p15_support_choose), Modifier.padding(horizontal = BrinkSpacing.space200,
                vertical = BrinkSpacing.space100), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            funding.forEach { link ->
                BrinkMoreItem(text = { Text(link.label.ifBlank { brinkLinkHost(link.url) }, maxLines = 2) },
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

@Composable
internal fun BrinkEpisodeCreditsSection(credits: BrinkEpisodeCredits, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    val colors = ListItemDefaults.colors(containerColor = container)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Text(stringResource(R.string.brink_p15_credits), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLargeEmphasized)
        BrinkSegmentedColumn(containerColor = container, gap = BrinkSpacing.space25) {
            credits.persons.forEach { person ->
                val name: @Composable () -> Unit = { Text(person.name, style = MaterialTheme.typography.titleMediumEmphasized) }
                val role: @Composable () -> Unit = { Text(brinkPersonRole(person.role)) }
                val avatar: @Composable () -> Unit = { BrinkPersonAvatar(person, 40.dp) }
                if (person.href.isNotBlank()) {
                    ListItem(content = name, supportingContent = role, leadingContent = avatar, colors = colors,
                        trailingContent = { Icon(BrinkSymbols.OpenInNew, null, Modifier.size(20.dp)) },
                        onClick = { feedback(BrinkHaptic.Press); openBrinkLink(context, person.href) })
                } else {
                    ListItem(content = name, supportingContent = role, leadingContent = avatar, colors = colors)
                }
            }
            if (credits.location.isNotBlank()) {
                ListItem(content = { Text(stringResource(R.string.brink_p15_recorded_at, credits.location)) },
                    leadingContent = {
                        Surface(Modifier.size(40.dp), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Place, null) }
                        }
                    }, colors = colors)
            }
        }
    }
}

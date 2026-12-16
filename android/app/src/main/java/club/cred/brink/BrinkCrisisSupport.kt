@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.core.net.toUri

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale

/** A helpline and how it can be reached. Ported verbatim from the iPhone's CrisisSupportDirectory. */
internal data class BrinkCrisisLine(val reach: Reach, val number: String, val detail: String?) {
    enum class Reach { Call, CallOrText, CallOrWhatsApp }

    /** tel: and sms: accept digits and a leading + only; "13 11 14" dials nothing as written. */
    val dialable: String get() = number.filter { it.isDigit() || it == '+' }
    val callUri: Uri get() = "tel:$dialable".toUri()
    val textUri: Uri? get() = if (reach == Reach.CallOrText) "sms:$dialable".toUri() else null
    /** wa.me takes the number without its +. */
    val whatsAppUri: Uri? get() = if (reach == Reach.CallOrWhatsApp) "https://wa.me/${dialable.trimStart('+')}".toUri() else null
}

/** A video the helpline's own organisation published (title and channel as YouTube returned them). */
internal data class BrinkCrisisVideo(val videoId: String, val title: String, val channelName: String) {
    val watchUri: Uri get() = "https://www.youtube.com/watch?v=$videoId".toUri()
}

internal data class BrinkCrisisResource(val countryCode: String, val countryName: String,
    val lines: List<BrinkCrisisLine>, val videos: List<BrinkCrisisVideo>, val directoryUrl: String)

/**
 * iPhone parity (CrisisSupportDirectory.swift). Every number is copied from the iPhone table, which names each
 * operator so a reviewer can check it. Nothing is added from memory. Countries without a line still get their own
 * findahelpline page, and an unknown region gets the findahelpline root rather than another country's number.
 */
internal object BrinkCrisisSupport {
    private val lines: Map<String, List<BrinkCrisisLine>> = mapOf(
        "US" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.CallOrText, "988", "988 Suicide & Crisis Lifeline")),
        "CA" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.CallOrText, "988", "9-8-8 Suicide Crisis Helpline")),
        "GB" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "116 123", "Samaritans")),
        "IE" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "116 123", "Samaritans")),
        "AU" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "13 11 14", "Lifeline")),
        "IN" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.CallOrWhatsApp, "+91 9999 666 555", "Vandrevala Foundation")),
        "NZ" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "1737", "Need to Talk")),
        "NL" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "113", "113 Zelfmoordpreventie")),
        "BE" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "1813", "Zelfmoordlijn 1813")),
        "FR" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "3114", "Numéro national de prévention du suicide")),
        "DE" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "0800 111 0 111", "Telefonseelsorge")),
        "AT" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "142", "Telefonseelsorge")),
        "CH" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "143", "Die Dargebotene Hand")),
        "ES" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "024", "Línea de Atención a la Conducta Suicida")),
        "SE" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "90 101", "Mind Självmordslinjen")),
        "NO" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "116 123", "Mental Helse")),
        "DK" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "70 201 201", "Livslinien")),
        "BR" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "188", "Centro de Valorização da Vida")),
        "AR" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "135", "Centro de Asistencia al Suicida")),
        "MX" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "800 911 2000", "Línea de la Vida")),
        "ZA" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "0800 567 567", "SADAG")),
        "SG" to listOf(BrinkCrisisLine(BrinkCrisisLine.Reach.Call, "1767", "Samaritans of Singapore")),
    )

    /** The helpline operator's own uploads, keyed like the lines (iPhone table, verified there 2026-10-23). */
    private val videos: Map<String, List<BrinkCrisisVideo>> = mapOf(
        "US" to listOf(
            BrinkCrisisVideo("uf0qav-w8K4", "Former NFL Player Brandon Marshall's Powerful PSA on the Impact of 988", "988 Suicide & Crisis Lifeline"),
            BrinkCrisisVideo("iX2cQgAGbC4", "988 Lifeline x Sounds of Saving: Sarah Kinsley", "988 Suicide & Crisis Lifeline"),
            BrinkCrisisVideo("-iA1wVaUIsI", "988 Lifeline x Sounds of Saving: SASAMI", "988 Suicide & Crisis Lifeline"),
            BrinkCrisisVideo("MWQIx06vgaE", "988 Lifeline x Sounds of Saving: Erick the Architect", "988 Suicide & Crisis Lifeline"),
        ),
    )

    private val triggerPhrases = listOf("suicide", "suicidal", "kill myself", "end my life", "want to die",
        "don't want to live", "do not want to live", "self harm", "self-harm", "hurt myself")

    private val isoRegions: Set<String> by lazy { Locale.getISOCountries().toSet() }

    fun shouldOfferSupport(query: String): Boolean {
        // The iPhone also folds the typographic apostrophe a keyboard inserts in "don’t".
        val normalized = query.trim().lowercase(Locale.ROOT).replace('’', '\'')
        return normalized.isNotEmpty() && triggerPhrases.any { normalized.contains(it) }
    }

    /** First real ISO region among the hint (the Discover storefront) and the device region; null when none is. */
    fun region(vararg candidates: String?): String? = candidates.asSequence()
        .mapNotNull { it?.trim()?.uppercase(Locale.ROOT) }
        .firstOrNull { it.length == 2 && it in isoRegions }

    fun resource(query: String, region: String?, displayLocale: Locale = Locale.getDefault()): BrinkCrisisResource? {
        if (!shouldOfferSupport(query)) return null
        val directory = region?.let { "https://findahelpline.com/countries/${it.lowercase(Locale.ROOT)}/topics/suicidal-thoughts" }
            ?: "https://findahelpline.com/"
        return BrinkCrisisResource(region.orEmpty(),
            region?.let { Locale("", it).getDisplayCountry(displayLocale).takeIf { name -> name.isNotBlank() && name != it } }.orEmpty(),
            region?.let(lines::get).orEmpty(), region?.let(videos::get).orEmpty(), directory)
    }

    internal fun open(context: Context, uri: Uri, dial: Boolean = false) {
        val action = when {
            dial -> Intent.ACTION_DIAL
            uri.scheme == "sms" -> Intent.ACTION_SENDTO
            else -> Intent.ACTION_VIEW
        }
        runCatching { context.startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/** Above Search results for a query about self-harm. Reaching someone comes first; reading comes after. */
@Composable
internal fun BrinkCrisisSupportBanner(resource: BrinkCrisisResource, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    var sheet by rememberSaveable { mutableStateOf(false) }
    Surface(modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
        shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Icon(BrinkSymbols.Favorite, null)
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Text(stringResource(R.string.brink_p15_crisis_title), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMediumEmphasized)
                    Text(stringResource(R.string.brink_p15_crisis_care), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val line = resource.lines.firstOrNull()
            if (line != null) BrinkCrisisReach(line)
            else Text(if (resource.countryName.isEmpty()) stringResource(R.string.brink_p15_crisis_find_near)
                else stringResource(R.string.brink_p15_crisis_find_in, resource.countryName), style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider()
            ListItem(content = { Text(stringResource(R.string.brink_p15_crisis_not_alone), style = MaterialTheme.typography.titleSmall) },
                leadingContent = { Icon(Icons.Default.Groups, null) },
                trailingContent = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
                onClick = { feedback(BrinkHaptic.Press); sheet = true },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            HorizontalDivider()
            TextButton(onClick = { BrinkCrisisSupport.open(context, resource.directoryUrl.toUri()) }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (resource.lines.isEmpty()) R.string.brink_p15_crisis_find_local else R.string.brink_p15_crisis_more_local))
                Spacer(Modifier.width(BrinkSpacing.space100))
                Icon(BrinkSymbols.OpenInNew, null, Modifier.size(18.dp))
            }
            Text(stringResource(R.string.brink_p15_crisis_emergency), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (sheet) BrinkCrisisSupportSheet(resource) { sheet = false }
}

/** Call carries the fill; the number stays out of the label (it wraps), but screen readers hear it. */
@Composable
private fun BrinkCrisisReach(line: BrinkCrisisLine) {
    val context = LocalContext.current
    val callLabel = stringResource(R.string.brink_p15_crisis_call_number, line.number)
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            Button(onClick = { BrinkCrisisSupport.open(context, line.callUri, dial = true) },
                modifier = Modifier.weight(1f).semantics { contentDescription = callLabel }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.Call, null, Modifier.size(18.dp)); Spacer(Modifier.width(BrinkSpacing.space100))
                Text(stringResource(R.string.brink_p15_crisis_call))
            }
            line.textUri?.let { uri ->
                val label = stringResource(R.string.brink_p15_crisis_message_number, line.number)
                FilledTonalButton(onClick = { BrinkCrisisSupport.open(context, uri) },
                    modifier = Modifier.weight(1f).semantics { contentDescription = label }, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.AutoMirrored.Filled.Chat, null, Modifier.size(18.dp)); Spacer(Modifier.width(BrinkSpacing.space100))
                    Text(stringResource(R.string.brink_p15_crisis_message))
                }
            }
            line.whatsAppUri?.let { uri ->
                val label = stringResource(R.string.brink_p15_crisis_whatsapp_number, line.number)
                FilledTonalButton(onClick = { BrinkCrisisSupport.open(context, uri) },
                    modifier = Modifier.weight(1f).semantics { contentDescription = label }, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.AutoMirrored.Filled.Chat, null, Modifier.size(18.dp)); Spacer(Modifier.width(BrinkSpacing.space100))
                    Text(stringResource(R.string.brink_p15_crisis_whatsapp))
                }
            }
        }
        // Who answers: the organisation's own name, never translated.
        line.detail?.takeIf(String::isNotBlank)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private data class BrinkCrisisStep(val icon: ImageVector, val title: Int, val body: Int)

@Composable
private fun BrinkCrisisSupportSheet(resource: BrinkCrisisResource, dismiss: () -> Unit) {
    val context = LocalContext.current
    val steps = remember {
        listOf(BrinkCrisisStep(Icons.Default.RecordVoiceOver, R.string.brink_p15_crisis_step_tell, R.string.brink_p15_crisis_step_tell_body),
            BrinkCrisisStep(Icons.Default.Shield, R.string.brink_p15_crisis_step_distance, R.string.brink_p15_crisis_step_distance_body),
            BrinkCrisisStep(Icons.Default.Schedule, R.string.brink_p15_crisis_step_wait, R.string.brink_p15_crisis_step_wait_body),
            BrinkCrisisStep(Icons.Default.WaterDrop, R.string.brink_p15_crisis_step_body, R.string.brink_p15_crisis_step_body_body))
    }
    BrinkSheet(dismiss) { close ->
        BrinkSheetHeader(stringResource(R.string.brink_p15_crisis_not_alone), close)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(horizontal = BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            Text(stringResource(R.string.brink_p15_crisis_sheet_intro), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            BrinkSettingsSection(stringResource(R.string.brink_p15_crisis_helps_now), bottomSpacing = 0.dp, literal = true) {
                steps.forEach { step ->
                    ListItem(content = { Text(stringResource(step.title), style = MaterialTheme.typography.titleSmall) },
                        supportingContent = { Text(stringResource(step.body)) }, leadingContent = { Icon(step.icon, null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                }
            }
            if (resource.videos.isNotEmpty()) BrinkSettingsSection(stringResource(R.string.brink_p15_crisis_videos),
                stringResource(R.string.brink_p15_crisis_videos_help), bottomSpacing = 0.dp, literal = true) {
                resource.videos.forEach { video ->
                    ListItem(content = { Text(video.title, maxLines = 2) }, supportingContent = { Text(video.channelName) },
                        leadingContent = { Icon(BrinkSymbols.PlayCircleOutline, null) },
                        trailingContent = { Icon(BrinkSymbols.OpenInNew, null) },
                        onClick = { BrinkCrisisSupport.open(context, video.watchUri) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                }
            }
            BrinkSettingsSection(stringResource(R.string.brink_p15_crisis_reach_now), bottomSpacing = 0.dp, literal = true) {
                resource.lines.firstOrNull()?.let { line ->
                    val callLabel = stringResource(R.string.brink_p15_crisis_call)
                    ListItem(content = { Text(callLabel) },
                        supportingContent = line.detail?.let { detail -> { Text(detail) } },
                        leadingContent = { Icon(Icons.Default.Call, null) },
                        onClick = { BrinkCrisisSupport.open(context, line.callUri, dial = true) },
                        modifier = Modifier.semantics { contentDescription = "$callLabel ${line.number}" },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                    line.textUri?.let { uri -> ListItem(content = { Text(stringResource(R.string.brink_p15_crisis_message)) },
                        leadingContent = { Icon(Icons.AutoMirrored.Filled.Chat, null) },
                        onClick = { BrinkCrisisSupport.open(context, uri) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) }
                    line.whatsAppUri?.let { uri -> ListItem(content = { Text(stringResource(R.string.brink_p15_crisis_whatsapp)) },
                        leadingContent = { Icon(Icons.AutoMirrored.Filled.Chat, null) },
                        onClick = { BrinkCrisisSupport.open(context, uri) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) }
                }
                ListItem(content = { Text(stringResource(if (resource.lines.isEmpty()) R.string.brink_p15_crisis_find_local
                    else R.string.brink_p15_crisis_more_local)) },
                    leadingContent = { Icon(BrinkSymbols.ViewList, null) }, trailingContent = { Icon(BrinkSymbols.OpenInNew, null) },
                    onClick = { BrinkCrisisSupport.open(context, resource.directoryUrl.toUri()) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            }
            Text(stringResource(R.string.brink_p15_crisis_free) + "\n" + stringResource(R.string.brink_p15_crisis_emergency),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The one action that stays on screen however far the reading scrolls.
        resource.lines.firstOrNull()?.let { line ->
            val label = stringResource(R.string.brink_p15_crisis_call_number, line.number)
            Button(onClick = { BrinkCrisisSupport.open(context, line.callUri, dial = true) },
                modifier = Modifier.fillMaxWidth().padding(BrinkSpacing.space200).heightIn(min = 56.dp).semantics { contentDescription = label },
                shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.Call, null); Spacer(Modifier.width(BrinkSpacing.space100))
                Text(stringResource(R.string.brink_p15_crisis_call))
            }
        } ?: Spacer(Modifier.height(BrinkSpacing.space300))
    }
}

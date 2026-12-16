@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.core.net.toUri

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.material.icons.filled.Email
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * iPhone Settings › Transcription. Device-local, like the iPhone's permission to use the network for cloud
 * transcripts. Defaults match the iPhone: prepare during playback and cloud transcripts on, everything else off.
 */
internal data class BrinkTranscriptSettings(
    val prepareDuringPlayback: Boolean = true,
    val cloud: Boolean = true,
    val wifiOnly: Boolean = false,
    val showByDefault: Boolean = false,
    val avoidSpoilers: Boolean = false,
    val hideExplicitWords: Boolean = false,
)

internal object BrinkTranscriptSettingsStore {
    private const val FAMILY = "brink-transcripts"
    @Volatile private var state: MutableStateFlow<BrinkTranscriptSettings>? = null

    private fun preferences(context: Context) = BrinkStorage.preferences(context.applicationContext, FAMILY)

    fun flow(context: Context): StateFlow<BrinkTranscriptSettings> = state ?: synchronized(this) {
        state ?: MutableStateFlow(read(context)).also { state = it }
    }

    fun current(context: Context): BrinkTranscriptSettings = flow(context).value

    private fun read(context: Context): BrinkTranscriptSettings {
        val p = preferences(context)
        val d = BrinkTranscriptSettings()
        return BrinkTranscriptSettings(
            prepareDuringPlayback = p.getBoolean("prepareDuringPlayback", d.prepareDuringPlayback),
            cloud = p.getBoolean("cloud", d.cloud),
            wifiOnly = p.getBoolean("wifiOnly", d.wifiOnly),
            showByDefault = p.getBoolean("showByDefault", d.showByDefault),
            avoidSpoilers = p.getBoolean("avoidSpoilers", d.avoidSpoilers),
            hideExplicitWords = p.getBoolean("hideExplicitWords", d.hideExplicitWords),
        )
    }

    fun update(context: Context, transform: (BrinkTranscriptSettings) -> BrinkTranscriptSettings) {
        val before = current(context)
        val next = transform(before)
        if (next == before) return
        (flow(context) as MutableStateFlow).value = next
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            check(preferences(app).commitChanges { putBoolean("prepareDuringPlayback", next.prepareDuringPlayback)
                .putBoolean("cloud", next.cloud).putBoolean("wifiOnly", next.wifiOnly)
                .putBoolean("showByDefault", next.showByDefault).putBoolean("avoidSpoilers", next.avoidSpoilers)
                .putBoolean("hideExplicitWords", next.hideExplicitWords) })
        }
    }

    /** The settings as the player applies them: the iPhone shows (and honours) them only with Brink+. */
    fun effective(context: Context): BrinkTranscriptSettings =
        if (BrinkPlusAccess.unlocked.value) current(context)
        else BrinkTranscriptSettings(prepareDuringPlayback = false, cloud = false, showByDefault = false, avoidSpoilers = false, hideExplicitWords = false)

    /** Every transcript saved on this device: publisher and cloud copies, and on-device transcriptions. */
    fun deleteSaved(context: Context) {
        val app = context.applicationContext
        app.cacheDir.listFiles { file -> file.name.startsWith("transcript-") }.orEmpty().forEach(File::delete)
        BrinkDeviceTranscriptStore.directory(app).listFiles().orEmpty().forEach { it.deleteRecursively() }
    }
}

@Composable
internal fun rememberBrinkTranscriptSettings(): State<BrinkTranscriptSettings> {
    val context = LocalContext.current.applicationContext
    val flow = remember(context) { BrinkTranscriptSettingsStore.flow(context) }
    return flow.collectAsState()
}

/** iPhone `TranscriptionSettings.maskExplicitWords`: the first letter stays, the rest become bullets. Same length. */
internal object BrinkTranscriptExplicitWords {
    private val pattern = Regex("\\b(fuck(?:ing|ed|er|ers|s)?|shit(?:ty|ting|s)?|bitch(?:es|ing|y)?|asshole(?:s)?|cunt(?:s)?|" +
        "dick(?:s|head|heads)?|piss(?:ed|ing)?|bastard(?:s)?|motherfucker(?:s)?|goddamn(?:ed)?)\\b", RegexOption.IGNORE_CASE)

    fun mask(text: String): String {
        if (text.isEmpty()) return text
        return pattern.replace(text) { match -> match.value.take(1) + "•".repeat(match.value.length - 1) }
    }
}

private const val SUGGESTIONS_ADDRESS = "hello@trybrink.app"

/** Settings › Transcripts, in the iPhone's order. */
@Composable
internal fun BrinkTranscriptSettingsSection(model: BrinkViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val settings by rememberBrinkTranscriptSettings()
    val unlocked = rememberBrinkPlusUnlocked()
    val paywall = LocalBrinkPlusPaywall.current
    val scope = rememberCoroutineScope()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    fun change(transform: (BrinkTranscriptSettings) -> BrinkTranscriptSettings) = BrinkTranscriptSettingsStore.update(context, transform)
    val subject = stringResource(R.string.brink_p15_tr_suggest_subject)
    val body = stringResource(R.string.brink_p15_tr_suggest_body)
    val mailFailed = stringResource(R.string.brink_p15_tr_mail_failed, SUGGESTIONS_ADDRESS)
    BrinkSettingsSection(stringResource(R.string.brink_p15_tr_section),
        if (unlocked) null else stringResource(R.string.brink_p15_tr_plus_footer)) {
        if (unlocked) {
            BrinkSettingsSwitch(stringResource(R.string.brink_p15_tr_prepare), stringResource(R.string.brink_p15_tr_prepare_detail),
                settings.prepareDuringPlayback, enabled) { value -> change { it.copy(prepareDuringPlayback = value) } }
            BrinkSettingsSwitch(stringResource(R.string.brink_p15_tr_cloud), stringResource(R.string.brink_p15_tr_cloud_detail),
                settings.cloud, enabled) { value -> change { it.copy(cloud = value) } }
            if (settings.cloud) BrinkSettingsSwitch(stringResource(R.string.brink_p15_tr_wifi), stringResource(R.string.brink_p15_tr_wifi_detail),
                settings.wifiOnly, enabled) { value -> change { it.copy(wifiOnly = value) } }
        } else {
            BrinkSettingsAction(stringResource(R.string.brink_p15_tr_plus), stringResource(R.string.brink_p15_tr_plus_detail),
                BrinkSymbols.AutoAwesome, enabled) { paywall(BrinkPlusFeature.Transcripts) }
        }
    }
    if (unlocked) {
        BrinkSettingsSection(stringResource(R.string.brink_settings_transcript_display), icon = BrinkSymbols.Subtitles) {
            BrinkSettingsSwitch(stringResource(R.string.brink_p15_tr_show_default), stringResource(R.string.brink_p15_tr_show_default_detail),
                settings.showByDefault, enabled) { value -> change { it.copy(showByDefault = value) } }
            BrinkSettingsSwitch(stringResource(R.string.brink_p15_tr_spoilers), stringResource(R.string.brink_p15_tr_spoilers_detail),
                settings.avoidSpoilers, enabled) { value -> change { it.copy(avoidSpoilers = value) } }
            BrinkSettingsSwitch(stringResource(R.string.brink_p15_tr_explicit), stringResource(R.string.brink_p15_tr_explicit_detail),
                settings.hideExplicitWords, enabled) { value -> change { it.copy(hideExplicitWords = value) } }
        }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_manage_transcripts), icon = BrinkSymbols.Tune) {
        // Opens a draft in the mail app; nothing is sent until the listener sends it.
        BrinkSettingsAction(stringResource(R.string.brink_p15_tr_suggest), stringResource(R.string.brink_p15_tr_suggest_detail),
            androidx.compose.material.icons.Icons.Default.Email, enabled) {
            val uri = ("mailto:$SUGGESTIONS_ADDRESS?subject=" + Uri.encode(subject) + "&body=" + Uri.encode(body)).toUri()
            try { context.startActivity(Intent(Intent.ACTION_SENDTO, uri)) }
            catch (_: ActivityNotFoundException) { model.message(mailFailed) }
        }
        BrinkSettingsAction(stringResource(R.string.brink_p15_tr_delete), stringResource(R.string.brink_p15_tr_delete_detail),
            BrinkSymbols.Delete, enabled) { confirmDelete = true }
    }
    if (confirmDelete) {
        val deleted = stringResource(R.string.brink_p15_tr_deleted)
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.brink_p15_tr_delete_confirm)) },
            text = { Text(stringResource(R.string.brink_p15_tr_delete_confirm_detail)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        withContext(Dispatchers.IO) { BrinkTranscriptSettingsStore.deleteSaved(context) }
                        model.message(deleted)
                    }
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_tr_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) }
            })
    }
}

package club.cred.brink

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Locale
import kotlin.math.sqrt

/** Feedback goes to the team by email: the device in the subject, the build under the listener's own words. */
internal object BrinkFeedbackMail {
    const val ADDRESS = "feedback@trybrink.app"

    /** "Google Pixel 7"; the maker is not repeated when the model already starts with it. */
    fun deviceName(manufacturer: String = Build.MANUFACTURER, model: String = Build.MODEL): String {
        val maker = manufacturer.trim().replaceFirstChar { it.titlecase(Locale.ROOT) }
        val name = model.trim()
        return when {
            name.isEmpty() -> maker.ifEmpty { "Android device" }
            maker.isEmpty() || name.startsWith(maker, ignoreCase = true) -> name
            else -> "$maker $name"
        }
    }

    fun subject(device: String): String = "Brink feedback · $device"

    /** Room for the message first; the build sits below a rule so it is easy to read past. */
    fun body(versionName: String, versionCode: Long, buildType: String, device: String,
        androidRelease: String, sdk: Int, locale: String): String = buildString {
        append("\n\n\n—\n")
        append("Build: Brink for Android ").append(versionName).append(" (").append(versionCode).append(") · ").append(buildType).append('\n')
        append("Device: ").append(device).append(" · Android ").append(androidRelease).append(" (API ").append(sdk).append(")\n")
        append("Language: ").append(locale).append('\n')
    }

    /**
     * The mail app with the message drafted. With [attachment] (the diagnostics file) it is a send to email apps only,
     * carrying the file; without one, a plain mailto.
     */
    fun intent(context: Context, attachment: File? = null): Intent {
        val device = deviceName()
        val subject = subject(device)
        val body = body(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(), BuildConfig.BUILD_TYPE, device,
            Build.VERSION.RELEASE.orEmpty(), Build.VERSION.SDK_INT, Locale.getDefault().toLanguageTag())
        // Some mail apps read the mailto query, others only the extras; both carry the same text.
        val mailto = Uri.parse("mailto:$ADDRESS?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}")
        val intent = if (attachment == null) Intent(Intent.ACTION_SENDTO, mailto) else {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".shares", attachment)
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(attachment.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // Only email apps, not every app that takes a text file.
                selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
            }
        }
        return intent.putExtra(Intent.EXTRA_EMAIL, arrayOf(ADDRESS))
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, body)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Opens the mail app with [diagnostics] attached, or without it when no mail app takes attachments.
     * False when no mail app can take it at all, so the caller can show the address instead.
     */
    fun send(context: Context, diagnostics: File? = null): Boolean {
        fun open(attachment: File?) = try { context.startActivity(intent(context, attachment)); true }
            catch (_: ActivityNotFoundException) { false } catch (_: IllegalArgumentException) { false }
        return diagnostics != null && open(diagnostics) || open(null)
    }
}

/**
 * Three jolts of 2 g or more within a second count as a shake (a brisk shake, not a violent one); a cooldown keeps
 * one shake from asking twice. Walking and putting the phone down stay well under it.
 */
internal class BrinkShakeGesture(
    private val thresholdG: Float = 2.0f, private val jolts: Int = 3,
    private val windowMs: Long = 1_000, private val joltGapMs: Long = 100, private val cooldownMs: Long = 3_000,
) {
    private var firstMs = 0L
    private var lastMs = Long.MIN_VALUE / 2
    private var count = 0
    private var firedMs = Long.MIN_VALUE / 2

    fun onSample(timeMs: Long, x: Float, y: Float, z: Float): Boolean {
        if (sqrt(x * x + y * y + z * z) / GRAVITY < thresholdG) return false
        if (timeMs - lastMs < joltGapMs) return false
        if (count == 0 || timeMs - firstMs > windowMs) { firstMs = timeMs; count = 0 }
        count++
        lastMs = timeMs
        if (count < jolts) return false
        count = 0
        if (timeMs - firedMs < cooldownMs) return false
        firedMs = timeMs
        return true
    }

    private companion object { const val GRAVITY = 9.80665f }
}

/** Device-local switch (Settings → Help & feedback); on by default. */
internal object BrinkShakeFeedback {
    private const val PREFS = "brink-feedback"
    private const val KEY = "shake-to-send"
    private val enabledState = MutableStateFlow(true)
    @Volatile private var loaded = false

    fun enabled(context: Context): StateFlow<Boolean> {
        if (!loaded) synchronized(this) {
            if (!loaded) { enabledState.value = prefs(context).getBoolean(KEY, true); loaded = true }
        }
        return enabledState
    }

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit { putBoolean(KEY, value) }
        loaded = true
        enabledState.value = value
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Listens only while Brink is in the foreground, then asks before [onSend] opens the mail app. */
@Composable
internal fun BrinkShakeToSendFeedback(onSend: () -> Unit) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    val enabled by remember(context) { BrinkShakeFeedback.enabled(context) }.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }
    val haptic by rememberUpdatedState(feedback)
    LifecycleResumeEffect(enabled, context) {
        val manager = if (enabled) context.getSystemService(SensorManager::class.java) else null
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val gesture = BrinkShakeGesture()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.values.size < 3 || asking) return
                if (gesture.onSample(event.timestamp / 1_000_000, event.values[0], event.values[1], event.values[2])) {
                    haptic(BrinkHaptic.Confirm)
                    asking = true
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        // Game rate (about 50 Hz): at the UI rate short jolts fell between samples and gentler shakes were missed.
        if (sensor != null) manager?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onPauseOrDispose { manager?.unregisterListener(listener) }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        properties = androidx.compose.ui.window.DialogProperties(blurBehindRadius = brinkWindowBlurBehindRadius()),
        title = { Text(stringResource(R.string.brink_feedback_shake_title)) },
        text = { Text(stringResource(R.string.brink_feedback_shake_body)) },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                feedback(BrinkHaptic.Press)
                onSend()
            }) { Text(stringResource(R.string.brink_feedback_send)) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.brink_ui_not_now_a0e63d)) } },
    )
}

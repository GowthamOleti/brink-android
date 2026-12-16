package club.cred.brink

import android.app.*
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/** FCM carries no audio, URL or command. Only a current, authenticated socket can authorize playback. */
internal object BrinkWake {
    private const val CHANNEL = "brink_remote_playback"
    const val NOTIFICATION = 0x425246
    private const val WINDOW = 15000L
    lateinit var player: Class<out Service>
    lateinit var listen: suspend (Context) -> Unit
    private lateinit var current: (Context) -> String?
    private lateinit var token: suspend (Context) -> String?
    private lateinit var app: Context

    fun install(context: Context, service: Class<out Service>, connect: suspend (Context) -> Unit,
                session: (Context) -> String?, provider: suspend (Context) -> String?) {
        app = context.applicationContext
        player = service
        listen = connect
        current = session
        token = provider
    }

    private fun prefs(context: Context) = context.getSharedPreferences("brink-playback-push", Context.MODE_PRIVATE)

    private fun fingerprint(auth: String) = android.util.Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(auth.toByteArray()), android.util.Base64.NO_WRAP)

    suspend fun registration(auth: String): String? = withContext(Dispatchers.IO) {
        if (!::app.isInitialized) return@withContext null
        val device = token(app)?.takeIf { it.length in 100..1024 } ?: return@withContext null
        val store = prefs(app)
        currentCoroutineContext().ensureActive()
        val binding = fingerprint(auth)
        val previous = store.getString("proof", null)?.takeIf { store.getString("session", null) == binding }
        val proof = previous ?: UUID.randomUUID().toString()
        if (previous == null && !store.edit().putString("session", binding).putString("proof", proof).commit()) return@withContext null
        JSONObject().put("type", "register").put("token", device).put("proof", proof).toString()
    }

    fun accepts(nonce: String, proof: String?, stored: String?, last: String?, age: Long) =
        nonce.length == 36 && runCatching { UUID.fromString(nonce).toString() == nonce }.getOrDefault(false) &&
            proof != null && proof == stored && nonce != last && age in -5000L..WINDOW

    // Firebase dispatches data messages off the UI thread. Reject retries before starting a service.
    fun receive(context: Context, data: Map<String, String>, sent: Long, high: Boolean) {
        val nonce = data["nonce"] ?: return
        val age = System.currentTimeMillis() - sent
        val prefs = prefs(context)
        if (!accepts(nonce, data["proof"], prefs.getString("proof", null), prefs.getString("last", null), age)) return
        val auth = runCatching { current(context) }.getOrNull() ?: return
        if (fingerprint(auth) != prefs.getString("session", null)) return
        if (!prefs.edit().putString("last", nonce).commit()) return
        val intent = Intent(context, BrinkWakeService::class.java).putExtra("nonce", nonce)
            .putExtra("deadline", SystemClock.elapsedRealtime() + WINDOW - age.coerceAtLeast(0))
        if (high && runCatching { context.startForegroundService(intent) }.getOrNull() != null) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.areNotificationsEnabled()) {
            val tap = PendingIntent.getForegroundService(context, NOTIFICATION, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            runCatching { manager.notify(NOTIFICATION, notification(context, "Tap to connect this device")
                .setContentIntent(tap).setAutoCancel(true).setTimeoutAfter((WINDOW - age).coerceAtLeast(1)).build()) }
        }
    }

    fun notification(context: Context, text: String): Notification.Builder {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Remote playback", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Brink").setContentText(text).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
    }
}

/** A bounded bridge to the ordinary Media3 service. Its playback lifecycle takes over once playing. */
class BrinkWakeService : Service() {
    private var job: Job? = null
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nonce = intent?.getStringExtra("nonce")
        val deadline = intent?.getLongExtra("deadline", 0) ?: 0
        if (nonce == null || SystemClock.elapsedRealtime() > deadline || runCatching {
                startForeground(BrinkWake.NOTIFICATION, BrinkWake.notification(this, "Connecting for remote playback…")
                    .setForegroundServiceBehaviorIfAvailable().build())
            }.isFailure) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        job?.cancel()
        job = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val session = SessionToken(this@BrinkWakeService, ComponentName(this@BrinkWakeService, BrinkWake.player))
                val future = MediaController.Builder(this@BrinkWakeService, session).buildAsync()
                try {
                    withTimeoutOrNull(32000) {
                        suspendCancellableCoroutine<Unit> { continuation ->
                            future.addListener({
                                if (continuation.isActive) continuation.resumeWith(runCatching { future.get(); Unit })
                            }, androidx.core.content.ContextCompat.getMainExecutor(this@BrinkWakeService))
                        }
                        if (SystemClock.elapsedRealtime() > deadline) return@withTimeoutOrNull
                        val live = launch { BrinkWake.listen(applicationContext) }
                        try {
                            BrinkDevices.acknowledgeWake(nonce, deadline)
                            BrinkDevices.state.first { devices -> devices.peers.any { it.id == devices.self && it.active } }
                            delay(1500)
                        } finally { live.cancel() }
                    }
                } finally { MediaController.releaseFuture(future) }
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { /* The source stays in control when binding fails. */ }
            finally { stopSelf(startId) }
        }
        return START_NOT_STICKY
    }

    private fun Notification.Builder.setForegroundServiceBehaviorIfAvailable() = apply {
        if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }

    override fun onDestroy() {
        job?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

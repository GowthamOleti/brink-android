package club.cred.brink

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.tasks.await

/**
 * Phone builds receive new-episode push through Firebase Cloud Messaging. Firebase is configured by
 * `app/google-services.json`; a build without that file has no Firebase app, reports no token and
 * keeps the hourly on-device check as its only source of alerts.
 */
internal val brinkPushTransport: BrinkPushTransport? = object : BrinkPushTransport {
    override suspend fun token(context: Context): String? {
        if (FirebaseApp.getApps(context).isEmpty()) return null
        if (GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) return null
        // A transient failure (no network yet, Play services updating) is retried at the next roster sync.
        return runCatching { FirebaseMessaging.getInstance().token.await() }.getOrNull()?.takeIf(String::isNotBlank)
    }
}

class BrinkFirebaseMessagingService : BrinkWakeMessaging() {
    override fun onNewToken(token: String) { super.onNewToken(token); BrinkPushAlerts.requestSync(applicationContext) }
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["kind"] == "brink-wake-v1") super.onMessageReceived(message)
        else BrinkPushAlerts.onMessage(applicationContext, message.data)
    }
}

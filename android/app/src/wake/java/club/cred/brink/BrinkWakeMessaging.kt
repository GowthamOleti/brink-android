package club.cred.brink

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.tasks.await

internal suspend fun brinkWakeToken(context: Context): String? {
    if (FirebaseApp.getApps(context).isEmpty()) return null
    return FirebaseMessaging.getInstance().token.await()
}

open class BrinkWakeMessaging : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { BrinkDevices.refreshRegistration() }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["kind"] != "brink-wake-v1") return
        BrinkWake.receive(applicationContext, message.data, message.sentTime, message.priority == RemoteMessage.PRIORITY_HIGH)
    }
}

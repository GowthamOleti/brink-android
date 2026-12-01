package club.cred.brink

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.DeviceIdentifierCollectionMode
import com.revenuecat.purchases.LogHandler
import com.revenuecat.purchases.Purchases
import com.revenuecat.purchases.PurchasesAreCompletedBy
import com.revenuecat.purchases.PurchasesConfiguration
import com.revenuecat.purchases.PurchasesError
import com.revenuecat.purchases.interfaces.SyncPurchasesCallback

/** Reports owned Play purchases on demand. Brink's BillingClient grants access and acknowledges purchases. */
@MainThread
internal object BrinkRevenueCatObserver {
    private const val TAG = "BrinkRevenueCat"
    private const val RECHECK_MS = 10 * 60 * 1_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var sdk: Purchases? = null
    private var lastTokens = emptySet<String>()
    private var lastAttemptAt = 0L
    private var syncing = false
    private var queuedTokens: Set<String>? = null

    fun sync(application: Application, tokens: Set<String>, afterRestore: Boolean = false) {
        if (syncing) {
            queuedTokens = tokens.takeUnless { it == lastTokens }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!afterRestore && tokens == lastTokens && now - lastAttemptAt < RECHECK_MS) return
        lastTokens = tokens
        lastAttemptAt = now
        syncing = true
        try {
            purchases(application).syncPurchases(object : SyncPurchasesCallback {
                override fun onSuccess(customerInfo: CustomerInfo) {
                    mainHandler.post { finish(application) }
                }

                override fun onError(error: PurchasesError) {
                    Log.w(TAG, "Play purchase reporting failed (${error.code})")
                    mainHandler.post { finish(application) }
                }
            })
        } catch (_: Exception) {
            Log.w(TAG, "Could not start Play purchase reporting")
            finish(application)
        }
    }

    private fun purchases(application: Application): Purchases = sdk ?: run {
        // SDK error messages can include the full Play receipt. Log only our callback's error code.
        Purchases.logHandler = object : LogHandler {
            override fun v(tag: String, msg: String) = Unit
            override fun d(tag: String, msg: String) = Unit
            override fun i(tag: String, msg: String) = Unit
            override fun w(tag: String, msg: String) = Unit
            override fun e(tag: String, msg: String, throwable: Throwable?) = Unit
        }
        Purchases.configure(
            PurchasesConfiguration.Builder(application, BuildConfig.REVENUECAT_GOOGLE_PUBLIC_SDK_KEY)
                .purchasesAreCompletedBy(PurchasesAreCompletedBy.MY_APP)
                .deviceIdentifierCollectionMode(DeviceIdentifierCollectionMode.MANUAL_ONLY)
                .diagnosticsEnabled(false)
                .showInAppMessagesAutomatically(false)
                .build(),
        ).also { sdk = it }
    }

    private fun finish(application: Application) {
        syncing = false
        val pending = queuedTokens ?: return
        queuedTokens = null
        sync(application, pending)
    }
}

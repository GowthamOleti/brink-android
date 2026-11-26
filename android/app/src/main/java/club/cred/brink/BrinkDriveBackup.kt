package club.cred.brink

import android.accounts.Account
import android.content.Context
import androidx.work.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.TimeUnit

internal object BrinkDriveBackup {
    // Shared by the foreground flow and scheduled worker; prevents restore/upload overlap.
    val mutex = Mutex()
    private const val COHORT_KEY = "backupCohort"

    fun prefs(context: Context) = context.getSharedPreferences("brink-drive", Context.MODE_PRIVATE)

    /** The caller holds [mutex]. Drive preferences are excluded from OS backup and transfer. */
    suspend fun backupCohort(context: Context): String? = withContext(Dispatchers.IO) {
        val settings = prefs(context)
        BrinkDriveClient.validCohort(settings.getString(COHORT_KEY, null)) ?: run {
            val newCohort = UUID.randomUUID().toString()
            newCohort.takeIf { settings.edit().putString(COHORT_KEY, newCohort).commit() }
        }
    }

    fun authorization(email: String?) = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(BrinkDriveClient.SCOPE)))
        .apply { if (!email.isNullOrBlank()) setAccount(Account(email, "com.google")) }
        .build()
    fun schedule(context: Context) {
        val prefs = prefs(context)
        val manager = WorkManager.getInstance(context)
        if (!prefs.getBoolean("automatic", false) || prefs.getString("account", null) == null) {
            manager.cancelUniqueWork("brink-drive-daily")
            return
        }
        val request = PeriodicWorkRequestBuilder<BrinkDriveBackupWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(
                if (prefs.getBoolean("wifiOnly", true)) NetworkType.UNMETERED else NetworkType.CONNECTED
            ).setRequiresBatteryNotLow(true).build()).build()
        manager.enqueueUniquePeriodicWork("brink-drive-daily", ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

class BrinkDriveBackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = BrinkDriveBackup.mutex.withLock {
        val prefs = BrinkDriveBackup.prefs(applicationContext)
        val account = prefs.getString("account", null) ?: return@withLock Result.success()
        if (!prefs.getBoolean("automatic", false)) return@withLock Result.success()
        try {
            val authorization = Identity.getAuthorizationClient(applicationContext)
                .authorize(BrinkDriveBackup.authorization(account)).await()
            if (authorization.hasResolution() || authorization.accessToken == null) {
                prefs.edit().putString("problem", "Reconnect Google Drive in Library Backup to resume automatic backups.").apply()
                return@withLock Result.failure()
            }
            val client = BrinkDriveClient(authorization.accessToken!!, BrinkDriveBackup.backupCohort(applicationContext))
            check(client.accountEmail().equals(account, ignoreCase = true)) { "Reconnect the selected Google account" }
            BrinkBackupSnapshot.afterPendingWrites(applicationContext).use { prepared -> client.upload(prepared) }
            prefs.edit().putLong("lastBackup", System.currentTimeMillis()).remove("problem").apply()
            Result.success()
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            prefs.edit().putString("problem", error.message?.take(180) ?: "Automatic backup failed. Open Library Backup to retry.").apply()
            if (error is java.io.IOException || error is DriveFailure && (error.status == 429 || error.status >= 500)) Result.retry() else Result.failure()
        }
    }
}

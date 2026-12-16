package club.cred.brink

import androidx.core.content.edit

import android.accounts.Account
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.work.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal object BrinkDriveBackup {
    // Shared by the foreground flow and scheduled worker; prevents restore/upload overlap.
    val mutex = Mutex()
    private const val COHORT_KEY = "backupCohort"
    private const val DAILY = "brink-drive-daily"
    private const val SOON = "brink-drive-soon"
    /** The library revision the last successful backup captured; a run with nothing newer uploads nothing. */
    internal const val REVISION_KEY = "backupRevision"
    /** A change waits this long, so a burst of edits or a listening session's checkpoints becomes one backup. */
    internal const val SOON_DELAY_MINUTES = 15L
    /** When a library last failed the size limit. Automatic runs skip until a day has passed; a manual backup still tries. */
    internal const val TOO_LARGE_AT_KEY = "tooLargeAt"
    internal val TOO_LARGE_BACKOFF_MS = TimeUnit.DAYS.toMillis(1)

    /** Each skipped run costs a preference read, not a snapshot written to cache and thrown away. */
    internal fun backingOff(tooLargeAt: Long, now: Long): Boolean = tooLargeAt > 0 && now - tooLargeAt in 0 until TOO_LARGE_BACKOFF_MS
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    /** Off the caller's thread: SharedPreferences may load from disk and WorkManager writes its own database. */
    fun requestSoonAsync(context: Context) { scope.launch { runCatching { requestSoon(context) } } }

    private fun requestSoon(context: Context) {
        val prefs = prefs(context)
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED || !prefs.getBoolean("automatic", false) ||
            prefs.getString("account", null) == null) return
        val request = OneTimeWorkRequestBuilder<BrinkDriveBackupWorker>()
            .setInitialDelay(SOON_DELAY_MINUTES, TimeUnit.MINUTES)
            .setConstraints(constraints(prefs)).build()
        // Appending keeps a change made while a backup is uploading: it runs once that backup finishes.
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    private fun constraints(prefs: SharedPreferences) = Constraints.Builder().setRequiredNetworkType(
        if (prefs.getBoolean("wifiOnly", true)) NetworkType.UNMETERED else NetworkType.CONNECTED
    ).setRequiresBatteryNotLow(true).build()

    fun libraryRevision(context: Context): Long = BrinkStorage.googleSyncState(context).revision

    fun prefs(context: Context) = context.getSharedPreferences("brink-drive", Context.MODE_PRIVATE)

    /**
     * Connects Drive backup and library sync to [email] once Drive permission is granted. Signing in with Google is
     * the only step a listener takes, on a new phone or after a reinstall: automatic backups start on unless they were
     * turned off on this installation. Off the main thread; the caller has checked the account.
     */
    fun connect(context: Context, email: String) {
        saveConnection(context, email)
        schedule(context)
        BrinkGoogleSync.schedule(context)
    }

    internal fun saveConnection(context: Context, email: String) {
        val prefs = prefs(context)
        val saved = prefs.getString("account", null)
        check(saved == null || saved.equals(email, ignoreCase = true)) { "Drive is connected to another account" }
        check(prefs.commitChanges {
            putString("account", saved ?: email).remove("problem")
            if (!prefs.contains("automatic")) putBoolean("automatic", true)
        })
    }

    /** The caller holds [mutex]. Drive preferences are excluded from OS backup and transfer. */
    suspend fun backupCohort(context: Context): String? = withContext(Dispatchers.IO) {
        val settings = prefs(context)
        BrinkDriveClient.validCohort(settings.getString(COHORT_KEY, null)) ?: run {
            val newCohort = UUID.randomUUID().toString()
            newCohort.takeIf { settings.commitChanges { putString(COHORT_KEY, newCohort) } }
        }
    }

    fun authorization(email: String?) = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(BrinkDriveClient.SCOPE)))
        .apply { if (!email.isNullOrBlank()) setAccount(Account(email, "com.google")) }
        .build()
    suspend fun upload(context: Context, writer: BrinkDriveClient, includeAudio: Boolean,
        source: DriveBackupSource = DriveBackupSource.Manual, checkOwner: () -> Unit = {}): DriveBackup {
        // Read before the snapshot: a change racing it is captured but still triggers the next backup.
        val revision = withContext(Dispatchers.IO) { libraryRevision(context) }
        val audio = BrinkCloudAudio.references(context, writer, uploadNew = includeAudio)
        val prepared = BrinkBackupSnapshot.afterPendingWrites(context, audio, trimCatalog = true)
        val saved = try {
            checkOwner()
            writer.upload(prepared, source = source)
        } finally { withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { prepared.close() } }
        prefs(context).edit { putLong("lastBackup", System.currentTimeMillis()).putLong(REVISION_KEY, revision).remove("problem").remove(TOO_LARGE_AT_KEY) }
        return saved
    }

    fun schedule(context: Context) {
        val prefs = prefs(context)
        val manager = WorkManager.getInstance(context)
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED || !prefs.getBoolean("automatic", false) ||
            prefs.getString("account", null) == null) {
            manager.cancelUniqueWork(DAILY)
            manager.cancelUniqueWork(SOON)
            return
        }
        // The daily run is a safety net; changes are backed up about SOON_DELAY_MINUTES after they happen.
        val request = PeriodicWorkRequestBuilder<BrinkDriveBackupWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(1, TimeUnit.DAYS)
            .setConstraints(constraints(prefs)).build()
        manager.enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

class BrinkDriveBackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    /** A resource-backed problem is stored by name and read in the language in use on the backup screen. */
    private fun problem(notice: BrinkNotice?, text: String?): String = when {
        notice != null -> BrinkStoredText.encode(applicationContext, notice)
        text != null -> text
        else -> BrinkStoredText.encode(applicationContext, BrinkNotice.text(R.string.brink_ui2_drive_automatic_failed))
    }

    override suspend fun doWork(): Result = BrinkDriveBackup.mutex.withLock {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) return@withLock Result.success()
        val prefs = BrinkDriveBackup.prefs(applicationContext)
        val account = prefs.getString("account", null) ?: return@withLock Result.success()
        if (!prefs.getBoolean("automatic", false)) return@withLock Result.success()
        try {
            // Nothing changed since the last verified backup: no snapshot, no upload.
            if (prefs.getLong(BrinkDriveBackup.REVISION_KEY, Long.MIN_VALUE) ==
                withContext(Dispatchers.IO) { BrinkDriveBackup.libraryRevision(applicationContext) }) return@withLock Result.success()
            if (BrinkDriveBackup.backingOff(prefs.getLong(BrinkDriveBackup.TOO_LARGE_AT_KEY, 0), System.currentTimeMillis())) return@withLock Result.success()
            val authorization = Identity.getAuthorizationClient(applicationContext)
                .authorize(BrinkDriveBackup.authorization(account)).await()
            if (authorization.hasResolution() || authorization.accessToken == null) {
                prefs.edit { putString("problem", BrinkStoredText.encode(applicationContext, BrinkNotice.text(R.string.brink_ui2_drive_reconnect_automatic))) }
                return@withLock Result.failure()
            }
            val client = BrinkDriveClient(authorization.accessToken!!, BrinkDriveBackup.backupCohort(applicationContext))
            brinkCheck(client.accountEmail().equals(account, ignoreCase = true), R.string.brink_ui2_drive_reconnect_account)
            BrinkDriveBackup.upload(applicationContext, client, prefs.getBoolean("importedAudio", false),
                source = DriveBackupSource.Scheduled)
            Result.success()
        } catch (cancel: CancellationException) { throw cancel }
        catch (tooLarge: BrinkBackupJson.TooLarge) {
            prefs.edit { putLong(BrinkDriveBackup.TOO_LARGE_AT_KEY, System.currentTimeMillis())
                .putString("problem", problem(BrinkNotice.text(R.string.brink_ui2_drive_retry_tomorrow,
                    tooLarge.brinkNotice()?.parts?.singleOrNull() ?: tooLarge.message?.take(200).orEmpty()), null)) }
            Result.success()
        }
        catch (error: Exception) {
            prefs.edit { putString("problem", problem(error.brinkNotice(), error.message?.take(180))) }
            if (error is java.io.IOException || error is DriveFailure && (error.status == 429 || error.status >= 500)) Result.retry() else Result.failure()
        }
    }
}

/**
 * Kept apart from [BrinkDriveBackup] so app start and every storage commit (playback position checkpoints arrive every
 * few seconds, inside the storage lock) load and run nothing heavier than a timestamp check.
 */
internal object BrinkDriveBackupTrigger {
    @Volatile private var app: android.app.Application? = null
    private val lastRequest = AtomicLong(Long.MIN_VALUE)

    fun install(context: Context) { app = context.applicationContext as? android.app.Application }

    /** At most one request per window; changes in between are covered by the pending backup's snapshot. */
    internal fun shouldRequest(now: Long, last: Long): Boolean =
        last == Long.MIN_VALUE || now - last >= TimeUnit.MINUTES.toMillis(BrinkDriveBackup.SOON_DELAY_MINUTES)

    fun libraryChanged() {
        val context = app ?: return
        val now = SystemClock.elapsedRealtime()
        val last = lastRequest.get()
        if (!shouldRequest(now, last) || !lastRequest.compareAndSet(last, now)) return
        BrinkDriveBackup.requestSoonAsync(context)
    }
}

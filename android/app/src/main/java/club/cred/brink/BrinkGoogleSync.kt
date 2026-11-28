package club.cred.brink

import android.content.Context
import android.util.AtomicFile
import android.net.ConnectivityManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.identity.Identity
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class BrinkGoogleSyncPhase(@androidx.annotation.StringRes val label: Int) {
    Off(R.string.brink_sync_off),
    Checking(R.string.brink_sync_checking),
    Waiting(R.string.brink_sync_waiting),
    Wifi(R.string.brink_sync_wifi),
    Saved(R.string.brink_sync_saved),
    Restored(R.string.brink_sync_restored),
    NoBackup(R.string.brink_sync_no_backup),
    Reconnect(R.string.brink_sync_reconnect),
    Failed(R.string.brink_sync_failed),
}

internal object BrinkGoogleSync {
    private const val PERIODIC = "brink-google-sync-periodic"
    private const val SOON = "brink-google-sync-soon"
    private val changed = MutableStateFlow(0L)
    private val mutable = MutableStateFlow(BrinkGoogleSyncPhase.Off)
    val status = mutable.asStateFlow()

    fun checkOwner(context: Context, email: String, userId: String? = null) {
        val local = BrinkStorage.googleSyncState(context)
        check(local.email == null || local.email.equals(email, ignoreCase = true)) {
            "This library belongs to ${local.email}. Sign in with that Google account to protect it."
        }
        check(userId == null || local.owner == null || local.owner == userId) {
            "This Google identity does not own the local Brink library."
        }
    }

    private fun active(context: Context): Boolean {
        val email = BrinkGoogleAccounts.email(context)
        return email != null && email.equals(BrinkDriveBackup.prefs(context).getString("account", null), ignoreCase = true)
    }

    private fun constraints(context: Context): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (BrinkDriveBackup.prefs(context).getBoolean("wifiOnly", true)) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(true).build()

    fun refresh() { changed.update { it + 1 } }

    fun libraryChanged() {
        mutable.compareAndSet(BrinkGoogleSyncPhase.Saved, BrinkGoogleSyncPhase.Waiting)
        BrinkDriveBackupTrigger.libraryChanged()
    }

    fun checkOnSignIn(context: Context) {
        mutable.value = BrinkGoogleSyncPhase.Checking
        schedule(context)
    }

    fun schedule(context: Context) {
        val manager = WorkManager.getInstance(context)
        if (BrinkGoogleSyncClient.available && active(context)) {
            val task = PeriodicWorkRequestBuilder<BrinkGoogleSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints(context)).build()
            manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, task)
        } else {
            manager.cancelUniqueWork(PERIODIC)
            manager.cancelUniqueWork(SOON)
        }
        refresh()
    }

    fun syncSoon(context: Context) {
        if (!BrinkGoogleSyncClient.available || !active(context)) return
        val task = OneTimeWorkRequestBuilder<BrinkGoogleSyncWorker>().setConstraints(constraints(context)).build()
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP, task)
    }

    suspend fun observe(context: Context, model: BrinkViewModel) {
        val ready = model.state.map { it.loaded && !it.loadFailed && !it.playing }.distinctUntilChanged()
        combine(changed, ready) { _, canCheck -> canCheck }.collectLatest { canCheck ->
            if (!canCheck) return@collectLatest
            while (currentCoroutineContext().isActive) {
                attempt(context, model)
                BrinkLinkedLibrary.synchronize(context, model)
                delay(if (mutable.value == BrinkGoogleSyncPhase.Waiting) 15_000 else 120_000)
            }
        }
    }

    /** Serializes account changes, sync, manual backups and transactional restores. */
    suspend fun attempt(context: Context, model: BrinkViewModel? = null): Boolean = BrinkDriveBackup.mutex.withLock {
        if (!active(context)) {
            mutable.value = if (BrinkGoogleSyncClient.available && BrinkGoogleAccounts.email(context) != null)
                BrinkGoogleSyncPhase.Reconnect else BrinkGoogleSyncPhase.Off
            return@withLock false
        }
        if (model != null && !model.canCheckCloud) return@withLock false
        val account = checkNotNull(BrinkGoogleAccounts.email(context))
        try {
            val prefs = BrinkDriveBackup.prefs(context)
            if (model != null && prefs.getBoolean("wifiOnly", true) &&
                context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true) {
                mutable.value = BrinkGoogleSyncPhase.Wifi
                return@withLock false
            }
            val session = if (BrinkGoogleSyncClient.available) {
                withContext(Dispatchers.IO) { runCatching { BrinkGoogleSyncSessionStore.read(context) }.getOrNull() }
                    ?.takeIf { it.email.equals(account, ignoreCase = true) && it.expiresAt > Instant.now() }
            } else null
            if (session != null) acknowledgePending(context, session)
            val local = withContext(Dispatchers.IO) {
                checkOwner(context, account, session?.userId)
                BrinkStorage.googleSyncState(context)
            }
            if (session == null && (model == null || prefs.getBoolean("restoreChecked", false))) {
                if (BrinkGoogleSyncClient.available) mutable.value = BrinkGoogleSyncPhase.Reconnect
                return@withLock false
            }
            val head = session?.let { BrinkGoogleSyncClient.head(it) }
            check(session == null || head != null || local.baseline == null) {
                "The previously synced library could not be found. Your local copy was kept."
            }
            if (head?.id == local.baseline && local.owner != null && local.synced == local.revision) {
                mutable.value = BrinkGoogleSyncPhase.Saved
                return@withLock false
            }
            if (model == null && (local.owner == null || head?.id != local.baseline)) return@withLock false
            if (model != null && !model.canApplyCloud && (head?.id != local.baseline || local.owner == null)) {
                mutable.value = BrinkGoogleSyncPhase.Waiting
                return@withLock false
            }
            val authorization = Identity.getAuthorizationClient(context)
                .authorize(BrinkDriveBackup.authorization(account)).await()
            val token = authorization.accessToken
            if (token == null || authorization.hasResolution()) {
                mutable.value = BrinkGoogleSyncPhase.Reconnect
                return@withLock false
            }
            val drive = BrinkDriveClient(token, BrinkDriveBackup.backupCohort(context))
            check(drive.accountEmail().equals(account, ignoreCase = true)) { "Reconnect the selected Google account" }
            mutable.value = BrinkGoogleSyncPhase.Checking
            val remote = head ?: if (local.owner == null) drive.latestRecovery() else null
            if (remote != null && (local.owner == null || remote.id != local.baseline)) {
                val foreground = model ?: return@withLock false
                if (session == null && !foreground.canAutomaticallyRecover()) {
                    prefs.edit().putBoolean("restoreChecked", true).apply()
                    mutable.value = if (BrinkGoogleSyncClient.available) BrinkGoogleSyncPhase.Reconnect else BrinkGoogleSyncPhase.Off
                    return@withLock false
                }
                restore(context, foreground, drive, session, account, head, remote, local, prefs.getBoolean("importedAudio", false))
                prefs.edit().putBoolean("restoreChecked", true).apply()
                return@withLock false
            }
            if (session == null) {
                prefs.edit().putBoolean("restoreChecked", true).apply()
                mutable.value = if (BrinkGoogleSyncClient.available) BrinkGoogleSyncPhase.Reconnect else BrinkGoogleSyncPhase.NoBackup
                return@withLock false
            }
            if (local.owner == null) withContext(Dispatchers.IO) {
                BrinkStorage.saveGoogleSyncState(context, account, session.userId, null, -1)
            }
            // Do not seed an account from the starter catalog while the user is still signing in.
            if (local.baseline == null && withContext(Dispatchers.IO) {
                    !BrinkStorage.preferences(context, "brink-extras").getBoolean("onboardingComplete", false) &&
                        BrinkStorage.googleSyncState(context).revision == local.revision
                } && (model == null || model.canAutomaticallyRecover())) {
                mutable.value = BrinkGoogleSyncPhase.NoBackup
                return@withLock false
            }
            upload(context, drive, session, head, local.revision, prefs.getBoolean("importedAudio", false))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            mutable.value = if (error is BrinkGoogleSyncHttp && error.status == 401 || error is DriveFailure && error.status == 401)
                BrinkGoogleSyncPhase.Reconnect else BrinkGoogleSyncPhase.Failed
            error is BrinkGoogleSyncHttp && (error.status == 429 || error.status >= 500) ||
                error is DriveFailure && (error.status == 429 || error.status >= 500) ||
                error is IOException && error !is BrinkGoogleSyncHttp
        }
    }

    private suspend fun restore(
        context: Context, model: BrinkViewModel, drive: BrinkDriveClient, session: BrinkGoogleSyncSession?,
        email: String, head: DriveBackup?, remote: DriveBackup, local: BrinkStorage.GoogleSyncState, includeAudio: Boolean,
    ) {
        drive.downloadPrepared(context, remote).use { downloaded ->
            val clean = local.owner != null && local.revision == local.synced
            val useRemote = clean || local.owner == null && model.canAutomaticallyRecover()
            val preserveLinked = if (session == null || local.owner == null) false else try {
                BrinkGoogleSyncClient.linkedLibrary(session) != null
            } catch (error: BrinkGoogleSyncHttp) {
                if (error.status != 404) throw error
                false
            }
            val merged = if (useRemote && !preserveLinked) null else
                merge(context, drive, local.baseline, downloaded, includeAudio, preserveLinked)
            try {
                val prepared = merged ?: downloaded
                BrinkCloudAudio.download(context, drive, prepared)
                if (session != null && head != null) withContext(Dispatchers.IO) { saveBase(context, head, downloaded) }
                model.applyCloudVersion(prepared, local.revision) {
                    checkOwner(context, email, session?.userId)
                    BrinkStorage.saveGoogleSyncState(context, email, session?.userId, head?.id, -1,
                        acknowledgeCurrent = useRemote && head != null)
                }
                if (session != null && head != null) withContext(Dispatchers.IO) { keepBase(context, head.id) }
                mutable.value = BrinkGoogleSyncPhase.Restored
                if (session != null && ((!useRemote && merged != null) || head == null)) {
                    val revision = withContext(Dispatchers.IO) { BrinkStorage.googleSyncState(context).revision }
                    // A user edit may arrive as the UI is rebuilt. Leave it pending even if the
                    // reconstructed cloud document was already applied successfully.
                    val committedRevision = (local.revision + 1).coerceAtMost(revision)
                    publish(context, drive, session, head, committedRevision, prepared)
                }
            } finally { withContext(Dispatchers.IO + NonCancellable) { merged?.close() } }
        }
    }

    private suspend fun merge(
        context: Context, drive: BrinkDriveClient, baselineId: String?, remote: BrinkPreparedBackup, includeAudio: Boolean,
        preserveLinked: Boolean,
    ): BrinkPreparedBackup {
        val refs = BrinkCloudAudio.references(context, drive, uploadNew = includeAudio)
        return BrinkBackupSnapshot.afterPendingWrites(context, refs).use { local ->
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                val baseline = baselineId?.let { id ->
                    val file = baseFile(context, id).baseFile
                    check(file.isFile) { "The local sync baseline is missing. Your library has been kept." }
                    file.inputStream().use { BrinkPreparedBackup.fromInput(context, it, cloudAudio = true) { job.ensureActive() } }
                }
                baseline.use { BrinkCloudLibraryMerge.prepare(context, it, local, remote, includeAudio, preserveLinked) { job.ensureActive() } }
            }
        }
    }

    /** true asks WorkManager to retry after another phone advances the head. */
    private suspend fun upload(
        context: Context, drive: BrinkDriveClient, session: BrinkGoogleSyncSession, head: DriveBackup?, revision: Long, includeAudio: Boolean,
    ): Boolean {
        val refs = BrinkCloudAudio.references(context, drive, uploadNew = includeAudio)
        return BrinkBackupSnapshot.afterPendingWrites(context, refs).use { publish(context, drive, session, head, revision, it) }
    }

    private suspend fun publish(
        context: Context, drive: BrinkDriveClient, session: BrinkGoogleSyncSession, head: DriveBackup?, revision: Long,
        prepared: BrinkPreparedBackup,
    ): Boolean {
        val backup = drive.upload(prepared, sync = true)
        withContext(Dispatchers.IO) {
            saveBase(context, backup, prepared)
            writePending(context, session, backup.id, revision)
        }
        if (!BrinkGoogleSyncClient.publish(session, head, backup)) {
            withContext(Dispatchers.IO) {
                pendingFile(context).delete()
                baseFile(context, backup.id).delete()
            }
            mutable.value = BrinkGoogleSyncPhase.Waiting
            return true
        }
        withContext(Dispatchers.IO) { acknowledge(context, session, backup.id, revision) }
        BrinkDriveBackup.prefs(context).edit().putLong("lastBackup", System.currentTimeMillis()).remove("problem").apply()
        val current = withContext(Dispatchers.IO) { BrinkStorage.googleSyncState(context).revision }
        mutable.value = if (current == revision) BrinkGoogleSyncPhase.Saved else BrinkGoogleSyncPhase.Waiting
        drive.pruneSyncBackups(backup)
        return false
    }

    private fun pendingFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "google-sync-publication"))

    private fun writePending(context: Context, session: BrinkGoogleSyncSession, id: String, revision: Long) {
        val file = pendingFile(context)
        val output = file.startWrite()
        try {
            val pending = JSONObject().put("owner", session.userId).put("id", id).put("revision", revision)
            output.write(pending.toString().toByteArray())
            file.finishWrite(output)
        } catch (failure: Throwable) { file.failWrite(output); throw failure }
    }

    private suspend fun acknowledgePending(context: Context, session: BrinkGoogleSyncSession) {
        val pending = withContext(Dispatchers.IO) {
            val file = pendingFile(context)
            if (!file.baseFile.isFile) return@withContext null
            require(file.baseFile.length() <= 4096)
            JSONObject(file.readFully().toString(Charsets.UTF_8)).takeIf { it.getString("owner") == session.userId }
        } ?: return
        val id = pending.getString("id")
        if (BrinkGoogleSyncClient.wasPublished(session, id)) {
            withContext(Dispatchers.IO) { acknowledge(context, session, id, pending.getLong("revision")) }
        } else withContext(Dispatchers.IO) {
            pendingFile(context).delete()
            baseFile(context, id).delete()
        }
    }

    private fun acknowledge(context: Context, session: BrinkGoogleSyncSession, id: String, revision: Long) {
        val file = baseFile(context, id)
        check(file.baseFile.isFile) { "The synced library baseline is missing" }
        BrinkStorage.saveGoogleSyncState(context, session.email, session.userId, id, revision)
        pendingFile(context).delete()
        keepBase(context, id)
    }

    private fun keepBase(context: Context, id: String) {
        baseFile(context, id).baseFile.parentFile?.listFiles().orEmpty()
            .filter { it.name != id }.forEach { it.delete() }
    }

    private fun baseFile(context: Context, driveId: String): AtomicFile {
        require(driveId.matches(Regex("[A-Za-z0-9_-]{1,256}")))
        val directory = File(context.noBackupFilesDir, "google-sync-baselines")
        check(directory.isDirectory || directory.mkdirs()) { "There is no storage for a sync recovery point" }
        return AtomicFile(File(directory, driveId))
    }

    private fun saveBase(context: Context, backup: DriveBackup, prepared: BrinkPreparedBackup) {
        val file = baseFile(context, backup.id)
        val output = file.startWrite()
        try { prepared.copyTo(output); file.finishWrite(output) }
        catch (failure: Throwable) { file.failWrite(output); throw failure }
    }
}

class BrinkGoogleSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val retry = BrinkGoogleSync.attempt(applicationContext)
        BrinkLinkedLibrary.synchronize(applicationContext)
        return if (retry) Result.retry() else Result.success()
    }
}

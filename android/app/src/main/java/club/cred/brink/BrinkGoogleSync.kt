package club.cred.brink

import androidx.core.content.edit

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
import kotlinx.coroutines.launch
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

internal enum class BrinkSignInRecovery(@androidx.annotation.StringRes val label: Int) {
    Off(0),
    Checking(R.string.brink_sync_checking),
    Waiting(R.string.brink_sync_recovery_waiting),
    Restored(R.string.brink_sync_restored),
    Current(R.string.brink_sync_saved),
    NoBackup(R.string.brink_sync_no_backup),
    Review(R.string.brink_sync_recovery_review),
    PermissionNeeded(R.string.brink_sync_recovery_permission),
    Failed(R.string.brink_sync_recovery_failed);

    val pending: Boolean get() = this == Checking || this == Waiting
    val canRetry: Boolean get() = this == PermissionNeeded || this == Failed
}

internal object BrinkGoogleSync {
    private const val PERIODIC = "brink-google-sync-periodic"
    private const val SOON = "brink-google-sync-soon"
    private val changed = MutableStateFlow(0L)
    private val mutable = MutableStateFlow(BrinkGoogleSyncPhase.Off)
    val status = mutable.asStateFlow()
    private const val SIGN_IN_RECOVERY = "signInRecoveryAccount"
    private val recovery = MutableStateFlow(BrinkSignInRecovery.Off)
    val signInRecovery = recovery.asStateFlow()

    fun checkOwner(context: Context, email: String, userId: String? = null) {
        val local = BrinkStorage.googleSyncState(context)
        brinkCheck(local.email == null || local.email.equals(email, ignoreCase = true), R.string.brink_ui2_sync_library_owner, local.email.orEmpty())
        brinkCheck(userId == null || local.owner == null || local.owner == userId, R.string.brink_ui2_sync_identity_not_owner)
    }

    private fun active(context: Context): Boolean {
        val email = BrinkGoogleAccounts.email(context)
        return email != null && email.equals(BrinkDriveBackup.prefs(context).getString("account", null), ignoreCase = true)
    }

    private fun constraints(context: Context): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (BrinkDriveBackup.prefs(context).getBoolean("wifiOnly", true)) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(true).build()

    fun refresh() { changed.update { it + 1 } }

    private val requested = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Sync now asks for one sync even on a metered network: Wi-Fi only holds back automatic syncs, as it does backups. */
    fun syncNow() {
        requested.set(true)
        refresh()
    }

    /** The next foreground attempt was asked for by the listener. Reading it clears it. */
    internal fun takeRequest(): Boolean = requested.getAndSet(false)

    /**
     * What a foreground sync shows instead of syncing while Wi-Fi only holds it back, or null to go ahead. Without a
     * server session it offers sign-in, which is small, so the listener is never left waiting with no way forward. A
     * library already synced in this run stays shown as synced until something changes, and so does one with no edit
     * since its last sync ([nothingWaiting]): reopening the app on mobile data is not a change waiting for Wi-Fi.
     */
    internal fun heldBack(
        wifiOnly: Boolean, metered: Boolean, requested: Boolean, signedIn: Boolean, serverSync: Boolean,
        current: BrinkGoogleSyncPhase, nothingWaiting: Boolean = false,
    ): BrinkGoogleSyncPhase? = when {
        !wifiOnly || !metered || requested -> null
        serverSync && !signedIn -> BrinkGoogleSyncPhase.Reconnect
        current == BrinkGoogleSyncPhase.Saved || current == BrinkGoogleSyncPhase.Restored -> current
        nothingWaiting -> BrinkGoogleSyncPhase.Saved
        else -> BrinkGoogleSyncPhase.Wifi
    }

    /**
     * Each sync snapshots and uploads the whole library, which on a large library is tens of seconds of work on a
     * phone. While the listener keeps editing, wait for the edits to settle instead of repeating it every few seconds
     * under their scrolling. Sync now does not wait.
     */
    internal const val QUIET_MS = 30_000L
    @Volatile private var lastLibraryChange = Long.MIN_VALUE

    /** How long the foreground loop waits before its next attempt; 0 to go now. */
    internal fun settleDelay(now: Long, lastChange: Long, requested: Boolean): Long =
        if (requested || lastChange == Long.MIN_VALUE) 0L else (lastChange + QUIET_MS - now).coerceIn(0L, QUIET_MS)

    /** Wakes the foreground loop: an edit's item change goes out within seconds instead of at the next check. */
    private val edits = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    /** Edits within this window go out together. */
    private const val EDIT_BATCH_MS = 1_500L

    /** Waits up to [ms]; true when an edit ended the wait early. */
    private suspend fun awaitEdit(ms: Long): Boolean {
        val edited = kotlinx.coroutines.withTimeoutOrNull(ms) { edits.receive() } != null
        if (edited) delay(EDIT_BATCH_MS)
        return edited
    }

    // All owners run on Main. The shared socket holds only the application context.
    private var visible: BrinkViewModel? = null
    private val progressChanged = java.util.concurrent.atomic.AtomicBoolean()
    fun publishPlayback() {
        progressChanged.set(true)
        BrinkLiveChannel.edited()
    }

    internal fun liveToken(app: Context): String? {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED || !BrinkGoogleSyncClient.available) return null
        val email = BrinkGoogleAccounts.email(app)
        return BrinkGoogleSyncSessionStore.read(app)?.takeIf {
            email != null && it.email.equals(email, true) && it.expiresAt > Instant.now()
        }?.also {
            checkOwner(app, it.email, it.userId)
            val owner = BrinkStorage.preferences(app, "brink-linked-sync-owner").getString("account", null)
            check(owner == null || owner == it.userId)
        }?.token
    }

    suspend fun listen(context: Context) {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED || !BrinkGoogleSyncClient.available) return
        val app = context.applicationContext
        BrinkLiveChannel.hold(app, token = { liveToken(app) }) { joined ->
            val service = BrinkLinkedLibrary.service.get()
            val publish = progressChanged.getAndSet(false) || joined
            val current = if (publish) service?.flushLivePosition() else null
            val retry = BrinkLinkedLibrary.synchronize(app, visible, queueOnly = true, positionId = current)
            if (retry && publish) progressChanged.set(true)
            retry
        }
    }

    fun libraryChanged() {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) return
        edits.trySend(Unit)
        lastLibraryChange = android.os.SystemClock.elapsedRealtime()
        mutable.compareAndSet(BrinkGoogleSyncPhase.Saved, BrinkGoogleSyncPhase.Waiting)
        BrinkDriveBackupTrigger.libraryChanged()
    }

    fun beginSignInRecovery() { recovery.value = BrinkSignInRecovery.Checking }

    /** The caller holds the account lock. Persist the one check so a restart can resume it. */
    suspend fun checkOnSignIn(context: Context, email: String) {
        withContext(Dispatchers.IO) {
            brinkCheck(BrinkGoogleAccounts.email(context).equals(email, ignoreCase = true), R.string.brink_ui2_sync_account_changed)
            check(BrinkDriveBackup.prefs(context).commitChanges { putString(SIGN_IN_RECOVERY, email) })
        }
        refresh()
    }

    fun endSignInRecovery(phase: BrinkSignInRecovery) {
        recovery.value = phase
        refresh()
    }

    internal fun recoveryAccount(context: Context): String? = BrinkDriveBackup.prefs(context)
        .getString(SIGN_IN_RECOVERY, null)?.takeIf { it.equals(BrinkGoogleAccounts.email(context), ignoreCase = true) }

    internal fun recoveringOnSignIn(context: Context): Boolean = recovery.value.pending || recoveryAccount(context) != null

    fun schedule(context: Context) {
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork("brink-account-deltas")
        if (BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED && BrinkGoogleSyncClient.available && active(context)) {
            val task = PeriodicWorkRequestBuilder<BrinkGoogleSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints(context)).build()
            manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, task)
        } else {
            manager.cancelUniqueWork(PERIODIC)
            manager.cancelUniqueWork(SOON)
        }
        refresh()
    }

    /** Media hosts can pause or edit playback with no activity on screen. Only exchange item deltas. */
    fun playbackChanged(context: Context) {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED || !BrinkGoogleSyncClient.available ||
            BrinkGoogleAccounts.email(context) == null) return
        publishPlayback()
        val work = OneTimeWorkRequestBuilder<BrinkPlaybackSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(1, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("brink-playback-sync", ExistingWorkPolicy.KEEP, work)
    }

    fun syncSoon(context: Context) {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED || !BrinkGoogleSyncClient.available || !active(context)) return
        val task = OneTimeWorkRequestBuilder<BrinkGoogleSyncWorker>().setConstraints(constraints(context)).build()
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP, task)
    }

    /**
     * Item changes (a like, a follow, a position) are a few kilobytes, so they sync on any network and phones stay
     * current on mobile data. Wi-Fi only holds back the whole-library copies and backups, which are megabytes.
     */
    @Suppress("UNUSED_PARAMETER")
    internal fun deltaAllowed(wifiOnly: Boolean, metered: Boolean, explicitlyRequested: Boolean): Boolean = true

    suspend fun observe(context: Context, model: BrinkViewModel) = kotlinx.coroutines.coroutineScope {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) return@coroutineScope
        visible = model
        val live = launch { listen(context.applicationContext) }
        try { observeEdits(context, model) }
        finally {
            live.cancel()
            if (visible === model) visible = null
        }
    }

    private suspend fun observeEdits(context: Context, model: BrinkViewModel) {
        val ready = model.state.map { if (it.loaded && !it.loadFailed) it.playing else null }.distinctUntilChanged()
        combine(changed, ready) { _, playing -> playing }.collectLatest { playing ->
            if (playing == null) return@collectLatest
            if (playing) return@collectLatest
            connectSignedInAccount(context)
            while (currentCoroutineContext().isActive) {
                if (recoveringOnSignIn(context)) {
                    attempt(context, model)
                    if (recovery.value.pending) delay(1_000)
                    continue
                }
                val explicit = requested.get()
                val metered = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
                val wifiOnly = BrinkDriveBackup.prefs(context).getBoolean("wifiOnly", true)
                // Delta exchange is independent of snapshot freshness, Drive permission and the backup quiet timer.
                if (deltaAllowed(wifiOnly, metered, explicit)) BrinkLinkedLibrary.synchronize(context, model)
                val settle = settleDelay(android.os.SystemClock.elapsedRealtime(), lastLibraryChange, requested.get())
                // An edit during the settle wakes the loop so its item change is sent at once; the library copy still
                // waits for the edits to settle.
                if (settle > 0) { awaitEdit(settle); continue }
                attempt(context, model)
                edits.receive()
                delay(EDIT_BATCH_MS)
            }
        }
    }

    @Volatile private var connectionChecked = false

    /**
     * A listener signed in before sign-in connected Drive (every phone beta install) is connected here without another
     * step, when Google already granted Drive access to Brink. Nothing is asked: without that grant, the Library Backup
     * screen still offers Connect. Checked once per process.
     */
    private suspend fun connectSignedInAccount(context: Context) {
        if (connectionChecked) return
        connectionChecked = true
        val email = withContext(Dispatchers.IO) { BrinkGoogleAccounts.email(context) } ?: return
        if (withContext(Dispatchers.IO) { BrinkDriveBackup.prefs(context).getString("account", null) } != null) return
        try {
            val authorization = Identity.getAuthorizationClient(context).authorize(BrinkDriveBackup.authorization(email)).await()
            if (authorization.hasResolution() || authorization.accessToken.isNullOrBlank() ||
                BrinkDriveClient.SCOPE !in authorization.grantedScopes) return
            BrinkDriveBackup.mutex.withLock {
                withContext(Dispatchers.IO) {
                    if (!BrinkGoogleAccounts.email(context).equals(email, ignoreCase = true)) return@withContext
                    checkOwner(context, email)
                    BrinkDriveBackup.connect(context, email)
                }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { connectionChecked = false }
    }

    /** Serializes account changes, sync, manual backups and transactional restores. */
    suspend fun attempt(context: Context, model: BrinkViewModel? = null): Boolean = BrinkDriveBackup.mutex.withLock {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) return@withLock false
        val recoveryEmail = recoveryAccount(context)
        if (recoveryEmail != null && model != null && model.canCheckCloud) {
            if (!model.canApplyCloud) {
                recovery.value = BrinkSignInRecovery.Waiting
                return@withLock false
            }
            recovery.value = BrinkSignInRecovery.Checking
            val result = try { restoreOnSignIn(context, model, recoveryEmail) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { BrinkSignInRecovery.Failed }
            withContext(Dispatchers.IO + NonCancellable) {
                BrinkDriveBackup.prefs(context).commitChanges { remove(SIGN_IN_RECOVERY) }
            }
            recovery.value = result
            return@withLock false
        }
        if (recoveryEmail != null || recovery.value.pending) return@withLock false
        if (!active(context)) {
            mutable.value = if (BrinkGoogleSyncClient.available && BrinkGoogleAccounts.email(context) != null)
                BrinkGoogleSyncPhase.Reconnect else BrinkGoogleSyncPhase.Off
            return@withLock false
        }
        if (model != null && !model.canCheckCloud) return@withLock false
        val account = checkNotNull(BrinkGoogleAccounts.email(context))
        try {
            val prefs = BrinkDriveBackup.prefs(context)
            val session = if (BrinkGoogleSyncClient.available) {
                withContext(Dispatchers.IO) { runCatching { BrinkGoogleSyncSessionStore.read(context) }.getOrNull() }
                    ?.takeIf { it.email.equals(account, ignoreCase = true) && it.expiresAt > Instant.now() }
            } else null
            // The background worker's constraints already keep it to unmetered networks when Wi-Fi only is on.
            if (model != null) {
                val held = heldBack(
                    wifiOnly = prefs.getBoolean("wifiOnly", true),
                    metered = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true,
                    requested = takeRequest(), signedIn = session != null, serverSync = BrinkGoogleSyncClient.available,
                    current = mutable.value,
                    nothingWaiting = withContext(Dispatchers.IO) {
                        BrinkStorage.googleSyncState(context).let { it.owner != null && it.baseline != null && it.synced == it.revision }
                    },
                )
                if (held != null) {
                    mutable.value = held
                    return@withLock false
                }
            }
            if (session != null) acknowledgePending(context, session)
            val local = withContext(Dispatchers.IO) {
                checkOwner(context, account, session?.userId)
                BrinkStorage.googleSyncState(context)
            }
            if (session == null && (model == null || prefs.getBoolean("restoreChecked", false))) {
                if (BrinkGoogleSyncClient.available) mutable.value = BrinkGoogleSyncPhase.Reconnect
                return@withLock false
            }
            // A head missing for a library this phone synced means the account lost its pointer, not that the
            // library is gone (deleting the account revokes this session first). This phone's library is the newest
            // copy it knew of, so it is published again below instead of leaving sync failed.
            val head = session?.let { BrinkGoogleSyncClient.head(it) }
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
            brinkCheck(drive.accountEmail().equals(account, ignoreCase = true), R.string.brink_ui2_drive_reconnect_account)
            mutable.value = BrinkGoogleSyncPhase.Checking
            // With no account head yet, this phone's own newest Drive backup is an older copy of this same library:
            // merging with it would only bring back what was removed since and revert settings to that moment.
            val remote = head ?: if (local.owner == null) drive.latestRecovery()?.takeUnless { recovery ->
                recovery.cohort != null && recovery.cohort == BrinkDriveBackup.backupCohort(context)
            } else null
            if (remote != null && (local.owner == null || remote.id != local.baseline)) {
                val foreground = model ?: return@withLock false
                if (session == null && !foreground.canAutomaticallyRecover()) {
                    prefs.edit { putBoolean("restoreChecked", true) }
                    mutable.value = if (BrinkGoogleSyncClient.available) BrinkGoogleSyncPhase.Reconnect else BrinkGoogleSyncPhase.Off
                    return@withLock false
                }
                restore(context, foreground, drive, session, account, head, remote, local, prefs.getBoolean("importedAudio", false))
                prefs.edit { putBoolean("restoreChecked", true) }
                return@withLock false
            }
            if (session == null) {
                prefs.edit { putBoolean("restoreChecked", true) }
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

    private suspend fun restoreOnSignIn(context: Context, model: BrinkViewModel, account: String): BrinkSignInRecovery {
        val authorization = Identity.getAuthorizationClient(context)
            .authorize(BrinkDriveBackup.authorization(account)).await()
        val token = authorization.accessToken
        if (authorization.hasResolution() || token.isNullOrBlank()) return BrinkSignInRecovery.PermissionNeeded
        val drive = BrinkDriveClient(token, BrinkDriveBackup.backupCohort(context))
        brinkCheck(drive.accountEmail().equals(account, ignoreCase = true), R.string.brink_ui2_drive_reconnect_account)
        val session = if (BrinkGoogleSyncClient.available) withContext(Dispatchers.IO) {
            BrinkGoogleSyncSessionStore.read(context)
                ?.takeIf { it.email.equals(account, ignoreCase = true) && it.expiresAt > Instant.now() }
        } else null
        val local = withContext(Dispatchers.IO) {
            checkOwner(context, account, session?.userId)
            BrinkStorage.googleSyncState(context)
        }
        val head = session?.let { BrinkGoogleSyncClient.head(it) }
        if (head != null && head.id == local.baseline) return BrinkSignInRecovery.Current
        // The account lost its pointer to a library this phone synced: this phone holds the newest copy, and the next
        // sync publishes it again.
        if (session != null && head == null && local.baseline != null) return BrinkSignInRecovery.Current
        val latest = head ?: drive.latestRecovery() ?: return BrinkSignInRecovery.NoBackup
        val clean = head != null && local.baseline != null && local.revision == local.synced
        val automatically = clean || model.canAutomaticallyRecover(allowCompletedOnboarding = true)
        if (!automatically) {
            // This phone already has a library of its own, such as shows followed during onboarding after a reinstall.
            // Merge the account's library into it rather than asking the listener to choose one: nothing on either side
            // is dropped, the account's settings win, and the copy saved before the restore can still undo it.
            brinkCheck(model.canApplyCloud, R.string.brink_ui2_sync_restore_in_progress)
            restore(context, model, drive, session, account, head, latest, local,
                BrinkDriveBackup.prefs(context).getBoolean("importedAudio", false))
            return BrinkSignInRecovery.Restored
        }
        drive.downloadPrepared(context, latest).use { document ->
            BrinkCloudAudio.download(context, drive, document)
            // The revision fence also protects edits made while Drive downloads the backup.
            if (head != null) withContext(Dispatchers.IO) { saveBase(context, head, document) }
            model.applyCloudVersion(document, local.revision, saveRecovery = !clean, refillFeeds = head == null) {
                checkOwner(context, account, session?.userId)
                BrinkStorage.saveGoogleSyncState(context, account, session?.userId, head?.id, -1,
                    acknowledgeCurrent = head != null)
            }
            if (head != null) withContext(Dispatchers.IO) { keepBase(context, head.id) }
        }
        return BrinkSignInRecovery.Restored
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
            val preserveQueue = session != null && local.owner != null
            val merged = if (useRemote && !preserveLinked && !preserveQueue) null else
                merge(context, drive, local.baseline, downloaded, includeAudio, preserveLinked, preserveQueue)
            try {
                val prepared = merged ?: downloaded
                BrinkCloudAudio.download(context, drive, prepared)
                if (session != null && head != null) withContext(Dispatchers.IO) { saveBase(context, head, downloaded) }
                model.applyCloudVersion(prepared, local.revision, saveRecovery = local.baseline == null, refillFeeds = head == null) {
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
        preserveLinked: Boolean, preserveQueue: Boolean,
    ): BrinkPreparedBackup {
        val refs = BrinkCloudAudio.references(context, drive, uploadNew = includeAudio)
        return BrinkBackupSnapshot.afterPendingWrites(context, refs).use { local ->
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                val baseline = baselineId?.let { id ->
                    val file = baseFile(context, id).baseFile
                    brinkCheck(file.isFile, R.string.brink_ui2_sync_local_baseline_missing)
                    file.inputStream().use { BrinkPreparedBackup.fromInput(context, it, cloudAudio = true) { job.ensureActive() } }
                }
                baseline.use { BrinkCloudLibraryMerge.prepare(context, it, local, remote, includeAudio, preserveLinked, preserveQueue) { job.ensureActive() } }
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
        BrinkDriveBackup.prefs(context).edit { putLong("lastBackup", System.currentTimeMillis()).remove("problem") }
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
        brinkCheck(file.baseFile.isFile, R.string.brink_ui2_sync_baseline_missing)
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
        brinkCheck(directory.isDirectory || directory.mkdirs(), R.string.brink_ui2_sync_no_storage)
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
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) return Result.success()
        return if (BrinkGoogleSync.attempt(applicationContext)) Result.retry() else Result.success()
    }
}

class BrinkPlaybackSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        return if (BrinkLinkedLibrary.synchronize(applicationContext) && runAttemptCount < 3) Result.retry()
        else Result.success()
    }
}

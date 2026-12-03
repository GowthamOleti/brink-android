package club.cred.brink

import android.app.Application
import android.content.SharedPreferences
import androidx.activity.result.IntentSenderRequest
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import android.accounts.Account
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.util.concurrent.atomic.AtomicLong

internal enum class DriveAction { CONNECT, REFRESH, MORE_BACKUPS, BACKUP, RESTORE }
internal data class DriveState(
    val account: String? = null, val automatic: Boolean = false, val wifiOnly: Boolean = true,
    val includeAudio: Boolean = false, val lastBackup: Long = 0, val problem: String? = null, val message: String? = null,
    val busy: Boolean = false, val backups: List<DriveBackup> = emptyList(),
    val nextBackupPage: String? = null, val resolution: IntentSenderRequest? = null,
)

internal class BrinkDriveViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = BrinkDriveBackup.prefs(application)
    private val mutable = MutableStateFlow(DriveState())
    val state = mutable.asStateFlow()
    private data class Request(val action: DriveAction, val library: BrinkViewModel, val backup: DriveBackup?,
        val pageToken: String?, val account: String?, val signedIn: String?, val scopeRevision: Long)

    private var pending: Request? = null
    private val scopeRevision = AtomicLong()
    private val googlePrefs = BrinkGoogleAccounts.prefs(application)
    private val accountListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "email") scopeRevision.incrementAndGet()
    }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "account") scopeRevision.incrementAndGet()
        read()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
        googlePrefs.registerOnSharedPreferenceChangeListener(accountListener)
        read()
    }

    private fun read() {
        val account = prefs.getString("account", null)
        mutable.update {
            val same = it.account.equals(account, ignoreCase = true)
            it.copy(account = account, automatic = prefs.getBoolean("automatic", false),
                wifiOnly = prefs.getBoolean("wifiOnly", true), includeAudio = prefs.getBoolean("importedAudio", false), lastBackup = prefs.getLong("lastBackup", 0),
                problem = prefs.getString("problem", null),
                backups = if (same) it.backups else emptyList(),
                nextBackupPage = it.nextBackupPage.takeIf { same })
        }
    }

    fun automatic(enabled: Boolean) {
        prefs.edit().putBoolean("automatic", enabled).apply(); BrinkDriveBackup.schedule(getApplication())
    }
    fun wifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean("wifiOnly", enabled).apply()
        BrinkDriveBackup.schedule(getApplication())
        BrinkGoogleSync.schedule(getApplication())
    }
    fun importedAudio(enabled: Boolean) {
        val account = prefs.getString("account", null) ?: return
        if (!enabled) prefs.edit().putBoolean("importedAudio", false).apply()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                BrinkStorage.markGoogleSyncDirty(getApplication())
                if (enabled && prefs.getString("account", null) == account) {
                    check(prefs.edit().putBoolean("importedAudio", true).commit())
                }
            }
            BrinkGoogleSync.schedule(getApplication())
            BrinkGoogleSync.syncSoon(getApplication())
        }
    }

    fun authorize(action: DriveAction, model: BrinkViewModel, backup: DriveBackup? = null) {
        if (mutable.value.busy) return
        val pageToken = if (action == DriveAction.MORE_BACKUPS) mutable.value.nextBackupPage ?: return else null
        val request = Request(action, model, backup, pageToken, prefs.getString("account", null),
            BrinkGoogleAccounts.email(getApplication()), scopeRevision.get())
        pending = request
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val result = Identity.getAuthorizationClient(getApplication<Application>())
                    // A signed-in listener skips Drive's account picker; their Google account is preselected.
                    .authorize(BrinkDriveBackup.authorization(request.account ?: request.signedIn)).await()
                if (result.hasResolution()) {
                    val intent = result.pendingIntent ?: brinkFail(R.string.brink_ui2_drive_authorization_could_not_open)
                    mutable.update { it.copy(resolution = IntentSenderRequest.Builder(intent.intentSender).build()) }
                } else authorized(result)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }
    fun resolutionLaunched() { mutable.update { it.copy(resolution = null) } }
    fun cancelled() { pending = null; mutable.update { it.copy(busy = false, resolution = null, message = text(R.string.brink_ui2_drive_connection_cancelled)) } }
    fun authorizationResult(result: AuthorizationResult) {
        viewModelScope.launch {
            try { authorized(result) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }
    fun failed(error: Exception) {
        pending = null
        val sha1 = if (error is com.google.android.gms.common.api.ApiException &&
            error.statusCode == com.google.android.gms.common.api.CommonStatusCodes.DEVELOPER_ERROR)
            BrinkGoogleAccounts.signingSha1(getApplication()) else null
        mutable.update { it.copy(busy = false, resolution = null, message = BrinkGoogleAccounts.describeDrive(getApplication(), error, sha1)) }
    }
    private suspend fun authorized(result: AuthorizationResult) = BrinkDriveBackup.mutex.withLock {
        val request = pending ?: run { mutable.update { it.copy(busy = false) }; return@withLock }
        try {
            fun checkOwner() {
                brinkCheck(request.scopeRevision == scopeRevision.get() &&
                    request.account.equals(prefs.getString("account", null), ignoreCase = true) &&
                    request.signedIn.equals(BrinkGoogleAccounts.email(getApplication()), ignoreCase = true),
                    R.string.brink_ui2_drive_google_account_changed)
            }
            checkOwner()
            val token = result.accessToken ?: brinkFail(R.string.brink_ui2_drive_access_not_granted)
            val client = BrinkDriveClient(token)
            val email = client.accountEmail()
            checkOwner()
            withContext(Dispatchers.IO) { BrinkGoogleSync.checkOwner(getApplication(), email) }
            checkOwner()
            brinkCheck(request.account == null || request.account.equals(email, ignoreCase = true), R.string.brink_ui2_drive_reconnect_account)
            if (request.account == null) request.signedIn?.let { signedIn ->
                brinkCheck(signedIn.equals(email, ignoreCase = true), R.string.brink_ui2_drive_use_signed_in_account, signedIn)
            }
            when (request.action) {
                DriveAction.BACKUP -> {
                    val model = request.library
                    brinkCheck(model.state.value.loaded && !model.state.value.loadFailed && !model.state.value.restoring,
                        R.string.brink_ui2_drive_wait_for_library)
                    val writer = BrinkDriveClient(token, BrinkDriveBackup.backupCohort(getApplication()))
                    val saved = BrinkDriveBackup.upload(getApplication(), writer, prefs.getBoolean("importedAudio", false), ::checkOwner)
                    prefs.edit().putLong("lastBackup", System.currentTimeMillis()).remove("problem").apply()
                    val page = try { client.backups() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    mutable.update {
                        it.copy(message = text(R.string.brink_ui2_drive_library_saved),
                            backups = (listOf(saved) + (page?.backups ?: it.backups)).distinctBy(DriveBackup::id),
                            nextBackupPage = page?.nextPageToken)
                    }
                }
                DriveAction.RESTORE -> {
                    val backup = request.backup ?: brinkFail(R.string.brink_ui2_drive_select_backup)
                    brinkCheck(mutable.value.backups.any { it == backup }, R.string.brink_ui2_drive_backup_unavailable)
                    // The download revalidates this exact listing's size and checksum before staging.
                    val document = client.downloadPrepared(getApplication(), backup)
                    try {
                        BrinkCloudAudio.download(getApplication(), client, document)
                        checkOwner()
                        request.library.previewBackup(document, ::checkOwner)
                    }
                    catch (failure: Throwable) { withContext(Dispatchers.IO + NonCancellable) { document.close() }; throw failure }
                    mutable.update { it.copy(message = text(R.string.brink_ui2_drive_review_backup)) }
                }
                DriveAction.MORE_BACKUPS -> {
                    val page = client.backups(pageToken = request.pageToken)
                    checkOwner()
                    mutable.update { it.copy(backups = (it.backups + page.backups).distinctBy(DriveBackup::id),
                        nextBackupPage = page.nextPageToken.takeUnless { token -> token == request.pageToken }) }
                }
                DriveAction.CONNECT, DriveAction.REFRESH -> {
                    val page = client.backups()
                    checkOwner()
                    // Connecting only discovers recovery points. It never uploads an empty library.
                    if (request.account == null) {
                        withContext(Dispatchers.IO) { check(prefs.edit().putString("account", email).remove("problem").commit()) }
                        // Identity sign-in no longer grants Drive permissions. Schedule only
                        // after the explicit Drive connection and successful account check.
                        BrinkDriveBackup.schedule(getApplication())
                        BrinkGoogleSync.schedule(getApplication())
                    }
                    mutable.update { it.copy(backups = page.backups, nextBackupPage = page.nextPageToken,
                        message = text(if (page.backups.isEmpty() && page.nextPageToken == null) R.string.brink_ui2_drive_no_backup_yet else R.string.brink_ui2_drive_ready)) }
                }
            }
        } finally { pending = null; mutable.update { it.copy(busy = false) } }
    }

    fun disconnect() {
        val account = mutable.value.account ?: return
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                BrinkDriveBackup.mutex.withLock {
                    Identity.getAuthorizationClient(getApplication<Application>()).revokeAccess(RevokeAccessRequest.builder()
                        .setAccount(Account(account, "com.google")).setScopes(listOf(Scope(BrinkDriveClient.SCOPE))).build()).await()
                    prefs.edit().clear().apply()
                    BrinkDriveBackup.schedule(getApplication())
                    BrinkGoogleSync.schedule(getApplication())
                    mutable.value = DriveState(message = text(R.string.brink_ui2_drive_disconnected))
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }
    /** Status lines are short-lived and read in the language in use when they are set. */
    private fun text(@androidx.annotation.StringRes id: Int): String = getApplication<Application>().getString(id)

    override fun onCleared() {
        googlePrefs.unregisterOnSharedPreferenceChangeListener(accountListener)
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        super.onCleared()
    }
}

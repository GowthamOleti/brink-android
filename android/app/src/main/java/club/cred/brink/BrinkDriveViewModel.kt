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

internal enum class DriveAction { CONNECT, REFRESH, BACKUP, RESTORE }
internal data class DriveState(
    val account: String? = null, val automatic: Boolean = false, val wifiOnly: Boolean = true,
    val lastBackup: Long = 0, val problem: String? = null, val message: String? = null,
    val busy: Boolean = false, val backups: List<DriveBackup> = emptyList(),
    val resolution: IntentSenderRequest? = null,
)

internal class BrinkDriveViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = BrinkDriveBackup.prefs(application)
    private val mutable = MutableStateFlow(DriveState())
    val state = mutable.asStateFlow()
    private var pending: DriveAction? = null
    private var selected: DriveBackup? = null
    private var library: BrinkViewModel? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> read() }
    init { prefs.registerOnSharedPreferenceChangeListener(listener); read() }
    private fun read() { mutable.update { it.copy(account = prefs.getString("account", null), automatic = prefs.getBoolean("automatic", false),
        wifiOnly = prefs.getBoolean("wifiOnly", true), lastBackup = prefs.getLong("lastBackup", 0), problem = prefs.getString("problem", null)) } }
    fun automatic(enabled: Boolean) {
        prefs.edit().putBoolean("automatic", enabled).apply(); BrinkDriveBackup.schedule(getApplication())
    }
    fun wifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean("wifiOnly", enabled).apply(); BrinkDriveBackup.schedule(getApplication())
    }
    fun authorize(action: DriveAction, model: BrinkViewModel, backup: DriveBackup? = null) {
        if (mutable.value.busy) return
        library = model; selected = backup; pending = action
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val result = Identity.getAuthorizationClient(getApplication<Application>())
                    // A signed-in listener skips Drive's account picker; their Google account is preselected.
                    .authorize(BrinkDriveBackup.authorization(mutable.value.account ?: BrinkGoogleAccounts.email(getApplication()))).await()
                if (result.hasResolution()) {
                    val intent = result.pendingIntent ?: error("Google authorization could not open")
                    mutable.update { it.copy(resolution = IntentSenderRequest.Builder(intent.intentSender).build()) }
                } else authorized(result)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }
    fun resolutionLaunched() { mutable.update { it.copy(resolution = null) } }
    fun cancelled() { pending = null; selected = null; library = null; mutable.update { it.copy(busy = false, resolution = null, message = "Google Drive connection cancelled") } }
    fun authorizationResult(result: AuthorizationResult) {
        viewModelScope.launch {
            try { authorized(result) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }
    fun failed(error: Exception) {
        pending = null; selected = null; library = null
        val text = if (error is com.google.android.gms.common.api.ApiException) {
            "Google authorization failed (${error.statusCode}). Check the Android OAuth client, signing SHA-1, consent screen, and enabled Drive API."
        } else error.message?.take(220) ?: "Google Drive could not connect. Please retry."
        mutable.update { it.copy(busy = false, resolution = null, message = text) }
    }
    private suspend fun authorized(result: AuthorizationResult) = BrinkDriveBackup.mutex.withLock {
        val action = pending ?: run { mutable.update { it.copy(busy = false) }; return@withLock }
        try {
            val client = BrinkDriveClient(result.accessToken ?: error("Google Drive did not grant access. Please reconnect."))
            val email = client.accountEmail()
            val previous = mutable.value.account
            check(previous == null || previous.equals(email, ignoreCase = true)) { "Reconnect the selected Google account" }
            if (previous == null) BrinkGoogleAccounts.email(getApplication())?.let { signedIn ->
                check(signedIn.equals(email, ignoreCase = true)) { "Connect Google Drive with $signedIn, the account you signed in with" }
            }
            val backups = client.backups()
            // Connecting only discovers recovery points. It never overwrites them with an empty library.
            if (previous == null) prefs.edit().putString("account", email).remove("problem").apply()
            when (action) {
                DriveAction.BACKUP -> {
                    val model = library ?: error("Reopen Library Backup and retry")
                    check(!model.state.value.loadFailed && !model.state.value.restoring) { "Wait for your library to be ready before backing up" }
                    val prepared = BrinkBackupSnapshot.afterPendingWrites(getApplication())
                    try { client.upload(prepared) }
                    finally { withContext(Dispatchers.IO + NonCancellable) { prepared.close() } }
                    prefs.edit().putLong("lastBackup", System.currentTimeMillis()).remove("problem").apply()
                    mutable.update { it.copy(message = "Library saved to Google Drive", backups = client.backups()) }
                }
                DriveAction.RESTORE -> {
                    val backup = selected ?: error("Select a backup and retry")
                    check(backups.any { it.id == backup.id }) { "This backup is no longer available. Refresh and retry." }
                    val model = library ?: error("Reopen Library Backup and retry")
                    val document = client.downloadPrepared(getApplication(), backup)
                    try { model.previewBackup(document) }
                    catch (failure: Throwable) { withContext(Dispatchers.IO + NonCancellable) { document.close() }; throw failure }
                    mutable.update { it.copy(message = "Review the backup before replacing your library", backups = backups) }
                }
                else -> mutable.update { it.copy(backups = backups, message = if (backups.isEmpty()) "No Brink backup in this Google account yet" else "Google Drive is ready") }
            }
        } finally { pending = null; selected = null; library = null; mutable.update { it.copy(busy = false) } }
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
                    mutable.value = DriveState(message = "Google Drive disconnected. Your cloud backups and local library are kept.")
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }
    override fun onCleared() { prefs.unregisterOnSharedPreferenceChangeListener(listener); super.onCleared() }
}

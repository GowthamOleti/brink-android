@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.accounts.Account
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Profile data from the verified Google identity. Drive authorization is separate. The sync session is stored separately
 * and is issued only after the Brink Worker verifies a Google identity token.
 *
 * Builds without a Web OAuth client ID (every local debug and benchmark build today) sign in on the device instead:
 * Google's AuthorizationClient grants `openid email profile` to this app's Android OAuth client (package + signing
 * SHA-1) and Brink reads the profile from Google's userinfo endpoint. That identity is only used on this phone, to show
 * the account and preselect it for Drive. No sync session is created, so nothing server-side ever trusts it.
 */
internal data class BrinkGoogleAccount(val email: String, val name: String, val givenName: String, val photoUrl: String?) {
    val firstName: String get() = givenName.ifBlank { name.substringBefore(' ') }
}

internal class BrinkAccountFailure(override val notice: BrinkNotice) : Exception(), BrinkLocalizedFailure {
    constructor(@androidx.annotation.StringRes text: Int, vararg args: Any) : this(BrinkNotice.text(text, *args))
}

internal object BrinkGoogleAccounts {
    private val scopes = listOf(Scope("openid"), Scope("email"), Scope("profile"))
    private const val USERINFO = "https://www.googleapis.com/oauth2/v3/userinfo"
    internal val CANCELLED = R.string.brink_ui2_google_sign_in_cancelled
    internal val OFFLINE = R.string.brink_ui2_google_offline
    internal val NO_PLAY_SERVICES = R.string.brink_ui2_google_no_play_services
    /** Builds without the Worker's Web client ID sign in on the device; see [BrinkGoogleAccount]. */
    val deviceSignIn: Boolean get() = !BrinkGoogleSyncClient.available

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("brink-account", Context.MODE_PRIVATE)

    /** Always shows Google's account chooser, so a listener who signed out can pick another account. */
    fun deviceRequest(): AuthorizationRequest = AuthorizationRequest.builder().setRequestedScopes(scopes)
        .setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT).build()

    /** Reads the signed-in profile from Google with a short-lived access token that is never stored. */
    suspend fun profile(token: String): BrinkGoogleAccount = withContext(Dispatchers.IO) {
        val connection = URI(USERINFO).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000; connection.readTimeout = 20_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        try {
            if (connection.responseCode !in 200..299)
                throw BrinkAccountFailure(R.string.brink_ui2_google_profile_http, connection.responseCode)
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(); val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer); if (count < 0) break
                    if (output.size() + count > 64 * 1024) throw BrinkAccountFailure(R.string.brink_ui2_google_unexpected_profile)
                    output.write(buffer, 0, count)
                }
                parseProfile(output.toString("UTF-8"))
            }
        } finally { connection.disconnect() }
    }

    /** Problems Brink can name before Google's sheet opens; null when sign-in can start. */
    internal fun preflightProblem(playServices: Int, online: Boolean): BrinkNotice? = when (playServices) {
        ConnectionResult.SUCCESS -> if (online) null else BrinkNotice.text(OFFLINE)
        ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_INVALID -> BrinkNotice.text(NO_PLAY_SERVICES)
        ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED -> BrinkNotice.text(R.string.brink_ui2_google_update_play_services)
        ConnectionResult.SERVICE_DISABLED -> BrinkNotice.text(R.string.brink_ui2_google_enable_play_services)
        ConnectionResult.SERVICE_UPDATING -> BrinkNotice.text(R.string.brink_ui2_google_play_services_updating)
        else -> BrinkNotice.text(R.string.brink_ui2_google_play_services_not_ready, playServices)
    }

    fun preflight(context: Context) {
        val playServices = try { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) }
            catch (_: RuntimeException) { ConnectionResult.SERVICE_MISSING }
        preflightProblem(playServices, online(context))?.let { throw BrinkAccountFailure(it) }
    }

    /** Only a missing network is reported up front; captive or unvalidated networks still get to try. */
    private fun online(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = connectivity.activeNetwork ?: return false
        return connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != false
    }

    internal fun fingerprint(certificate: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(certificate).joinToString(":") { "%02X".format(it) }

    /** The installed build's signing SHA-1, which Google Cloud's Android OAuth client must list. */
    fun signingSha1(context: Context): String? = runCatching {
        val manager = context.packageManager
        val signers = if (Build.VERSION.SDK_INT >= 28) {
            manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        signers?.firstOrNull()?.toByteArray()?.let(::fingerprint)
    }.getOrNull()

    fun read(prefs: SharedPreferences): BrinkGoogleAccount? {
        val email = prefs.getString("email", null) ?: return null
        return runCatching { fromClaims(email, prefs.getString("name", null), prefs.getString("givenName", null), prefs.getString("photo", null)) }.getOrNull()
    }
    fun email(context: Context): String? = read(prefs(context))?.email

    internal fun fromClaims(email: String, displayName: String?, givenName: String?, photo: String?): BrinkGoogleAccount {
        val address = email.trim()
        val at = address.indexOf('@')
        if (address.length !in 3..254 || at <= 0 || at != address.lastIndexOf('@') || at == address.lastIndex || address.any { it.isWhitespace() })
            throw BrinkAccountFailure(R.string.brink_ui2_google_invalid_email)
        return BrinkGoogleAccount(address, clean(displayName), clean(givenName), photo?.trim()?.takeIf(::safePhoto))
    }
    /** Only Google-hosted HTTPS avatars are loaded; anything else falls back to the monogram. */
    internal fun safePhoto(url: String): Boolean = url.length <= 2048 && runCatching {
        val uri = URI(url)
        uri.scheme == "https" && uri.host?.let { it == "googleusercontent.com" || it.endsWith(".googleusercontent.com") } == true
    }.getOrDefault(false)
    private fun clean(value: String?) = value.orEmpty().filterNot { it.isISOControl() }.trim().take(60)

    /** Parses Google's OpenID userinfo document. Unverified addresses are refused. */
    internal fun parseProfile(body: String): BrinkGoogleAccount {
        val json = JSONObject(body)
        fun text(key: String) = if (json.isNull(key)) null else json.optString(key)
        if (json.has("email_verified") && !json.optBoolean("email_verified", false))
            throw BrinkAccountFailure(R.string.brink_ui2_google_verify_email)
        return fromClaims(text("email") ?: throw BrinkAccountFailure(R.string.brink_ui2_google_no_email),
            text("name"), text("given_name"), text("picture"))
    }

    /**
     * Reads profile claims from the exact ID token already accepted by the Brink Worker.
     * Never treat decoding as verification or use email as a server-side account identifier.
     */
    internal fun verifiedProfile(acceptedToken: String, credentialId: String): BrinkGoogleAccount {
        val segments = acceptedToken.split('.')
        if (acceptedToken.length > 16_384 || segments.size != 3 || segments.any { it.isBlank() })
            throw BrinkAccountFailure(R.string.brink_ui2_google_unexpected_profile)
        val json = try {
            JSONObject(Base64.decode(segments[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP).toString(Charsets.UTF_8))
        } catch (_: IllegalArgumentException) {
            throw BrinkAccountFailure(R.string.brink_ui2_google_unexpected_profile)
        } catch (_: org.json.JSONException) {
            throw BrinkAccountFailure(R.string.brink_ui2_google_unexpected_profile)
        }
        if (json.opt("email_verified") != true)
            throw BrinkAccountFailure(R.string.brink_ui2_google_verify_email)
        val account = parseProfile(json.toString())
        if (!account.email.equals(credentialId, ignoreCase = true))
            throw BrinkAccountFailure(R.string.brink_ui2_google_different_account)
        return account
    }

    /** Drive backups belong to one account; a different sign-in would split them silently. */
    internal fun checkDriveAccount(signedIn: String, drive: String?) {
        if (drive != null && !drive.equals(signedIn, ignoreCase = true))
            throw BrinkAccountFailure(R.string.brink_ui2_google_drive_account_mismatch, drive)
    }

    fun save(context: Context, account: BrinkGoogleAccount) {
        check(prefs(context).commitChanges { putString("email", account.email).putString("name", account.name)
            .putString("givenName", account.givenName).putString("photo", account.photoUrl) })
    }

    /**
     * Forgets the account on this phone, stops automatic backups and revokes Brink's Google grant.
     * The local library and the snapshots already in Drive are kept.
     */
    suspend fun signOut(context: Context, revoke: Boolean = true) {
        val email = email(context)
        val driveEmail = BrinkDriveBackup.prefs(context).getString("account", null)
        var sync: BrinkGoogleSyncSession? = null
        BrinkDriveBackup.mutex.withLock {
            withContext(Dispatchers.IO) {
                sync = runCatching { BrinkGoogleSyncSessionStore.read(context) }.getOrNull()
                BrinkGoogleSyncSessionStore.clear(context)
                // Per-key removal: clear() does not notify listeners before Android 11, which would leave
                // an open Library Backup screen showing the old Drive connection.
                listOf(prefs(context), BrinkDriveBackup.prefs(context)).forEach { prefs ->
                    prefs.commitChanges { prefs.all.keys.forEach(::remove) }
                }
            }
            BrinkGoogleSync.endSignInRecovery(BrinkSignInRecovery.Off)
            BrinkDriveBackup.schedule(context)
            BrinkGoogleSync.schedule(context)
        }
        if (revoke) sync?.let { session ->
            try { BrinkGoogleSyncClient.revoke(session) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* The local session has already been cleared. */ }
        }
        try {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* An unavailable credential provider does not undo local sign-out. */ }
        // On-device sign-in granted the identity scopes to the signed-in account; Drive may use the same or another one.
        listOfNotNull(email, driveEmail).distinctBy { it.lowercase() }.forEach { address ->
            try {
                Identity.getAuthorizationClient(context).revokeAccess(RevokeAccessRequest.builder().setAccount(Account(address, "com.google"))
                    .setScopes(scopes + Scope(BrinkDriveClient.SCOPE)).build()).await()
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* Offline: the local sign-out already happened; the grant expires or is revoked next time. */ }
        }
    }

    /**
     * Deletes the Brink account this Google sign-in created, then signs out here. The server revokes every session
     * for the account, so nothing is revoked twice. The library on this phone and the user's own Drive backups stay.
     */
    suspend fun deleteAccount(context: Context): BrinkAccountDeletionOutcome {
        // Builds without a Web client ID sign in on this phone only: Brink's servers hold nothing for the account.
        if (!BrinkGoogleSyncClient.available) {
            signOut(context)
            return BrinkAccountDeletionOutcome.Deleted
        }
        val email = email(context)
        val session = withContext(Dispatchers.IO) { runCatching { BrinkGoogleSyncSessionStore.read(context) }.getOrNull() }
            ?.takeIf { email != null && it.email.equals(email, ignoreCase = true) && it.expiresAt > java.time.Instant.now() }
        val outcome = if (session == null) BrinkAccountDeletionOutcome.SignInAgain else try {
            BrinkAccountDeletionPolicy.completed(BrinkGoogleSyncClient.deleteAccount(session))
        } catch (cancel: CancellationException) { throw cancel }
        catch (refused: BrinkGoogleSyncHttp) { BrinkAccountDeletionPolicy.failed(refused.status) }
        catch (_: Exception) { BrinkAccountDeletionPolicy.failed(null) }
        // A refused or missing session can't delete anything: signing out lets the next sign-in bring a fresh one.
        if (BrinkAccountDeletionPolicy.signsOut(outcome)) signOut(context, revoke = false)
        return outcome
    }

    private fun unregistered(context: Context, signingSha1: String?) =
        if (signingSha1 == null) context.getString(R.string.brink_ui2_google_unregistered_build_no_key, context.packageName)
        else context.getString(R.string.brink_ui2_google_unregistered_build, context.packageName, signingSha1)

    /** Google Play services failures shared by sign-in and Drive authorization; null for anything else. */
    private fun googleServices(context: Context, error: Exception, signingSha1: String?, drive: Boolean): String? = when {
        error is IOException && error !is BrinkGoogleSyncHttp ->
            context.getString(if (drive) R.string.brink_ui2_google_unreachable_drive else R.string.brink_ui2_google_unreachable_sign_in)
        error !is ApiException -> null
        error.statusCode == CommonStatusCodes.DEVELOPER_ERROR -> unregistered(context, signingSha1)
        error.statusCode == CommonStatusCodes.NETWORK_ERROR || error.statusCode == CommonStatusCodes.TIMEOUT ->
            context.getString(if (drive) R.string.brink_ui2_google_unreachable_drive else R.string.brink_ui2_google_unreachable_sign_in)
        error.statusCode == CommonStatusCodes.SIGN_IN_REQUIRED || error.statusCode == CommonStatusCodes.INVALID_ACCOUNT ->
            context.getString(if (drive) R.string.brink_ui2_google_add_account_drive else R.string.brink_ui2_google_add_account_sign_in)
        error.statusCode == CommonStatusCodes.API_NOT_CONNECTED || error.statusCode == ConnectionResult.SERVICE_MISSING ->
            context.getString(NO_PLAY_SERVICES)
        error.statusCode == ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED || error.statusCode == ConnectionResult.SERVICE_DISABLED ->
            preflightProblem(error.statusCode, online = true)?.resolve(context)
        else -> null
    }

    fun describe(context: Context, error: Exception, signingSha1: String? = null): String = when {
        error is BrinkAccountFailure -> error.notice.resolve(context)
        error is GetCredentialCancellationException -> context.getString(CANCELLED)
        error is NoCredentialException -> context.getString(R.string.brink_ui2_google_no_account)
        error is GetCredentialProviderConfigurationException || error is GetCredentialUnsupportedException -> context.getString(NO_PLAY_SERVICES)
        // 404: the Worker is reachable but its Google sign-in routes are not deployed yet.
        error is BrinkGoogleSyncHttp && (error.status == 503 || error.status == 404) ->
            context.getString(R.string.brink_ui2_google_sign_in_unavailable)
        error is BrinkGoogleSyncHttp && error.status == 401 ->
            context.getString(R.string.brink_ui2_google_sign_in_unverified)
        error is BrinkGoogleSyncHttp && error.status == 409 ->
            context.getString(R.string.brink_ui2_google_account_pending_deletion)
        error is BrinkGoogleSyncHttp -> context.getString(R.string.brink_ui2_google_sign_in_http, error.status)
        error is ApiException && error.statusCode == CommonStatusCodes.CANCELED -> context.getString(CANCELLED)
        else -> googleServices(context, error, signingSha1, drive = false)
            ?: if (error is ApiException) context.getString(R.string.brink_ui2_google_sign_in_failed_code, error.statusCode)
            else error.userMessage(context)?.take(200) ?: context.getString(R.string.brink_ui2_google_sign_in_failed)
    }

    /** Drive authorization and transfer failures, in the same words as sign-in where they share a cause. */
    fun describeDrive(context: Context, error: Exception, signingSha1: String? = null): String = when {
        error is ApiException && error.statusCode == CommonStatusCodes.CANCELED -> context.getString(R.string.brink_ui2_drive_connection_cancelled)
        else -> googleServices(context, error, signingSha1, drive = true)
            ?: if (error is ApiException) context.getString(R.string.brink_ui2_drive_authorization_failed_code, error.statusCode)
            else error.userMessage(context)?.take(220) ?: context.getString(R.string.brink_ui2_drive_connect_failed)
    }
}

/**
 * The completion event names the screen that initiated sign-in. The activity-level host launches [resolution]
 * for Google's account chooser and Drive permission.
 */
internal data class AccountState(
    val account: BrinkGoogleAccount? = null, val busy: Boolean = false, val message: String? = null,
    val requester: String? = null, val resolution: IntentSenderRequest? = null,
    val completed: Pair<String, BrinkGoogleAccount>? = null,
)

internal class BrinkAccountViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = BrinkGoogleAccounts.prefs(application)
    private val mutable = MutableStateFlow(AccountState(account = BrinkGoogleAccounts.read(prefs)))
    val state = mutable.asStateFlow()
    private var driveRecovery: BrinkGoogleAccount? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> mutable.update { it.copy(account = BrinkGoogleAccounts.read(prefs)) } }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    fun signIn(requester: String, activity: Context) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, message = null, requester = requester, resolution = null, completed = null) }
        viewModelScope.launch {
            try {
                BrinkGoogleAccounts.preflight(getApplication())
                if (BrinkGoogleAccounts.deviceSignIn) startDeviceSignIn() else verifiedSignIn(activity)
            } catch (cancel: GetCredentialCancellationException) { cancelled() }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }

    /** Opens Google's account chooser through [AccountState.resolution]. */
    private suspend fun startDeviceSignIn() {
        val result = Identity.getAuthorizationClient(getApplication<Application>()).authorize(BrinkGoogleAccounts.deviceRequest()).await()
        if (result.hasResolution()) {
            val intent = result.pendingIntent ?: throw BrinkAccountFailure(R.string.brink_ui2_google_sign_in_could_not_open)
            mutable.update { it.copy(resolution = IntentSenderRequest.Builder(intent.intentSender).build()) }
        } else finishDeviceSignIn(result)
    }

    fun resolutionLaunched() { mutable.update { it.copy(resolution = null) } }

    fun resolutionResult(resultCode: Int, data: Intent?) {
        val recovering = driveRecovery
        if (resultCode != Activity.RESULT_OK) {
            if (recovering != null) recoveryEnded(recovering, BrinkSignInRecovery.PermissionNeeded) else cancelled()
            return
        }
        mutable.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val result = Identity.getAuthorizationClient(getApplication<Application>()).getAuthorizationResultFromIntent(data)
                if (recovering != null) finishDriveRecovery(recovering, result) else finishDeviceSignIn(result)
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }

    private suspend fun finishDeviceSignIn(result: AuthorizationResult) {
        val token = result.accessToken ?: throw BrinkAccountFailure(R.string.brink_ui2_google_account_not_shared)
        val account = BrinkGoogleAccounts.profile(token)
        val app = getApplication<Application>()
        BrinkDriveBackup.mutex.withLock {
            withContext(Dispatchers.IO) {
                BrinkGoogleAccounts.checkDriveAccount(account.email, BrinkDriveBackup.prefs(app).getString("account", null))
                BrinkGoogleSync.checkOwner(app, account.email)
                BrinkGoogleAccounts.save(app, account)
            }
            if (BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) BrinkGoogleSync.beginSignInRecovery()
        }
        finishSignIn(account)
    }

    /** Worker-verified identity: issues the sync session that Google library sync needs. */
    private suspend fun verifiedSignIn(activity: Context) {
        val result = BrinkGoogleSyncClient.signIn(activity)
        val account = result.account
        val app = getApplication<Application>()
        val previous = try {
            BrinkDriveBackup.mutex.withLock {
                val replaced = withContext(Dispatchers.IO) {
                    val drive = BrinkDriveBackup.prefs(app)
                    BrinkGoogleAccounts.checkDriveAccount(account.email, drive.getString("account", null))
                    BrinkGoogleSync.checkOwner(app, account.email, result.session.userId)
                    val replaced = runCatching { BrinkGoogleSyncSessionStore.read(app) }.getOrNull()
                    BrinkGoogleSyncSessionStore.save(app, result.session)
                    try { BrinkGoogleAccounts.save(app, account) }
                    catch (error: Exception) {
                        if (replaced == null) BrinkGoogleSyncSessionStore.clear(app)
                        else BrinkGoogleSyncSessionStore.save(app, replaced)
                        throw error
                    }
                    replaced
                }
                if (BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) BrinkGoogleSync.beginSignInRecovery()
                replaced
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            revokeQuietly(result.session)
            throw error
        }
        BrinkLiveChannel.credentialsChanged()
        previous?.let { old -> viewModelScope.launch { revokeQuietly(old) } }
        BrinkGoogleSync.schedule(app)
        finishSignIn(account)
    }

    private suspend fun finishSignIn(account: BrinkGoogleAccount) {
        // Use an existing backup grant quietly. Account queue sync requires no Drive consent.
        if (BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) startDriveRecovery(account, allowConsentPrompt = false)
        else completed(account)
    }

    fun retryBackupCheck(requester: String) {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) return
        val account = mutable.value.account ?: return
        if (mutable.value.busy || BrinkGoogleSync.signInRecovery.value.pending) return
        mutable.update { it.copy(busy = true, message = null, requester = requester, completed = null) }
        BrinkGoogleSync.beginSignInRecovery()
        viewModelScope.launch {
            try { startDriveRecovery(account, allowConsentPrompt = true) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }

    private suspend fun startDriveRecovery(account: BrinkGoogleAccount, allowConsentPrompt: Boolean) {
        driveRecovery = account
        val result = Identity.getAuthorizationClient(getApplication<Application>())
            .authorize(BrinkDriveBackup.authorization(account.email)).await()
        if (result.hasResolution()) {
            if (!allowConsentPrompt) {
                recoveryEnded(account, BrinkSignInRecovery.PermissionNeeded)
                return
            }
            val intent = result.pendingIntent ?: brinkFail(R.string.brink_ui2_drive_permission_could_not_open)
            mutable.update { it.copy(resolution = IntentSenderRequest.Builder(intent.intentSender).build()) }
        } else finishDriveRecovery(account, result)
    }

    private suspend fun finishDriveRecovery(account: BrinkGoogleAccount, result: AuthorizationResult) {
        if (result.accessToken.isNullOrBlank() || BrinkDriveClient.SCOPE !in result.grantedScopes) {
            recoveryEnded(account, BrinkSignInRecovery.PermissionNeeded)
            return
        }
        BrinkDriveBackup.mutex.withLock {
            withContext(Dispatchers.IO) { BrinkDriveBackup.connect(getApplication(), account.email) }
            BrinkGoogleSync.checkOnSignIn(getApplication(), account.email)
        }
        driveRecovery = null
        completed(account)
    }

    private fun recoveryEnded(account: BrinkGoogleAccount, phase: BrinkSignInRecovery) {
        driveRecovery = null
        BrinkGoogleSync.endSignInRecovery(phase)
        completed(account)
    }

    private fun completed(account: BrinkGoogleAccount) = mutable.update {
        it.copy(account = account, busy = false, requester = null, resolution = null, completed = (it.requester ?: "") to account)
    }

    private fun cancelled() = mutable.update {
        it.copy(busy = false, requester = null, resolution = null, message = getApplication<Application>().getString(BrinkGoogleAccounts.CANCELLED))
    }

    fun failed(error: Exception) {
        driveRecovery?.let { account ->
            recoveryEnded(account, if (error is ApiException && error.statusCode == CommonStatusCodes.CANCELED)
                BrinkSignInRecovery.PermissionNeeded else BrinkSignInRecovery.Failed)
            return
        }
        val sha1 = if (error is ApiException && error.statusCode == CommonStatusCodes.DEVELOPER_ERROR)
            BrinkGoogleAccounts.signingSha1(getApplication()) else null
        mutable.update { it.copy(busy = false, requester = null, resolution = null, message = BrinkGoogleAccounts.describe(getApplication(), error, sha1)) }
    }

    private suspend fun revokeQuietly(session: BrinkGoogleSyncSession) {
        try { BrinkGoogleSyncClient.revoke(session) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* Best effort; the server session expires independently. */ }
    }

    fun consumeCompleted() { mutable.update { it.copy(completed = null) } }

    fun dismissMessage() { mutable.update { it.copy(message = null) } }

    fun deleteAccount() {
        if (mutable.value.busy || mutable.value.account == null) return
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val app = getApplication<Application>()
            try {
                val outcome = BrinkGoogleAccounts.deleteAccount(app)
                mutable.update {
                    it.copy(account = if (BrinkAccountDeletionPolicy.signsOut(outcome)) null else it.account,
                        message = app.getString(outcome.message))
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { mutable.update { it.copy(message = app.getString(BrinkAccountDeletionOutcome.Failed.message)) } }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }

    fun signOut() {
        if (mutable.value.busy || mutable.value.account == null) return
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                BrinkGoogleAccounts.signOut(getApplication())
                mutable.update { it.copy(account = null, message = getApplication<Application>().getString(R.string.brink_ui2_google_signed_out)) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { mutable.update { it.copy(message = BrinkGoogleAccounts.describe(getApplication(), error)) } }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }

    override fun onCleared() { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
}

/**
 * Starts Google sign-in. [requester] must be unique per screen. [onSignedIn] runs when the account is saved
 * and the backup check is queued or Drive access was declined.
 */
@Composable
internal fun rememberBrinkGoogleSignIn(requester: String, onSignedIn: (BrinkGoogleAccount) -> Unit = {}): () -> Unit {
    val accounts: BrinkAccountViewModel = viewModel()
    val state by accounts.state.collectAsStateWithLifecycle()
    val haptic = LocalBrinkHaptic.current
    val activity = LocalContext.current
    val latest by rememberUpdatedState(onSignedIn)
    LaunchedEffect(state.completed) {
        val (who, account) = state.completed ?: return@LaunchedEffect
        if (who != requester) return@LaunchedEffect
        accounts.consumeCompleted(); haptic(true); latest(account)
    }
    return remember(accounts, requester, activity) { { accounts.signIn(requester, activity) } }
}

/** Keeps Google's result receiver alive if the user leaves the screen that started sign-in. */
@Composable
internal fun BrinkGoogleAuthorizationHost() {
    val accounts: BrinkAccountViewModel = viewModel()
    val state by accounts.state.collectAsStateWithLifecycle()
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        accounts.resolutionResult(result.resultCode, result.data)
    }
    LaunchedEffect(state.resolution) {
        val request = state.resolution ?: return@LaunchedEffect
        accounts.resolutionLaunched()
        try { chooser.launch(request) } catch (error: Exception) { accounts.failed(error) }
    }
}

/** Google's branded button: standard "G" mark on a neutral outlined surface. */
@Composable
internal fun BrinkGoogleSignInButton(modifier: Modifier = Modifier, label: String = stringResource(R.string.brink_onboarding_google), enabled: Boolean = true,
    minHeight: Dp = 48.dp, shapes: ButtonShapes = ButtonDefaults.shapes(),
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(), onClick: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    OutlinedButton(onClick = { haptic(false); onClick() }, enabled = enabled, shapes = shapes, colors = colors,
        modifier = modifier.heightIn(min = minHeight)) {
        Image(painterResource(R.drawable.brink_google_g), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(BrinkSpacing.space150))
        Text(label, style = textStyle, textAlign = TextAlign.Center)
    }
}

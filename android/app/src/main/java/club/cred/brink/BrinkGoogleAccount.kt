@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.accounts.Account
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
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
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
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
 * The Google account a listener signed in with. Brink has no backend, so sign-in uses the same
 * on-device AuthorizationClient as Drive backup: Google grants `openid email profile` to this
 * app's Android OAuth client and Brink reads the profile straight from Google's userinfo endpoint.
 * No Web client ID, ID token or server is involved, and the access token is never stored.
 */
internal data class BrinkGoogleAccount(val email: String, val name: String, val givenName: String, val photoUrl: String?) {
    val firstName: String get() = givenName.ifBlank { name.substringBefore(' ') }
}

internal class BrinkAccountFailure(message: String) : Exception(message)

internal object BrinkGoogleAccounts {
    private val scopes = listOf(Scope("openid"), Scope("email"), Scope("profile"))
    private const val USERINFO = "https://www.googleapis.com/oauth2/v3/userinfo"

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("brink-account", Context.MODE_PRIVATE)

    fun read(prefs: SharedPreferences): BrinkGoogleAccount? {
        val email = prefs.getString("email", null) ?: return null
        return runCatching { fromClaims(email, prefs.getString("name", null), prefs.getString("givenName", null), prefs.getString("photo", null)) }.getOrNull()
    }
    fun email(context: Context): String? = read(prefs(context))?.email

    /** Always shows Google's account chooser, so a listener who signed out can pick another account. */
    fun request(): AuthorizationRequest = AuthorizationRequest.builder().setRequestedScopes(scopes)
        .setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT).build()

    internal fun fromClaims(email: String, displayName: String?, givenName: String?, photo: String?): BrinkGoogleAccount {
        val address = email.trim()
        val at = address.indexOf('@')
        if (address.length !in 3..254 || at <= 0 || at != address.lastIndexOf('@') || at == address.lastIndex || address.any { it.isWhitespace() })
            throw BrinkAccountFailure("Google did not share a valid account email")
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
            throw BrinkAccountFailure("Verify this Google account's email address, then sign in again.")
        return fromClaims(text("email") ?: throw BrinkAccountFailure("Google did not share this account's email"),
            text("name"), text("given_name"), text("picture"))
    }

    suspend fun profile(token: String): BrinkGoogleAccount = withContext(Dispatchers.IO) {
        val connection = URI(USERINFO).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000; connection.readTimeout = 20_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        try {
            if (connection.responseCode !in 200..299) throw BrinkAccountFailure("Google could not share your profile (HTTP ${connection.responseCode}). Please retry.")
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(); val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer); if (count < 0) break
                    if (output.size() + count > 64 * 1024) throw BrinkAccountFailure("Google returned an unexpected profile")
                    output.write(buffer, 0, count)
                }
                parseProfile(output.toString("UTF-8"))
            }
        } finally { connection.disconnect() }
    }

    /** Drive backups belong to one account; a different sign-in would split them silently. */
    internal fun checkDriveAccount(signedIn: String, drive: String?) {
        if (drive != null && !drive.equals(signedIn, ignoreCase = true))
            throw BrinkAccountFailure("Google Drive backups use $drive. Sign in with that account, or disconnect Google Drive in Library Backup first.")
    }

    fun save(context: Context, account: BrinkGoogleAccount) {
        prefs(context).edit().clear().putString("email", account.email).putString("name", account.name)
            .putString("givenName", account.givenName).putString("photo", account.photoUrl).commit()
    }

    /**
     * Forgets the account on this phone, stops automatic backups and revokes Brink's Google grant.
     * The local library and the snapshots already in Drive are kept.
     */
    suspend fun signOut(context: Context) {
        val email = email(context)
        BrinkDriveBackup.mutex.withLock {
            withContext(Dispatchers.IO) {
                // Per-key removal: clear() does not notify listeners before Android 11, which would leave
                // an open Library Backup screen showing the old Drive connection.
                listOf(prefs(context), BrinkDriveBackup.prefs(context)).forEach { prefs ->
                    prefs.edit().apply { prefs.all.keys.forEach(::remove) }.commit()
                }
            }
            BrinkDriveBackup.schedule(context)
        }
        if (email != null) try {
            Identity.getAuthorizationClient(context).revokeAccess(RevokeAccessRequest.builder().setAccount(Account(email, "com.google"))
                .setScopes(scopes + Scope(BrinkDriveClient.SCOPE)).build()).await()
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* Offline: the local sign-out already happened; the grant expires or is revoked next time. */ }
    }

    fun describe(error: Exception): String = when {
        error is BrinkAccountFailure -> error.message.orEmpty()
        error is ApiException && error.statusCode == CommonStatusCodes.DEVELOPER_ERROR ->
            "Google hasn't registered this build yet. Add an Android OAuth client for club.cred.brink with this build's signing SHA-1 in Google Cloud Console."
        error is ApiException && error.statusCode == CommonStatusCodes.NETWORK_ERROR || error is IOException ->
            "Connect to the internet, then try signing in again."
        error is ApiException -> "Google sign-in failed (${error.statusCode}). Update Google Play services and retry."
        else -> error.message?.take(200) ?: "Google sign-in could not finish. Please retry."
    }
}

/** [requester] identifies which screen started sign-in so only that screen launches Google's sheet and reacts. */
internal data class AccountState(
    val account: BrinkGoogleAccount? = null, val busy: Boolean = false, val message: String? = null,
    val requester: String? = null, val resolution: IntentSenderRequest? = null,
    val completed: Pair<String, BrinkGoogleAccount>? = null,
)

internal class BrinkAccountViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = BrinkGoogleAccounts.prefs(application)
    private val mutable = MutableStateFlow(AccountState(account = BrinkGoogleAccounts.read(prefs)))
    val state = mutable.asStateFlow()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> mutable.update { it.copy(account = BrinkGoogleAccounts.read(prefs)) } }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    fun signIn(requester: String) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, message = null, requester = requester, completed = null) }
        viewModelScope.launch {
            try {
                val result = Identity.getAuthorizationClient(getApplication<Application>()).authorize(BrinkGoogleAccounts.request()).await()
                if (result.hasResolution()) {
                    val intent = result.pendingIntent ?: throw BrinkAccountFailure("Google sign-in could not open. Please retry.")
                    mutable.update { it.copy(resolution = IntentSenderRequest.Builder(intent.intentSender).build()) }
                } else finish(result)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }
    fun resolutionLaunched() { mutable.update { it.copy(resolution = null) } }
    fun resolutionResult(resultCode: Int, data: Intent?) {
        // Dismissing the account chooser is a choice, not an error.
        if (resultCode != Activity.RESULT_OK) { mutable.update { it.copy(busy = false, requester = null, resolution = null) }; return }
        viewModelScope.launch {
            try { finish(Identity.getAuthorizationClient(getApplication<Application>()).getAuthorizationResultFromIntent(data)) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { failed(error) }
        }
    }
    private suspend fun finish(result: AuthorizationResult) {
        val token = result.accessToken ?: throw BrinkAccountFailure("Google didn't share your account. Please retry.")
        val account = BrinkGoogleAccounts.profile(token)
        BrinkGoogleAccounts.checkDriveAccount(account.email, BrinkDriveBackup.prefs(getApplication()).getString("account", null))
        withContext(Dispatchers.IO) { BrinkGoogleAccounts.save(getApplication(), account) }
        mutable.update { it.copy(account = account, busy = false, requester = null, completed = (it.requester ?: "") to account) }
    }
    fun consumeCompleted() { mutable.update { it.copy(completed = null) } }
    fun failed(error: Exception) {
        mutable.update { it.copy(busy = false, requester = null, resolution = null, message = BrinkGoogleAccounts.describe(error)) }
    }

    fun signOut() {
        if (mutable.value.busy || mutable.value.account == null) return
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                BrinkGoogleAccounts.signOut(getApplication())
                mutable.update { it.copy(account = null, message = "Signed out. Your library and Google Drive backups are kept.") }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { mutable.update { it.copy(message = BrinkGoogleAccounts.describe(error)) } }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }

    override fun onCleared() { prefs.unregisterOnSharedPreferenceChangeListener(listener); super.onCleared() }
}

/**
 * Returns a launcher for Google's account chooser. [requester] must be unique per screen;
 * [onSignedIn] runs once the profile is saved.
 */
@Composable
internal fun rememberBrinkGoogleSignIn(requester: String, onSignedIn: (BrinkGoogleAccount) -> Unit = {}): () -> Unit {
    val accounts: BrinkAccountViewModel = viewModel()
    val state by accounts.state.collectAsStateWithLifecycle()
    val haptic = LocalBrinkHaptic.current
    val latest by rememberUpdatedState(onSignedIn)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        accounts.resolutionResult(result.resultCode, result.data)
    }
    LaunchedEffect(state.resolution, state.requester) {
        val request = state.resolution ?: return@LaunchedEffect
        if (state.requester != requester) return@LaunchedEffect
        accounts.resolutionLaunched()
        try { launcher.launch(request) } catch (error: Exception) { accounts.failed(error) }
    }
    LaunchedEffect(state.completed) {
        val (who, account) = state.completed ?: return@LaunchedEffect
        if (who != requester) return@LaunchedEffect
        accounts.consumeCompleted(); haptic(true); latest(account)
    }
    return remember(accounts, requester) { { accounts.signIn(requester) } }
}

/** Google's branded button: standard "G" mark on a neutral outlined surface. */
@Composable
internal fun BrinkGoogleSignInButton(modifier: Modifier = Modifier, label: String = "Sign in with Google", enabled: Boolean = true,
    minHeight: Dp = 48.dp, onClick: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    OutlinedButton(onClick = { haptic(false); onClick() }, enabled = enabled, shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = minHeight)) {
        Image(painterResource(R.drawable.brink_google_g), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(label)
    }
}

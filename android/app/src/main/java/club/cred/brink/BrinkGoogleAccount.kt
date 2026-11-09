@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The Google account a listener signed in with. Brink has no backend: the ID token is read once
 * for the profile claims below and discarded. It is never stored or sent anywhere, so it must not be
 * treated as proof of identity. Drive access is a separate, Google-enforced grant (BrinkDriveBackup).
 */
internal data class BrinkGoogleAccount(val email: String, val name: String, val givenName: String, val photoUrl: String?) {
    val firstName: String get() = givenName.ifBlank { name.substringBefore(' ') }
}

internal class BrinkAccountFailure(message: String) : Exception(message)

internal object BrinkGoogleAccounts {
    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("brink-account", Context.MODE_PRIVATE)
    /** Builds without a Web OAuth client ID keep Drive's own account picker and hide Sign in with Google. */
    val available: Boolean get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    fun read(prefs: SharedPreferences): BrinkGoogleAccount? {
        val email = prefs.getString("email", null) ?: return null
        return runCatching { fromClaims(email, prefs.getString("name", null), prefs.getString("givenName", null), prefs.getString("photo", null)) }.getOrNull()
    }
    fun email(context: Context): String? = read(prefs(context))?.email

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

    /** Drive backups belong to one account; a different sign-in would split them silently. */
    internal fun checkDriveAccount(signedIn: String, drive: String?) {
        if (drive != null && !drive.equals(signedIn, ignoreCase = true))
            throw BrinkAccountFailure("Google Drive backups use $drive. Sign in with that account, or disconnect Google Drive in Library Backup first.")
    }

    /** Returns null when the listener dismisses the account sheet. */
    suspend fun signIn(context: Context): BrinkGoogleAccount? {
        if (!available) throw BrinkAccountFailure("Sign in with Google is not set up in this build.")
        val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credential = try { CredentialManager.create(context).getCredential(context, request).credential }
            catch (_: GetCredentialCancellationException) { return null }
        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
            throw BrinkAccountFailure("Google sign-in returned an unsupported account type.")
        val google = GoogleIdTokenCredential.createFrom(credential.data)
        val account = fromClaims(google.id, google.displayName, google.givenName, google.profilePictureUri?.toString())
        checkDriveAccount(account.email, BrinkDriveBackup.prefs(context).getString("account", null))
        return account
    }

    fun save(context: Context, account: BrinkGoogleAccount) {
        prefs(context).edit().clear().putString("email", account.email).putString("name", account.name)
            .putString("givenName", account.givenName).putString("photo", account.photoUrl).commit()
    }

    /** Forgets the account on this phone and stops automatic backups. Drive copies and the local library stay. */
    suspend fun signOut(context: Context) {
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
        // Lets the next sign-in offer the account sheet again instead of silently reusing this account.
        try { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) }
        catch (_: ClearCredentialException) { }
    }

    fun describe(error: Exception): String = when (error) {
        is BrinkAccountFailure -> error.message.orEmpty()
        is NoCredentialException -> "Add a Google account to this phone in Android Settings, then try again."
        is GoogleIdTokenParsingException -> "Google sign-in returned an unreadable account. Please retry."
        is GetCredentialException -> "Google sign-in could not finish. Update Google Play services and retry." +
            (error.message?.takeIf { it.isNotBlank() }?.let { " (${it.take(140)})" } ?: "")
        else -> error.message?.take(200) ?: "Google sign-in could not finish. Please retry."
    }
}

internal data class AccountState(
    val account: BrinkGoogleAccount? = null, val busy: Boolean = false, val message: String? = null,
    val available: Boolean = BrinkGoogleAccounts.available,
)

internal class BrinkAccountViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = BrinkGoogleAccounts.prefs(application)
    private val mutable = MutableStateFlow(AccountState(account = BrinkGoogleAccounts.read(prefs)))
    val state = mutable.asStateFlow()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> mutable.update { it.copy(account = BrinkGoogleAccounts.read(prefs)) } }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    /** Runs in the caller's UI scope: the account sheet needs the Activity, which must not outlive it here. */
    suspend fun signIn(context: Context): BrinkGoogleAccount? {
        if (mutable.value.busy) return null
        mutable.update { it.copy(busy = true, message = null) }
        try {
            val account = BrinkGoogleAccounts.signIn(context) ?: return null
            withContext(Dispatchers.IO) { BrinkGoogleAccounts.save(getApplication(), account) }
            mutable.update { it.copy(account = account) }
            return account
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { mutable.update { it.copy(message = BrinkGoogleAccounts.describe(error)) }; return null }
        finally { mutable.update { it.copy(busy = false) } }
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

/** Returns a launcher for the account sheet; [onSignedIn] runs after the account is saved. */
@Composable
internal fun rememberBrinkGoogleSignIn(onSignedIn: (BrinkGoogleAccount) -> Unit = {}): () -> Unit {
    val accounts: BrinkAccountViewModel = viewModel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalBrinkHaptic.current
    val latest by rememberUpdatedState(onSignedIn)
    return remember(accounts, context, scope) {
        { scope.launch { accounts.signIn(context)?.let { haptic(true); latest(it) } }; Unit }
    }
}

/** Google's branded button: standard "G" mark on a neutral outlined surface. */
@Composable
internal fun BrinkGoogleSignInButton(modifier: Modifier = Modifier, label: String = "Sign in with Google", enabled: Boolean = true, onClick: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    OutlinedButton(onClick = { haptic(false); onClick() }, enabled = enabled, shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 48.dp)) {
        Image(painterResource(R.drawable.brink_google_g), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(label)
    }
}

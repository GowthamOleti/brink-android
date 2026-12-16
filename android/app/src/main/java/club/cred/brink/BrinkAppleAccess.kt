package club.cred.brink

import androidx.core.net.toUri

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class BrinkAppleAccessState(
    val signedIn: Boolean = false,
    val active: Boolean? = null,
    val waitingForBrowser: Boolean = false,
    val cancellingSignIn: Boolean = false,
    val busy: Boolean = false,
    @StringRes val message: Int? = null,
    val libraryLinkId: String? = null,
    @StringRes val libraryMessage: Int? = null,
    val iphoneTransferAvailable: Boolean? = null,
    /** A sign-in just finished and the iPhone has sent a library: BrinkAppleImportAfterSignIn brings it in. */
    val importAfterSignIn: Boolean = false,
) {
    val allowsPlayPurchase: Boolean
        get() = !busy && !waitingForBrowser && active != true && (!signedIn || active == false)
}

internal class BrinkAppleAccessViewModel(
    application: Application,
    private val api: BrinkAppleAccessApi,
    private val vault: BrinkAppleAccessVault,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, BrinkAppleAccessApi(), BrinkAppleAccessVault(application))

    private val mutableState = MutableStateFlow(BrinkAppleAccessState())
    val state = mutableState.asStateFlow()
    private var session: BrinkAppleSession? = null
    private var pending: BrinkAppleSignIn? = null
    private var loadSession = true
    private var requestInFlight = false
    /** Set when a sign-in completes, until Brink knows whether the iPhone sent a library. */
    private var signedInJustNow = false
    private val sessionGeneration = AtomicLong()

    /** Make existing account controls available before a browser sign-in or entitlement refresh. */
    fun loadSavedSession() {
        if (loadSession) runRequest { }
    }

    fun refreshExistingLibraryLink() = runRequest { refreshLibraryLink() }

    fun signIn(openBrowser: (Uri) -> Unit) = runRequest {
        if (session != null || pending != null) return@runRequest
        val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val verifier = Base64.encodeToString(random,
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val challenge = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val result = withContext(Dispatchers.IO) { api.start(challenge) }
        val attempt = BrinkAppleSignIn(result.getString("id"), verifier, result.getLong("expiresAt"))
        require(attempt.expiresAt > System.currentTimeMillis())
        val authorize = verifiedBrinkAppleAuthorize(result.getString("authorize"), attempt.id)
        withContext(Dispatchers.IO) { vault.saveAttempt(attempt) }
        pending = attempt
        try {
            openBrowser(authorize)
            mutableState.value = mutableState.value.copy(waitingForBrowser = true, message = null)
        } catch (failure: Exception) {
            clearAttempt()
            throw failure
        }
    }

    fun refresh(showLibrary: Boolean = false, pendingSignInOnly: Boolean = false) = runRequest {
        val attempt = pending
        if (pendingSignInOnly && attempt == null) return@runRequest
        if (attempt != null) {
            if (attempt.expiresAt <= System.currentTimeMillis()) {
                clearAttempt()
                mutableState.value = mutableState.value.copy(waitingForBrowser = false, message = R.string.brink_apple_sign_in_retry)
                return@runRequest
            }
            val authorized = withContext(Dispatchers.IO) { api.complete(attempt) } ?: return@runRequest
            if (mutableState.value.cancellingSignIn) {
                // The user cancelled while the remote response was in flight. Never persist it.
                viewModelScope.launch(Dispatchers.IO) { runCatching { api.revoke(authorized) } }
                return@runRequest
            }
            // Once the result is accepted, stop showing a cancellable browser attempt.
            mutableState.value = mutableState.value.copy(waitingForBrowser = false)
            // Persist the session before removing the attempt. If the process stops between
            // these writes, hydration prefers the saved session instead of redeeming again.
            try {
                withContext(Dispatchers.IO) { vault.save(authorized) }
            } catch (failure: Exception) {
                mutableState.value = mutableState.value.copy(waitingForBrowser = true)
                throw failure
            }
            session = authorized
            pending = null
            signedInJustNow = true
            mutableState.value = mutableState.value.copy(signedIn = true, waitingForBrowser = false, message = null)
            withContext(Dispatchers.IO) { vault.clearAttempt() }
        }
        if (showLibrary) refreshLibraryLink()
        val current = session ?: return@runRequest
        if (current.expiresAt <= Instant.now()) {
            expireSession()
            return@runRequest
        }
        refreshAccess(current)
        val transfer = withContext(Dispatchers.IO) {
            try { api.hasIphoneTransfer(current) }
            catch (_: IOException) { null }
        }
        val (importNow, keepWaiting) = BrinkAppleImportPolicy.afterTransferCheck(signedInJustNow, transfer)
        signedInJustNow = keepWaiting
        mutableState.value = mutableState.value.copy(iphoneTransferAvailable = transfer,
            importAfterSignIn = mutableState.value.importAfterSignIn || importNow)
    }

    private suspend fun refreshAccess(current: BrinkAppleSession) {
        try {
            val active = withContext(Dispatchers.IO) { api.access(current) }
            mutableState.value = mutableState.value.copy(active = active, message = null)
            BrinkPlusAccess.reportApple(active)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is BrinkAppleAccessFailure && failure.status == 401) throw failure
            val confirmedActive = mutableState.value.active?.takeIf { it }
            mutableState.value = mutableState.value.copy(active = confirmedActive, message = R.string.brink_apple_access_unavailable)
        }
    }

    fun previewIphoneTransfer(model: BrinkViewModel) = readIphoneTransfer(model, automatic = false)

    /**
     * After a sign-in, the library the iPhone sent (Profile → Move to Android) is merged without asking. Each
     * library is brought in automatically once: signing out and in again must not re-add what was removed since.
     */
    fun importAfterSignIn(model: BrinkViewModel) {
        if (!mutableState.value.importAfterSignIn) return
        mutableState.value = mutableState.value.copy(importAfterSignIn = false)
        readIphoneTransfer(model, automatic = true)
    }

    private fun readIphoneTransfer(model: BrinkViewModel, automatic: Boolean) {
        val current = session ?: return
        val generation = sessionGeneration.get()
        val context = getApplication<Application>()
        val sessionChanged = context.getString(R.string.brink_apple_sign_in_expired)
        val checkOwner = {
            check(generation == sessionGeneration.get() && current.expiresAt > Instant.now()) { sessionChanged }
        }
        var digest: String? = null
        model.prepareIphoneBackup(checkOwner, automatic, recordImport = {
            digest?.let { BrinkAppleImportPolicy.recordImport(context, it) }
        }) { context, checkActive ->
            api.readIphoneTransfer(current,
                context.getString(R.string.brink_iphone_transfer_missing),
                context.getString(R.string.brink_iphone_transfer_unavailable),
                skip = { sha ->
                    digest = sha
                    vault.shouldSkipTransfer(automatic, sha)
                }) { input ->
                BrinkIphoneLibraryBackup.prepare(context, input, checkActive)
            }
        }
    }

    private suspend fun hydrate() {
        if (!loadSession) return
        val (savedSession, savedAttempt) = withContext(Dispatchers.IO) { vault.read() to vault.readAttempt() }
        session = savedSession
        pending = savedAttempt.takeIf { session == null }
        if (savedSession != null && savedAttempt != null) withContext(Dispatchers.IO) { vault.clearAttempt() }
        mutableState.value = mutableState.value.copy(signedIn = session != null, waitingForBrowser = pending != null)
        loadSession = false
        if (savedSession != null && savedSession.expiresAt <= Instant.now()) expireSession()
    }

    private suspend fun expireSession() {
        if (pending != null) clearAttempt()
        clearSession()
        mutableState.value = mutableState.value.copy(signedIn = false, active = null, waitingForBrowser = false,
            iphoneTransferAvailable = null, importAfterSignIn = false, message = R.string.brink_apple_sign_in_expired)
    }

    private suspend fun googleSession(): BrinkGoogleSyncSession? = withContext(Dispatchers.IO) {
        val context = getApplication<Application>()
        val email = BrinkGoogleAccounts.email(context) ?: return@withContext null
        BrinkGoogleSyncSessionStore.read(context)?.takeIf {
            it.email.equals(email, ignoreCase = true) && it.expiresAt > Instant.now()
        }
    }

    private suspend fun refreshLibraryLink() {
        val google = googleSession()
        if (google == null) {
            mutableState.value = mutableState.value.copy(libraryLinkId = null, libraryMessage = null)
            return
        }
        try {
            val link = BrinkGoogleSyncClient.linkedLibrary(google)
            if (googleSession()?.userId != google.userId) return
            mutableState.value = mutableState.value.copy(libraryLinkId = link, libraryMessage = null)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            // Do not show another Google account's stale link after account switches.
            mutableState.value = mutableState.value.copy(libraryLinkId = null, libraryMessage = R.string.brink_link_unavailable)
        }
    }

    fun linkLibrary() = runRequest {
        val apple = session?.takeIf { it.expiresAt > Instant.now() }
        val google = googleSession()
        if (apple == null || google == null) {
            mutableState.value = mutableState.value.copy(libraryMessage = R.string.brink_link_sign_in_both)
            return@runRequest
        }
        try {
            BrinkLinkedLibrary.invalidate()
            val link = BrinkGoogleSyncClient.linkApple(google, apple.accessToken)
            mutableState.value = mutableState.value.copy(libraryLinkId = link, libraryMessage = R.string.brink_link_open_iphone)
            BrinkGoogleSync.refresh()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: BrinkGoogleSyncHttp) {
            mutableState.value = mutableState.value.copy(libraryMessage = when (failure.status) {
                409 -> R.string.brink_link_already_linked
                401 -> R.string.brink_link_sign_in_both
                else -> R.string.brink_link_unavailable
            })
        }
    }

    fun unlinkLibrary(link: String) = runRequest {
        val google = googleSession() ?: return@runRequest
        try {
            BrinkLinkedLibrary.invalidate()
            val remaining = BrinkGoogleSyncClient.unlinkApple(google, link)
            mutableState.value = mutableState.value.copy(libraryLinkId = remaining, libraryMessage = null)
            BrinkGoogleSync.refresh()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            mutableState.value = mutableState.value.copy(libraryMessage = R.string.brink_link_unavailable)
        }
    }

    fun cancelSignIn() {
        val current = mutableState.value
        if (!current.waitingForBrowser || current.cancellingSignIn) return
        if (requestInFlight) {
            // Checking the browser callback must not drop a Cancel tap. The
            // active request discards any late session before releasing its guard.
            mutableState.value = current.copy(cancellingSignIn = true)
        } else runRequest {
            clearAttempt()
            mutableState.value = mutableState.value.copy(waitingForBrowser = false, message = null)
        }
    }

    private suspend fun clearAttempt() {
        withContext(Dispatchers.IO) { vault.clearAttempt() }
        pending = null
    }

    /**
     * Deletes the Brink account behind this Sign in with Apple session: the same account Brink on iPhone uses. The
     * server revokes its sessions everywhere, so this phone only forgets its copy afterwards.
     */
    fun deleteAccount() = runRequest {
        val current = session
        if (current == null || current.expiresAt <= Instant.now()) {
            if (current != null) expireSession()
            mutableState.value = mutableState.value.copy(message = BrinkAccountDeletionOutcome.SignInAgain.message)
            return@runRequest
        }
        val outcome = try {
            BrinkAccountDeletionPolicy.completed(withContext(Dispatchers.IO) { api.deleteAccount(current) })
        } catch (refused: BrinkAppleAccessFailure) { BrinkAccountDeletionPolicy.failed(refused.status) }
        catch (_: IOException) { BrinkAccountDeletionPolicy.failed(null) }
        if (!BrinkAccountDeletionPolicy.signsOut(outcome)) {
            mutableState.value = mutableState.value.copy(message = outcome.message)
            return@runRequest
        }
        clearAttempt()
        clearSession()
        mutableState.value = BrinkAppleAccessState(busy = true, message = outcome.message)
    }

    fun signOut() = runRequest {
        val previous = session
        clearAttempt()
        clearSession()
        mutableState.value = BrinkAppleAccessState(busy = true)
        if (previous != null) withContext(Dispatchers.IO) { runCatching { api.revoke(previous) } }
    }

    private suspend fun clearSession() {
        sessionGeneration.incrementAndGet()
        signedInJustNow = false
        withContext(Dispatchers.IO) { vault.clear() }
        session = null
        // Without an Apple session, iPhone Brink+ no longer unlocks this device.
        BrinkPlusAccess.reportApple(false)
    }

    private fun runRequest(action: suspend () -> Unit) {
        if (requestInFlight) return
        requestInFlight = true
        mutableState.value = mutableState.value.copy(busy = true)
        viewModelScope.launch {
            try {
                hydrate()
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val status = (failure as? BrinkAppleAccessFailure)?.status
                when (status) {
                    401 -> expireSession()
                    409, 410 -> {
                        clearAttempt()
                        mutableState.value = mutableState.value.copy(waitingForBrowser = false, message = R.string.brink_apple_sign_in_retry)
                    }
                    else -> {
                        val hint = if (session == null) R.string.brink_apple_sign_in_unavailable else R.string.brink_apple_access_unavailable
                        mutableState.value = mutableState.value.copy(message = hint)
                    }
                }
            } finally {
                try {
                    if (mutableState.value.cancellingSignIn) {
                        clearAttempt()
                        mutableState.value = mutableState.value.copy(waitingForBrowser = false, message = null)
                    }
                } finally {
                    requestInFlight = false
                    mutableState.value = mutableState.value.copy(busy = false, cancellingSignIn = false)
                }
            }
        }
    }
}

internal data class BrinkAppleSignIn(val id: String, val verifier: String, val expiresAt: Long) {
    fun encode() = JSONObject().put("id", id).put("verifier", verifier).put("expiresAt", expiresAt)

    companion object {
        fun decode(value: JSONObject) = BrinkAppleSignIn(value.getString("id"),
            value.getString("verifier"), value.getLong("expiresAt"))
    }
}
internal data class BrinkAppleSession(val accessToken: String, val expiresAt: Instant) {
    fun encode() = JSONObject().put("accessToken", accessToken).put("expiresAt", expiresAt.toString())

    companion object {
        fun decode(value: JSONObject): BrinkAppleSession {
            val token = value.getString("accessToken")
            require(Regex("brk_[A-Za-z0-9_-]{43}").matches(token))
            return BrinkAppleSession(token, Instant.parse(value.getString("expiresAt")))
        }
    }
}

internal class BrinkAppleAccessFailure(val status: Int) : Exception()

internal class BrinkAppleAccessApi(private val origin: String = "https://brink-sync.oletigowtham8803.workers.dev") {
    private val transferPath = "/v1/apple-library/transfer"

    fun hasIphoneTransfer(session: BrinkAppleSession): Boolean? {
        val connection = transferConnection(session, "HEAD")
        try {
            return when (connection.responseCode) {
                200 -> true
                404 -> false
                401 -> throw BrinkAppleAccessFailure(401)
                else -> null
            }
        } finally {
            connection.disconnect()
        }
    }

    fun readIphoneTransfer(
        session: BrinkAppleSession,
        missingMessage: String,
        failureMessage: String,
        skip: (sha256: String) -> Boolean = { false },
        prepare: (InputStream) -> BrinkIphoneLibraryBackup,
    ): BrinkIphoneLibraryBackup? {
        val connection = transferConnection(session, "GET")
        var staged: BrinkIphoneLibraryBackup? = null
        try {
            val status = connection.responseCode
            check(status == 200) { if (status == 404) missingMessage else failureMessage }
            val size = connection.contentLengthLong
            val expected = connection.getHeaderField("X-Brink-SHA256").orEmpty()
            check(size in 5..BrinkIphoneLibraryBackup.MAX_FILE_BYTES && Regex("[a-f0-9]{64}").matches(expected)) {
                failureMessage
            }
            if (skip(expected)) return null
            val sha256 = MessageDigest.getInstance("SHA-256")
            DigestInputStream(connection.inputStream, sha256).use { input ->
                staged = prepare(input)
                val actual = sha256.digest().joinToString("") { "%02x".format(it) }
                check(actual == expected) { failureMessage }
            }
            return checkNotNull(staged).also { staged = null }
        } finally {
            connection.disconnect()
            staged?.close()
        }
    }

    private fun transferConnection(session: BrinkAppleSession, method: String) =
        (URL(origin + transferPath).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Authorization", "Bearer ${session.accessToken}")
        }

    fun start(challenge: String): JSONObject = request("/v1/auth/android/apple/start",
        JSONObject().put("challenge", challenge).put("deviceID", UUID.randomUUID().toString())).second

    fun complete(attempt: BrinkAppleSignIn): BrinkAppleSession? {
        val (status, result) = request("/v1/auth/android/apple/complete",
            JSONObject().put("id", attempt.id).put("verifier", attempt.verifier))
        return if (status == 202) null else BrinkAppleSession.decode(result)
    }

    fun access(session: BrinkAppleSession): Boolean =
        request("/v1/entitlements", session = session).second.getBoolean("active")

    fun revoke(session: BrinkAppleSession) {
        request("/v1/auth/revoke", body = JSONObject(), session = session)
    }

    /** Deletes this Brink account and revokes all its sessions. True while the server is still removing its data. */
    fun deleteAccount(session: BrinkAppleSession): Boolean =
        request("/v1/account", session = session, method = "DELETE").second.optBoolean("deletionPending", false)

    private fun request(path: String, body: JSONObject? = null, session: BrinkAppleSession? = null,
        method: String? = null): Pair<Int, JSONObject> {
        val connection = (URL(origin + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            instanceFollowRedirects = false
            useCaches = false
            if (method != null) requestMethod = method
            setRequestProperty("Accept", "application/json")
            if (session != null) setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            if (body != null) {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = connection.responseCode
            if (status !in 200..299) throw BrinkAppleAccessFailure(status)
            val content = connection.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(2048)
                val text = StringBuilder()
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    check(text.length + count <= 16_384)
                    text.append(buffer, 0, count)
                }
                text.toString()
            }
            return status to if (content.isBlank()) JSONObject() else JSONObject(content)
        } finally {
            connection.disconnect()
        }
    }
}

internal class BrinkAppleAccessVault(private val context: Context, private val key: () -> SecretKey = ::brinkAppleVaultKey) {
    private val session = AtomicFile(File(context.noBackupFilesDir, "brink-apple-session"))
    private val attempt = AtomicFile(File(context.noBackupFilesDir, "brink-apple-sign-in"))
    /** Older installs stored the last imported SHA-256 here. */
    private val importedTransfer = AtomicFile(File(context.noBackupFilesDir, "brink-iphone-transfer-imported"))

    fun read() = read(session, BrinkAppleSession::decode)
    fun readAttempt() = read(attempt, BrinkAppleSignIn::decode)
    fun save(value: BrinkAppleSession) = save(session, value.encode())
    fun saveAttempt(value: BrinkAppleSignIn) = save(attempt, value.encode())
    fun clear() = session.delete()
    fun clearAttempt() = attempt.delete()
    fun shouldSkipTransfer(automatic: Boolean, sha256: String): Boolean = automatic &&
        (BrinkAppleImportPolicy.wasImported(context, sha256) || sha256 == legacyImportedTransfer())

    private fun legacyImportedTransfer(): String? = runCatching { String(importedTransfer.readFully(), Charsets.UTF_8) }.getOrNull()
    private fun <T> read(file: AtomicFile, decode: (JSONObject) -> T): T? {
        if (!file.baseFile.exists()) return null
        return try {
            val bytes = file.readFully()
            require(bytes.size in 29..4096)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            decode(JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)))
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    private fun save(file: AtomicFile, value: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(value.toString().toByteArray())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }
}

private fun brinkAppleVaultKey(): SecretKey {
    val alias = "brink-apple-session"
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        generateKey()
    }
}

/** When an Apple sign-in brings the iPhone library in by itself. */
internal object BrinkAppleImportPolicy {
    /** (import now, keep waiting): a sign-in waits through an offline check, and ends once the answer is known. */
    fun afterTransferCheck(signedInJustNow: Boolean, transfer: Boolean?): Pair<Boolean, Boolean> =
        (signedInJustNow && transfer == true) to (signedInJustNow && transfer == null)

    fun wasImported(context: Context, sha256: String): Boolean = BrinkStorage.read(context, "apple-transfer-import/$sha256") != null

    /** Called within the same transaction as the library merge. */
    fun recordImport(context: Context, sha256: String) = BrinkStorage.write(context, "apple-transfer-import/$sha256", "1")

    /** Merged without the dialog only while nothing plays (importing pauses it) and no other restore waits. */
    fun withoutAsking(automatic: Boolean, playing: Boolean?, restoreWaiting: Boolean): Boolean =
        automatic && playing == false && !restoreWaiting
}

internal fun verifiedBrinkAppleAuthorize(value: String, attemptId: String): Uri {
    require(Regex("brk_[A-Za-z0-9_-]{43}").matches(attemptId))
    val uri = value.toUri()
    require(uri.scheme == "https" && uri.encodedAuthority == "appleid.apple.com" &&
        uri.encodedPath == "/auth/authorize" && uri.fragment == null &&
        uri.getQueryParameters("state") == listOf(attemptId))
    return uri
}

internal fun Context.openBrinkAppleSignIn(uri: Uri) {
    startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
}

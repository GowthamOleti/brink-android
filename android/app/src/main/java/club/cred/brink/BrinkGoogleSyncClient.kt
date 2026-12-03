package club.cred.brink

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.KeyStore
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class BrinkGoogleSyncSession(val userId: String, val email: String, val token: String, val expiresAt: Instant)

internal data class BrinkVerifiedGoogleSignIn(val account: BrinkGoogleAccount, val session: BrinkGoogleSyncSession)

internal class BrinkGoogleSyncHttp(val status: Int) : IOException("Brink sync returned HTTP $status")

internal object BrinkGoogleSyncClient {
    private const val ORIGIN = "https://brink-sync.oletigowtham8803.workers.dev"
    val available: Boolean get() = BuildConfig.GOOGLE_SYNC_CLIENT_ID.isNotEmpty()

    suspend fun signIn(activity: Context): BrinkVerifiedGoogleSignIn {
        brinkCheck(available, R.string.brink_ui2_sync_unavailable_build)
        val nonce = request("POST", "/v1/auth/google/challenge").getString("nonce")
        val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_SYNC_CLIENT_ID)
            .setNonce(nonce).build()
        val credential = CredentialManager.create(activity).getCredential(activity,
            GetCredentialRequest.Builder().addCredentialOption(option).build()).credential
        brinkRequire(credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL,
            R.string.brink_ui2_sync_no_credential)
        val google = GoogleIdTokenCredential.createFrom(credential.data)

        val device = withContext(Dispatchers.IO) { BrinkGoogleSyncSessionStore.deviceId(activity) }
        val result = request("POST", "/v1/auth/google", body = JSONObject()
            .put("identityToken", google.idToken).put("nonce", nonce).put("deviceID", device))
        // This exact token has already passed signature/audience/issuer/expiry/nonce verification at Brink.
        val account = BrinkGoogleAccounts.verifiedProfile(google.idToken, google.id)
        val session = BrinkGoogleSyncSession(result.getString("userID"), account.email, result.getString("accessToken"),
            Instant.parse(result.getString("expiresAt")))
        return BrinkVerifiedGoogleSignIn(account, session)
    }

    suspend fun head(session: BrinkGoogleSyncSession): DriveBackup? =
        request("GET", "/v1/google-sync/head", session).optJSONObject("head")?.let(::parseHead)

    suspend fun publish(session: BrinkGoogleSyncSession, previous: DriveBackup?, backup: DriveBackup): Boolean {
        return try {
            val head = JSONObject().put("id", backup.id).put("createdAt", backup.createdAt)
                .put("bytes", backup.bytes).put("checksum", backup.checksum)
            val response = request("PUT", "/v1/google-sync/head", session,
                JSONObject().put("previous", previous?.id ?: JSONObject.NULL).put("head", head))
            parseHead(response.getJSONObject("head")).id == backup.id
        } catch (failure: BrinkGoogleSyncHttp) {
            if (failure.status != 409) throw failure
            false
        }
    }

    suspend fun wasPublished(session: BrinkGoogleSyncSession, id: String): Boolean {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,256}")))
        return request("GET", "/v1/google-sync/publication?id=$id", session).getBoolean("committed")
    }

    suspend fun linkedLibrary(session: BrinkGoogleSyncSession): String? =
        libraryId(request("GET", "/v1/linked-library/account", session))

    suspend fun linkApple(session: BrinkGoogleSyncSession, appleToken: String): String =
        checkNotNull(libraryId(request("POST", "/v1/linked-library/account", session,
            JSONObject().put("appleAccessToken", appleToken))))

    suspend fun unlinkApple(session: BrinkGoogleSyncSession, linkId: String): String? =
        libraryId(request("DELETE", "/v1/linked-library/account", session, linkId = linkId))

    suspend fun exchangeLibrary(session: BrinkGoogleSyncSession, linkId: String, body: JSONObject): JSONObject =
        request("POST", "/v1/linked-library/sync", session, body, linkId)

    suspend fun exchangeGoogleLibrary(session: BrinkGoogleSyncSession, body: JSONObject): JSONObject =
        request("POST", "/v1/sync", session, body)

    private fun libraryId(document: JSONObject): String? = if (document.isNull("linkID")) null else
        document.getString("linkID").also { require(UUID.fromString(it).toString() == it) }

    suspend fun revoke(session: BrinkGoogleSyncSession) { request("POST", "/v1/auth/revoke", session) }

    /** Deletes this Brink account and revokes all its sessions. True while the server is still removing its data. */
    suspend fun deleteAccount(session: BrinkGoogleSyncSession): Boolean =
        request("DELETE", "/v1/account", session).optBoolean("deletionPending", false)

    private fun parseHead(row: JSONObject): DriveBackup = BrinkDriveClient.metadata(JSONObject().put("name", BrinkDriveClient.SYNC_NAME)
        .put("id", row.getString("id")).put("createdTime", row.getString("createdAt"))
        .put("size", row.getLong("bytes")).put("md5Checksum", row.getString("checksum")))

    private suspend fun request(method: String, path: String, session: BrinkGoogleSyncSession? = null,
        body: JSONObject? = null, linkId: String? = null): JSONObject =
        cancellablePublisherRequest { register ->
            val connection = URI(ORIGIN + path).toURL().openConnection() as HttpURLConnection
            try {
                register(connection)
                connection.requestMethod = method
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("Accept", "application/json")
                session?.let { connection.setRequestProperty("Authorization", "Bearer ${it.token}") }
                linkId?.let { connection.setRequestProperty("X-Brink-Library-Link", it) }
                body?.toString()?.toByteArray(Charsets.UTF_8)?.let { bytes ->
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                if (connection.responseCode !in 200..299) throw BrinkGoogleSyncHttp(connection.responseCode)
                val response = ByteArrayOutputStream()
                connection.inputStream.use { BrinkBackupJson.copy(it, response, maxBytes = if (path in setOf("/v1/linked-library/sync", "/v1/sync")) 1024 * 1024 else 64 * 1024) }
                JSONObject(response.toString("UTF-8"))
            } finally { connection.disconnect() }
        }
}

/** One installation-local session, encrypted with a nonexportable Android Keystore key. */
internal object BrinkGoogleSyncSessionStore {
    private const val ALIAS = "brink-google-sync-session"
    private const val IV_BYTES = 12
    private val lock = Any()

    private fun file(context: Context) = AtomicFile(context.noBackupFilesDir.resolve("google-sync-session"))
    fun deviceId(context: Context): String = synchronized(lock) {
        val prefs = BrinkGoogleAccounts.prefs(context)
        prefs.getString("syncDevice", null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString("syncDevice", it).commit())
        }
    }

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun read(context: Context): BrinkGoogleSyncSession? = synchronized(lock) {
        val file = file(context)
        if (!file.baseFile.exists()) return@synchronized null
        val bytes = file.readFully()
        require(bytes.size in 29..8192)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, checkNotNull(key(false)), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        val json = JSONObject(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8))
        BrinkGoogleSyncSession(json.getString("userId"), json.getString("email"), json.getString("token"), Instant.parse(json.getString("expiresAt")))
    }

    fun save(context: Context, session: BrinkGoogleSyncSession) = synchronized(lock) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(key(true)))
        check(cipher.iv.size == IV_BYTES)
        val bytes = JSONObject().put("userId", session.userId).put("email", session.email)
            .put("token", session.token).put("expiresAt", session.expiresAt.toString()).toString().toByteArray()
        val file = file(context)
        val output = file.startWrite()
        try {
            output.write(cipher.iv)
            output.write(cipher.doFinal(bytes))
            file.finishWrite(output)
        } catch (failure: Throwable) {
            file.failWrite(output)
            throw failure
        }
    }

    fun clear(context: Context) = synchronized(lock) { file(context).delete() }
}

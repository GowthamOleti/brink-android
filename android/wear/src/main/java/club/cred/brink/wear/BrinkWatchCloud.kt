package club.cred.brink.wear

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import java.io.IOException
import club.cred.brink.BrinkLiveChannel
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object BrinkWatchCloud {
    private const val ORIGIN = "https://brink-sync.oletigowtham8803.workers.dev"
    private const val KEY = "brink-watch-library-session"
    private const val PERIODIC = "brink-watch-cloud-periodic"
    private const val SOON = "brink-watch-cloud-edits"
    private val mutex = Mutex()
    private val mutableStatus = MutableStateFlow(WatchCloudStatus.Off)
    val status = mutableStatus.asStateFlow()
    val available: Boolean get() = BuildConfig.GOOGLE_SYNC_CLIENT_ID.isNotBlank()

    private data class Session(val owner: String, val token: String, val expiresAt: Instant)
    private class Http(val status: Int) : IOException("Sync server returned HTTP $status")

    fun connected(context: Context) = available && preferences(context).contains("session")

    suspend fun signIn(activity: Context) {
        check(available)
        val device = withContext(Dispatchers.IO) { deviceID(activity) }
        val nonce = request("POST", "/v1/auth/google/challenge").getString("nonce")
        val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_SYNC_CLIENT_ID).setNonce(nonce).build()
        val credential = try {
            CredentialManager.create(activity).getCredential(activity,
                GetCredentialRequest.Builder().addCredentialOption(option).build()).credential
        } catch (missing: androidx.credentials.exceptions.NoCredentialException) {
            throw IllegalStateException(activity.getString(R.string.brink_watch_cloud_sign_in_error), missing)
        }
        require(credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
        val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
        val session = request("POST", "/v1/auth/google", body = JSONObject()
            .put("identityToken", token).put("nonce", nonce).put("deviceID", device))
        val owner = session.getString("userID")
        val bearer = session.getString("accessToken")
        require(owner.length in 1..200 && bearer.length in 1..256 && Instant.parse(session.getString("expiresAt")) > Instant.now())
        try {
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    check(BrinkWatchApplication.catalog(activity).bindAccount(owner)) {
                        "Sign in with the Google account already connected to this watch library."
                    }
                    save(activity, JSONObject().put("owner", owner).put("token", bearer).put("expiresAt", session.getString("expiresAt")))
                }
            }
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            runCatching { request("POST", "/v1/auth/revoke", bearer) }
            throw failure
        }
        mutableStatus.value = WatchCloudStatus.Waiting
        BrinkLiveChannel.credentialsChanged()
        install(activity)
        syncNow(activity)
    }

    fun install(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
    }

    var checkpoint: (() -> Unit)? = null

    internal fun liveToken(context: Context) = load(context)?.takeIf { it.expiresAt > Instant.now() }?.token

    suspend fun listen(context: Context) {
        val app = context.applicationContext
        BrinkLiveChannel.hold(app, token = { liveToken(app) }) { joined ->
            if (joined) {
                checkpoint?.invoke()
                (app as BrinkWatchApplication).checkpoints.launch {}.join()
            }
            sync(app)
        }
    }

    fun changed(context: Context) {
        if (!connected(context)) return
        val work = OneTimeWorkRequestBuilder<BrinkWatchCloudWorker>()
            .setInitialDelay(60, TimeUnit.SECONDS).setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP, work)
    }

    fun syncNow(context: Context) {
        if (!connected(context)) return
        BrinkLiveChannel.edited()
        val work = OneTimeWorkRequestBuilder<BrinkWatchCloudWorker>().setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, work)
    }

    suspend fun disconnect(context: Context) {
        val session = mutex.withLock {
            val saved = withContext(Dispatchers.IO) {
                val existing = runCatching { load(context) }.getOrNull()
                check(preferences(context).commitChanges { remove("session") }) { "Could not disconnect library sync." }
                existing
            }
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(PERIODIC)
                cancelUniqueWork(SOON)
            }
            mutableStatus.value = WatchCloudStatus.Off
            saved
        }
        BrinkLiveChannel.credentialsChanged()
        if (session != null) runCatching { request("POST", "/v1/auth/revoke", session.token) }
    }

    suspend fun sync(context: Context): Boolean = mutex.withLock {
        if (!connected(context)) return@withLock false
        mutableStatus.value = WatchCloudStatus.Syncing
        try {
            val session = withContext(Dispatchers.IO) { load(context) }
            if (session == null || session.expiresAt <= Instant.now()) {
                mutableStatus.value = WatchCloudStatus.Reconnect
                return@withLock false
            }
            val link = request("GET", "/v1/linked-library/account", session.token).optString("linkID").takeIf { value ->
                runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
            }
            val scope = link ?: "google:${session.owner}"
            val store = BrinkWatchApplication.catalog(context)
            val device = withContext(Dispatchers.IO) {
                check(store.bindAccount(session.owner))
                store.prepareScope(scope)
                deviceID(context)
            }
            repeat(8) {
                val batch = withContext(Dispatchers.IO) { store.batch() }
                val reply = request("POST", if (link == null) "/v1/sync" else "/v1/linked-library/sync", session.token,
                    JSONObject().put("deviceID", device).put("cursor", batch.cursor)
                        .put("mutations", batch.mutations).put("limit", 48), link)
                val pending = withContext(Dispatchers.IO) { store.apply(scope, batch, reply); store.pending() }
                if (!reply.getBoolean("hasMore") && !pending) {
                    mutableStatus.value = WatchCloudStatus.Synced
                    return@withLock false
                }
            }
            mutableStatus.value = WatchCloudStatus.Waiting
            true
        } catch (cancelled: CancellationException) {
            mutableStatus.value = WatchCloudStatus.Waiting
            throw cancelled
        } catch (error: Http) {
            mutableStatus.value = if (error.status == 401 || error.status == 403) WatchCloudStatus.Reconnect else WatchCloudStatus.Failed
            error.status == 409 || error.status == 429 || error.status >= 500
        } catch (_: IOException) {
            mutableStatus.value = WatchCloudStatus.Waiting
            true
        } catch (_: Exception) {
            mutableStatus.value = WatchCloudStatus.Failed
            false
        }
    }

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private suspend fun request(method: String, path: String, token: String? = null,
        body: JSONObject? = null, link: String? = null): JSONObject = withContext(Dispatchers.IO) {
        val connection = openWatchConnection(ORIGIN + path)
        try {
            connection.requestMethod = method
            connection.setRequestProperty("Accept", "application/json")
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            link?.let { connection.setRequestProperty("X-Brink-Library-Link", it) }
            body?.toString()?.toByteArray()?.let { bytes ->
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw Http(status)
            if (status == 204) JSONObject()
            else connection.inputStream.use { JSONObject(WatchBoundedInput(it, 1024 * 1024) {}.reader().readText()) }
        } finally { connection.disconnect() }
    }

    private fun preferences(context: Context) = context.getSharedPreferences("brink-watch-cloud", Context.MODE_PRIVATE)

    private fun deviceID(context: Context): String {
        val prefs = preferences(context)
        return prefs.getString("device", null) ?: UUID.randomUUID().toString().also {
            check(prefs.commitChanges { putString("device", it) })
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(KEY, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
    }

    private fun save(context: Context, document: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.iv + cipher.doFinal(document.toString().toByteArray())
        check(preferences(context).commitChanges { putString("session", Base64.encodeToString(encrypted, Base64.NO_WRAP)) })
    }

    private fun load(context: Context): Session? {
        val encoded = preferences(context).getString("session", null) ?: return null
        val row = runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            check(bytes.size in 29..1024)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            }
            JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        }.getOrNull() ?: return null
        return Session(row.getString("owner"), row.getString("token"), Instant.parse(row.getString("expiresAt")))
    }
}

internal enum class WatchCloudStatus { Off, Waiting, Syncing, Synced, Reconnect, Failed }

class BrinkWatchCloudWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = if (BrinkWatchCloud.sync(applicationContext)) Result.retry() else Result.success()
}

// Sign-in and disconnect must observe a failed durable write.
@android.annotation.SuppressLint("UseKtx")
private inline fun android.content.SharedPreferences.commitChanges(
    change: android.content.SharedPreferences.Editor.() -> Unit
): Boolean = edit().apply(change).commit()

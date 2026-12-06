package club.cred.brink

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.AtomicFile
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * New-episode push, on the same Brink notifications worker the iPhone app uses. The worker watches
 * the alerting shows' feeds every minute and sends a data message when one publishes. The message
 * only says which feed changed: this phone then refreshes that show through [BrinkShowUpdates.check],
 * so the alert, its buttons and its ledger are the ones the hourly on-device pass already uses and
 * neither path can alert twice. The hourly pass stays as the fallback for phones without Play
 * services, private feeds and a missed push.
 */

/** What a phone build supplies: its FCM registration token. Builds without Firebase have none. */
internal interface BrinkPushTransport {
    /** Null when this build or phone can't receive push (no Firebase configuration, no Play services). */
    suspend fun token(context: Context): String?
}

internal class BrinkPushHttp(val status: Int) : IOException("Brink notifications returned HTTP $status")

/**
 * This install's anonymous identity at the notifications worker: a random id and a random secret.
 * The worker keeps a hash of the secret on first use and requires it afterwards, so nobody else can
 * rewrite this phone's roster or token. Nothing in it names the listener.
 */
internal data class BrinkPushIdentity(val userId: String, val secret: String) {
    init {
        require(userId.matches(Regex("device-[0-9a-f]{32}")))
        require(secret.matches(Regex("[A-Za-z0-9_-]{32,128}")))
    }
    companion object {
        fun generate(random: SecureRandom = SecureRandom()): BrinkPushIdentity {
            val id = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            val secret = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
            return BrinkPushIdentity("device-$id", secret)
        }
    }
}

/** What the worker was last told, so an unchanged roster costs no request. */
internal data class BrinkPushState(val identity: BrinkPushIdentity, val synced: String = "", val syncedAt: Long = 0)

/** Kept out of backups and device transfers: a restored phone registers its own identity. */
internal object BrinkPushStateStore {
    private val lock = Any()
    private fun file(context: Context) = AtomicFile(context.noBackupFilesDir.resolve("push-alerts"))

    fun read(context: Context): BrinkPushState? = synchronized(lock) {
        val file = file(context)
        if (!file.baseFile.exists()) return@synchronized null
        // An unreadable record is replaced by a fresh identity; the worker's old rows age out.
        runCatching {
            val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
            BrinkPushState(BrinkPushIdentity(json.getString("userId"), json.getString("secret")),
                json.optString("synced"), json.optLong("syncedAt"))
        }.getOrNull()
    }

    fun write(context: Context, state: BrinkPushState) = synchronized(lock) {
        val file = file(context)
        val stream = file.startWrite()
        try {
            stream.write(JSONObject().put("userId", state.identity.userId).put("secret", state.identity.secret)
                .put("synced", state.synced).put("syncedAt", state.syncedAt).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (failure: Exception) { file.failWrite(stream); throw failure }
    }

    fun clear(context: Context) = synchronized(lock) { file(context).delete() }
}

internal object BrinkPushRoster {
    const val MAX_FEEDS = 2_000
    private const val RESYNC_MS = 7 * 86_400_000L

    /** The worker's feed identity (`Backend/notifications/src/feed-key.ts`): lowercase, https, no trailing slash. */
    fun feedKey(url: String): String {
        var out = url.trim().lowercase(Locale.ROOT)
        if (out.startsWith("http://")) out = "https://" + out.removePrefix("http://")
        return out.trimEnd('/')
    }

    /** Member and password feeds never leave the phone; the hourly on-device pass watches those. */
    fun feeds(urls: List<String>, hasCredential: (String) -> Boolean): List<String> =
        urls.asSequence().map(String::trim)
            .filter { it.length in 1..2_000 && BrinkLinkedPrivacy.canShareFeed(it) && !hasCredential(it) }
            .distinctBy(::feedKey).sortedBy(::feedKey).take(MAX_FEEDS).toList()

    fun fingerprint(token: String, alertsAllowed: Boolean, appVersion: String, feeds: List<String>): String =
        MessageDigest.getInstance("SHA-256").digest((listOf(token, alertsAllowed.toString(), appVersion) + feeds)
            .joinToString("\n").toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** Re-registers weekly even when nothing changed, so the worker sees the install is alive. */
    fun current(state: BrinkPushState?, fingerprint: String, now: Long): Boolean =
        state != null && state.synced == fingerprint && now - state.syncedAt in 0 until RESYNC_MS
}

internal object BrinkPushApi {
    const val ORIGIN = "https://brink-notifications.oletigowtham8803.workers.dev"

    fun register(identity: BrinkPushIdentity, token: String, alertsAllowed: Boolean, origin: String = ORIGIN) {
        post(origin, "/v1/devices/register", identity, JSONObject().put("userId", identity.userId).put("deviceToken", token)
            .put("platform", "android").put("bundleId", BuildConfig.APPLICATION_ID).put("appVersion", BuildConfig.VERSION_NAME)
            .put("locale", Locale.getDefault().toLanguageTag())
            .put("notificationsEnabled", alertsAllowed).put("releaseAlertsEnabled", true))
    }

    /** Replaces this phone's roster. Every feed sent is a followed show whose alerts are on. */
    fun syncFollows(identity: BrinkPushIdentity, feeds: List<String>, origin: String = ORIGIN) {
        post(origin, "/v1/follows/sync", identity, JSONObject().put("userId", identity.userId).put("follows",
            JSONArray().apply { feeds.forEach { put(JSONObject().put("feedURL", it).put("notificationsEnabled", true)) } }))
    }

    private fun post(origin: String, path: String, identity: BrinkPushIdentity, body: JSONObject) {
        val connection = URI(origin + path).toURL().openConnection() as HttpURLConnection
        try {
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Device ${identity.secret}")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            if (connection.responseCode !in 200..299) throw BrinkPushHttp(connection.responseCode)
        } finally { connection.disconnect() }
    }
}

internal object BrinkPushAlerts {
    private const val SYNC_WORK = "brink-push-roster"
    private const val RELEASE_WORK = "brink-push-release:"
    const val FEED = "feed"
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun install(context: Context) {
        if (brinkPushTransport == null) return
        val app = context.applicationContext
        if (listener != null) return
        val native = BrinkStorage.preferences(app, "brink-native")
        listener = SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
            // Bells live in the show preferences; follows and the background-refresh switch in brink-native.
            if (source !== native || key == null || key == "followed" || key == BrinkLibrarySettingsStore.KEY) requestSync(app)
        }.also {
            native.registerOnSharedPreferenceChangeListener(it)
            BrinkShowPreferencesStore(app).preferences.registerOnSharedPreferenceChangeListener(it)
        }
        requestSync(app)
    }

    /** Coalesces a burst of edits (an OPML import, a restore) into one roster upload. */
    fun requestSync(context: Context) {
        if (brinkPushTransport == null) return
        WorkManager.getInstance(context).enqueueUniqueWork(SYNC_WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<BrinkPushRosterWorker>().setInitialDelay(15, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES).build())
    }

    private data class Roster(val feeds: List<String>, val alertsAllowed: Boolean)

    private fun roster(context: Context): Roster? {
        if (BrinkStorage.restoring) return null
        // Background refresh off means no background feed checks at all, pushed ones included.
        val urls = if (!BrinkRefreshPolicy.backgroundAllowed(context)) emptyList() else
            BrinkShowUpdates.alertingShows(context).filter { BrinkCatalogStore.containsShow(context, it) }
                .map { BrinkCatalogStore.header(context, it).optString("feedUrl") }
        return Roster(BrinkPushRoster.feeds(urls) { BrinkFeedCredentials.has(context, it) }, BrinkShowUpdates.alertsAllowed(context))
    }

    suspend fun sync(context: Context, origin: String = BrinkPushApi.ORIGIN, now: Long = System.currentTimeMillis()): ListenableWorker.Result =
        withContext(Dispatchers.IO) {
            val transport = brinkPushTransport ?: return@withContext ListenableWorker.Result.success()
            val roster = BrinkPersistenceExecutor.submit { roster(context) }.get() ?: return@withContext ListenableWorker.Result.retry()
            val stored = BrinkPushStateStore.read(context)
            // A listener with no alerting shows has nothing to register; nothing about them reaches the worker.
            if (roster.feeds.isEmpty() && stored?.synced.isNullOrEmpty()) return@withContext ListenableWorker.Result.success()
            val token = transport.token(context) ?: return@withContext ListenableWorker.Result.success()
            val fingerprint = BrinkPushRoster.fingerprint(token, roster.alertsAllowed, BuildConfig.VERSION_NAME, roster.feeds)
            if (BrinkPushRoster.current(stored, fingerprint, now)) return@withContext ListenableWorker.Result.success()
            val identity = stored?.identity ?: BrinkPushIdentity.generate().also { BrinkPushStateStore.write(context, BrinkPushState(it)) }
            try {
                BrinkPushApi.register(identity, token, roster.alertsAllowed, origin)
                BrinkPushApi.syncFollows(identity, roster.feeds, origin)
                BrinkPushStateStore.write(context, BrinkPushState(identity, fingerprint, now))
                ListenableWorker.Result.success()
            } catch (failure: BrinkPushHttp) {
                when {
                    // The worker holds another secret for this id (a cleared or copied record): start over.
                    failure.status == 403 -> { BrinkPushStateStore.clear(context); ListenableWorker.Result.retry() }
                    failure.status == 429 || failure.status >= 500 -> ListenableWorker.Result.retry()
                    else -> ListenableWorker.Result.failure()
                }
            } catch (_: IOException) { ListenableWorker.Result.retry() }
        }

    /** A data message from the worker. Anything but a release for a plausible feed is ignored. */
    fun onMessage(context: Context, data: Map<String, String>) {
        if (data["route"] != "podcast.release") return
        val feed = data["feedURL"]?.trim().orEmpty()
        if (feed.length !in 1..2_000) return
        val request = OneTimeWorkRequestBuilder<BrinkPushReleaseWorker>().setInputData(workDataOf(FEED to feed))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
        // Expedited work on Android 11 and older runs as a foreground service with its own notification.
        if (Build.VERSION.SDK_INT >= 31) request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        // A second release for the same show waits for the first check, then finds what it left.
        WorkManager.getInstance(context).enqueueUniqueWork(RELEASE_WORK + BrinkFeedParser.stableId(BrinkPushRoster.feedKey(feed)),
            ExistingWorkPolicy.APPEND_OR_REPLACE, request.build())
    }

    /** The followed, alerting show a pushed feed names, if this phone still has one. */
    internal fun showFor(context: Context, feed: String): String? {
        val key = BrinkPushRoster.feedKey(feed)
        return BrinkShowUpdates.alertingShows(context).firstOrNull { id -> BrinkCatalogStore.containsShow(context, id) &&
            BrinkPushRoster.feedKey(BrinkCatalogStore.header(context, id).optString("feedUrl")) == key }
    }

    suspend fun deliver(context: Context, feed: String, attempt: Int): ListenableWorker.Result = withContext(Dispatchers.IO) {
        if (!BrinkRefreshPolicy.backgroundAllowed(context)) return@withContext ListenableWorker.Result.success()
        val id = BrinkPersistenceExecutor.submit { if (BrinkStorage.restoring) null else showFor(context, feed) }.get()
        if (id == null) {
            // The worker's roster is ahead of this phone (an unfollow or a bell turned off): correct it.
            requestSync(context)
            return@withContext ListenableWorker.Result.success()
        }
        val posted = try {
            BrinkShowUpdates.check(context, BrinkRepository(context), id, BrinkStorage.restoreEpoch())
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        // The publisher's CDN can still serve the old feed for a moment after the worker saw the new one.
        // After two more tries the hourly pass picks it up.
        if (!posted && attempt < 2) ListenableWorker.Result.retry() else ListenableWorker.Result.success()
    }
}

class BrinkPushRosterWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result =
        if (runAttemptCount > 6) Result.failure() else BrinkPushAlerts.sync(applicationContext)
}

class BrinkPushReleaseWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val feed = inputData.getString(BrinkPushAlerts.FEED) ?: return Result.success()
        return BrinkPushAlerts.deliver(applicationContext, feed, runAttemptCount)
    }
}

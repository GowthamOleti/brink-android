package club.cred.brink

import android.content.Context
import android.net.Uri
import androidx.work.*
import club.cred.brink.thirdparty.glasscast.AdPrints
import kotlinx.coroutines.*
import java.security.MessageDigest

internal object BrinkAdPrints {
    @Volatile private var store: AdPrints? = null

    suspend fun get(context: Context): AdPrints = store ?: withContext(Dispatchers.IO) {
        synchronized(this@BrinkAdPrints) {
            store ?: AdPrints(context.applicationContext).also { store = it }
        }
    }

    fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

    // The episode alone cannot distinguish two downloads with different inserted audio.
    fun key(copy: OfflineDownload) = hash("${copy.downloadId}/${copy.bytes}/${copy.episodeId}")

    fun spans(record: AdPrints.Record?, duration: Long): List<BrinkAdSpan> {
        if (record == null || duration <= 0 || record.durationMs <= 0 ||
            kotlin.math.abs(record.durationMs - duration) > 3_000) return emptyList()
        return record.ads.filter { it.first >= 0 && it.last > it.first && it.last < duration }
            .map { BrinkAdSpan(it.first, it.last) }
    }
}

class BrinkAdPrintWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        if (!enabled(app)) return@withContext Result.success()
        val store = BrinkAdPrints.get(app)
        val downloads = BrinkDownloads(app)
        val epoch = BrinkStorage.restoreEpoch()
        val started = android.os.SystemClock.elapsedRealtime()
        val ids = BrinkPersistenceExecutor.submit { downloads.recentForAdDetection() }.get()
        val first = inputData.getString("first")
        for (id in (listOfNotNull(first) + ids).distinct()) {
            ensureActive()
            if (!enabled(app) || BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) break
            try {
                val copy = BrinkPersistenceExecutor.submit { downloads.completedCopy(id) }.get() ?: continue
                val uri = copy.localUri?.let(Uri::parse) ?: continue
                if (uri.scheme != "file" && uri.scheme != "content") continue
                val key = BrinkAdPrints.key(copy)
                if (key in store.results.value) continue
                // Leave headroom for WorkManager to stop us without losing a whole batch.
                if (android.os.SystemClock.elapsedRealtime() - started >= 240_000) {
                    schedule(app, id)
                    break
                }
                val show = BrinkPersistenceExecutor.submit { BrinkCatalogStore.episodeShowId(app, id) }.get() ?: continue
                store.process(key, BrinkAdPrints.hash(show), uri)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { android.util.Log.w("BrinkAds", "Unable to analyze a download") }
        }
        Result.success()
    }

    companion object {
        private const val NAME = "brink-audio-prints"
        fun enabled(context: Context) = BrinkPlusAccess.unlocked.value &&
            BrinkStorage.preferences(context.applicationContext, "brink-native").getBoolean("skipRepeatedAds", false)

        fun schedule(context: Context, first: String? = null) {
            runCatching {
                val manager = WorkManager.getInstance(context.applicationContext)
                val constraints = Constraints.Builder()
                    .setRequiresBatteryNotLow(true)
                    .setRequiresStorageNotLow(true)
                    .apply { if (BrinkDeviceProfile.from(context.applicationContext).constrained) setRequiresCharging(true) }
                    .build()
                if (!enabled(context)) manager.cancelUniqueWork(NAME)
                else manager.enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE,
                    OneTimeWorkRequestBuilder<BrinkAdPrintWorker>()
                        .setConstraints(constraints)
                        .setInputData(workDataOf("first" to first)).build())
            }.onFailure { android.util.Log.w("BrinkAds", "Could not schedule audio analysis") }
        }
    }
}

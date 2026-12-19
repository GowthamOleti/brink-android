package club.cred.brink

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.network.okhttp.asNetworkClient
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.lang.ref.WeakReference

class BrinkApplication : Application(), SingletonImageLoader.Factory {
    @Volatile private var artworkLoader: WeakReference<ImageLoader>? = null

    override fun attachBaseContext(base: Context) { super.attachBaseContext(BrinkAppLanguages.wrap(base)) }
    override fun newImageLoader(context: Context): ImageLoader {
        val profile = BrinkDeviceProfile.from(context)
        // One client (and connection pool) for both fetchers, created on the first network fetch. Sized
        // remote covers go through BrinkArtworkFetcher; unsized requests keep Coil's network fetcher.
        // Network I/O streams into staging files with small buffers while decode/shrink parallelism remains
        // bounded by BrinkArtworkShrinkGate, so higher request concurrency fills visible grids without memory spikes.
        val client = lazy {
            OkHttpClient.Builder()
                .dispatcher(okhttp3.Dispatcher().apply {
                    maxRequests = if (profile.constrained) 8 else 16
                    maxRequestsPerHost = if (profile.constrained) 4 else 6
                })
                .connectionPool(okhttp3.ConnectionPool(if (profile.constrained) 8 else 16, 5, java.util.concurrent.TimeUnit.MINUTES))
                .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }
        val network = OkHttpNetworkFetcherFactory(callFactory = { client.value })
        return ImageLoader.Builder(context)
            .components {
                add(BrinkArtworkLinks.Mapper)
                add(BrinkArtworkFetcher.Factory(context, { client.value.asNetworkClient() }, network, profile.constrained))
                add(network)
            }
            .memoryCache { MemoryCache.Builder().maxSizeBytes(profile.imageCacheBytes).build() }
            // Library and list covers are stored at 512 px (40-65 KB; BrinkArtworkSizing.storedBucket), so even
            // the low-RAM 32 MB holds a 300-show Library with room for the larger covers the player draws.
            .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("artwork").toOkioPath())
                .maxSizeBytes(if (profile.constrained) 32L * 1024 * 1024 else 64L * 1024 * 1024).build() }
            .build().also { artworkLoader = WeakReference(it) }
    }

    override fun onCreate() {
        super.onCreate()
        BrinkWake.install(this, BrinkPlaybackService::class.java, BrinkGoogleSync::listen, BrinkGoogleSync::liveToken, ::brinkWakeToken)
        // Before storage opens, so the first committed change can schedule a Drive backup.
        BrinkDriveBackupTrigger.install(this)
        BrinkConnectivity.observe(this)
        BrinkMainThreadMonitor.start(this)
        // Material 3 contrast level (Android 14+), read before the first frame and kept current.
        BrinkContrast.observe(this)
        // Starts reading the cached Brink+ answer now, so the first locked control already knows it.
        BrinkPlusAccess.install(this)
        BrinkPersistenceExecutor.submit {
            // SQLite recovers an interrupted transaction when the first worker opens it.
            BrinkStorage.initialize(this)
            // Before any worker can start a long feed write: the playback service reads these on the
            // main thread, and opening one waits on the app lock (ANR risk on slow eMMC).
            BrinkStorage.warmPreferences(this, PLAYBACK_PREFERENCE_FAMILIES)
            // Once: iPhone defaults for a fresh install only (existing phones keep today's behaviour). It also
            // opens the device-local experience family before the first screen reads it.
            BrinkExperience.applyInstallDefaults(this)
        }
        // The persistence queue is strictly FIFO. Reconciles (WorkManager, shortcuts, widgets) can wait a
        // moment so a cold Bluetooth "play" or widget tap restores playback first, well inside the
        // foreground-service start window on slow phones. Each install registers its listener and then
        // reconciles current state, so nothing changed in between is missed.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ BrinkPersistenceExecutor.submit {
            // Both enqueue their workers when cloud automation is on and connected, and cancel stale ones otherwise.
            BrinkDriveBackup.schedule(this)
            BrinkGoogleSync.schedule(this)
            BrinkWearSyncStore.install(this)
            if (brinkPushTransport != null) BrinkWearRemoteUpdates.install(this)
            BrinkAutoQueueAutomation.install(this)
            BrinkShowUpdates.install(this)
            BrinkPushAlerts.install(this)
            BrinkDownloadAutomation.install(this)
            BrinkRetentionMaintenance.install(this)
            BrinkReminders.install(this)
            BrinkReleaseDigest.install(this)
            BrinkLauncherShortcuts.install(this)
            BrinkPlayerWidgets.refresh(this)
        } }, STARTUP_RECONCILE_DELAY_MS)
    }

    internal companion object {
        /** Storage families the playback service and its session callbacks read on the main thread. */
        val PLAYBACK_PREFERENCE_FAMILIES = listOf("brink-native", "brink-progress", BrinkChapterSkipStore.FAMILY,
            BrinkArchiveStore.FAMILY, "brink-downloads", BrinkPauseRecordStore.FAMILY)
        const val STARTUP_RECONCILE_DELAY_MS = 1_500L
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The local search index is library-sized and rebuilds on demand; never keep it under pressure.
        @Suppress("DEPRECATION")
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            BrinkSearchPolicy.clearIndex()
            BrinkSurfaceArtwork.clear()
            BrinkAutoArtworkProvider.clearCache()
            artworkLoader?.get()?.takeIf { BrinkDeviceProfile.from(this).constrained }?.memoryCache?.clear()
        }
    }
}

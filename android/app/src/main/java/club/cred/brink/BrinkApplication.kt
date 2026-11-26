package club.cred.brink

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import okio.Path.Companion.toOkioPath

class BrinkApplication : Application(), SingletonImageLoader.Factory {
    override fun attachBaseContext(base: Context) { super.attachBaseContext(BrinkAppLanguages.wrap(base)) }
    override fun newImageLoader(context: Context): ImageLoader {
        val profile = BrinkDeviceProfile.from(context)
        return ImageLoader.Builder(context)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(profile.imageCacheBytes).build() }
            .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("artwork").toOkioPath())
                .maxSizeBytes(if (profile.constrained) 32L * 1024 * 1024 else 64L * 1024 * 1024).build() }
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        BrinkArtworkLoadSignals.observeConnectivity(this)
        BrinkMainThreadMonitor.start(this)
        BrinkPersistenceExecutor.submit {
            // SQLite recovers an interrupted transaction when the first worker opens it.
            BrinkStorage.initialize(this)
            BrinkWearSyncStore.install(this)
            BrinkAutoQueueAutomation.install(this)
            BrinkShowUpdates.install(this)
            BrinkDownloadAutomation.install(this)
            BrinkRetentionMaintenance.install(this)
            BrinkReminders.install(this)
            BrinkLauncherShortcuts.install(this)
            BrinkPlayerWidgets.refresh(this)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The local search index is library-sized and rebuilds on demand; never keep it under pressure.
        @Suppress("DEPRECATION")
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) BrinkSearchPolicy.clearIndex()
    }
}

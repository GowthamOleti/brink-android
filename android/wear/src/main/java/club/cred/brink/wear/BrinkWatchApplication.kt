package club.cred.brink.wear

import android.app.Application
import club.cred.brink.BrinkWake
import club.cred.brink.brinkWakeToken
import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class BrinkWatchApplication : Application() {
    internal val queue by lazy { BrinkWatchQueue(this, library) }
    private val catalog by lazy { BrinkWatchCatalogStore(this) }
    internal val checkpoints = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    val library: BrinkWatchLibrary by lazy { BrinkWatchLibrary(File(filesDir, "episodes")).also { library ->
        library.onProgressChanged = { BrinkWatchSync.schedule(this) }
    } }
    override fun onCreate() {
        super.onCreate()
        BrinkWake.install(this, BrinkWatchPlaybackService::class.java, BrinkWatchCloud::listen, BrinkWatchCloud::liveToken, ::brinkWakeToken)
        BrinkWatchSync.install(this)
        BrinkWatchCloud.install(this)
    }

    companion object {
        fun library(context: Context): BrinkWatchLibrary = (context.applicationContext as BrinkWatchApplication).library
        internal fun catalog(context: Context): BrinkWatchCatalogStore = (context.applicationContext as BrinkWatchApplication).catalog
    }
}

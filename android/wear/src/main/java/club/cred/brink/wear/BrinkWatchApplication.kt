package club.cred.brink.wear

import android.app.Application
import android.content.Context
import java.io.File

class BrinkWatchApplication : Application() {
    val library: BrinkWatchLibrary by lazy { BrinkWatchLibrary(File(filesDir, "episodes")).also { library ->
        library.onProgressChanged = { BrinkWatchSync.schedule(this) }
    } }
    override fun onCreate() { super.onCreate(); BrinkWatchSync.install(this) }

    companion object {
        fun library(context: Context): BrinkWatchLibrary = (context.applicationContext as BrinkWatchApplication).library
    }
}

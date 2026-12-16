package club.cred.brink

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ProfilingManager
import android.os.ProfilingResult
import android.os.ProfilingTrigger
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Debug-only diagnostics: sample a stalled main thread; never touch the library or inspect user content. */
internal object BrinkMainThreadMonitor {
    fun start(context: Context) {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        if (Build.VERSION.SDK_INT >= 37) {
            val app = context.applicationContext
            BrinkPersistenceExecutor.submit { registerPlatformProfiling(app) }
        }
        val started = SystemClock.uptimeMillis()
        val main = Looper.getMainLooper()
        val handler = Handler(main)
        val acknowledged = AtomicLong(SystemClock.uptimeMillis())
        val pending = AtomicBoolean(false)
        var lastSample = 0L
        val worker = Executors.newSingleThreadScheduledExecutor { work ->
            Thread(work, "BrinkMainMonitor").apply { isDaemon = true }
        }
        worker.scheduleWithFixedDelay({
            val now = SystemClock.uptimeMillis()
            if (now - started > 30_000) { worker.shutdown(); return@scheduleWithFixedDelay }
            val blocked = now - acknowledged.get()
            if (blocked >= 250 && now - lastSample >= 300) {
                lastSample = now
                Log.w("BrinkMainThread", "Main thread waiting ${blocked}ms\n" + main.thread.stackTrace.take(45).joinToString("\n"))
            }
            if (pending.compareAndSet(false, true)) handler.post {
                acknowledged.set(SystemClock.uptimeMillis()); pending.set(false)
            }
        }, 0, 50, TimeUnit.MILLISECONDS)
    }

    @RequiresApi(37)
    private fun registerPlatformProfiling(context: Context) {
        try {
            val info = context.packageManager.getApplicationInfo(context.packageName,
                PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
            if (info.metaData?.getBoolean("club.cred.brink.PLATFORM_PROFILING") != true) return
            val manager = context.getSystemService(ProfilingManager::class.java) ?: return
            manager.addProfilingTriggers(listOf(
                ProfilingTrigger.Builder(ProfilingTrigger.TRIGGER_TYPE_ANOMALY).build(),
                ProfilingTrigger.Builder(ProfilingTrigger.TRIGGER_TYPE_OOM).build(),
                ProfilingTrigger.Builder(ProfilingTrigger.TRIGGER_TYPE_KILL_EXCESSIVE_CPU_USAGE).build(),
            ))
            manager.registerForAllProfilingResults(BrinkPersistenceExecutor.executor) { result ->
                if (result.errorCode == ProfilingResult.ERROR_NONE) {
                    Log.i("BrinkPlatformProfiling", "Local profile for trigger ${result.triggerType}: ${result.resultFilePath}")
                }
            }
        } catch (failure: RuntimeException) {
            Log.w("BrinkPlatformProfiling", "Platform profiling unavailable", failure)
        }
    }
}

package club.cred.brink

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Debug-only diagnostics: sample a stalled main thread; never touch the library or inspect user content. */
internal object BrinkMainThreadMonitor {
    fun start(context: Context) {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val started = SystemClock.uptimeMillis()
        val main = Looper.getMainLooper()
        val handler = Handler(main)
        val acknowledged = AtomicLong(SystemClock.uptimeMillis())
        val pending = AtomicBoolean(false)
        var lastSample = 0L
        val worker = Executors.newSingleThreadScheduledExecutor { work ->
            Thread(work, "BrinkMainMonitor").apply { isDaemon = true }
        }
        worker.scheduleAtFixedRate({
            val now = SystemClock.uptimeMillis()
            if (now - started > 30_000) { worker.shutdown(); return@scheduleAtFixedRate }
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
}

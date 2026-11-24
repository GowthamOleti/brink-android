package club.cred.brink.wear

import android.content.Context
import android.os.Bundle
import androidx.media3.session.SessionCommand

object BrinkWatchControlPolicy {
    val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
    fun validTimer(minutes: Int): Boolean = minutes == -1 || minutes in 0..180
    fun deadline(minutes: Int, now: Long): Long {
        require(validTimer(minutes))
        return when (minutes) { -1 -> -1; 0 -> 0; else -> now + minutes * 60_000L }
    }
    fun expired(deadline: Long, now: Long) = deadline > 0 && now >= deadline
    fun adjustSpeed(current: Float, steps: Int): Float =
        ((kotlin.math.round(current * 10).toInt() + steps).coerceIn(5, 30)) / 10f
}

internal object BrinkWatchControls {
    const val SLEEP = "club.cred.brink.watch.SLEEP"
    val command = SessionCommand(SLEEP, Bundle.EMPTY)
    const val EFFECTS = "club.cred.brink.watch.EFFECTS"
    val effectsCommand = SessionCommand(EFFECTS, Bundle.EMPTY)
    const val RESOLVE = "club.cred.brink.watch.RESOLVE_SYNC"
    val resolveCommand = SessionCommand(RESOLVE, Bundle.EMPTY)
    fun resolveArgs(episode: BrinkWatchEpisode, keepWatch: Boolean) = Bundle().apply {
        putString("id", episode.id); putString("replica", episode.replica); putBoolean("keepWatch", keepWatch)
    }
    fun preferences(context: Context) = context.getSharedPreferences("watch-playback", Context.MODE_PRIVATE)
    fun timer(context: Context): Long = preferences(context).getLong("sleepUntil", 0)
    fun speed(context: Context): Float = preferences(context).getFloat("speed", 1f).takeIf { it in .5f..3f } ?: 1f
    fun trim(context: Context): Boolean = preferences(context).getBoolean("trim", false)
    fun boost(context: Context): Boolean = preferences(context).getBoolean("boost", false)
    fun effectsArgs(trim: Boolean, boost: Boolean) = Bundle().apply { putBoolean("trim", trim); putBoolean("boost", boost) }
    fun parseEffects(args: Bundle): Pair<Boolean, Boolean>? = runCatching {
        if (args.keySet() != setOf("trim", "boost")) return null
        (args.get("trim") as? Boolean ?: return null) to (args.get("boost") as? Boolean ?: return null)
    }.getOrNull()
    fun timerArgs(minutes: Int) = Bundle().apply { require(BrinkWatchControlPolicy.validTimer(minutes)); putInt("minutes", minutes) }
    fun parse(args: Bundle): Int? = runCatching {
        if (args.keySet() != setOf("minutes")) return null
        (args.get("minutes") as? Int)?.takeIf(BrinkWatchControlPolicy::validTimer)
    }.getOrNull()
}

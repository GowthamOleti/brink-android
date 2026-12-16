package club.cred.brink

import androidx.appfunctions.AppFunctionSerializable

/** Live playback information for the selected Brink podcast. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class BrinkFunctionPlayback(
    /** The selected episode. */
    val episode: BrinkFunctionEpisode,
    /** Whether audio or video is playing right now. */
    val playing: Boolean,
    /** Elapsed media seconds, independent of playback speed. */
    val positionSeconds: Long,
    /** Total media seconds, or zero when unknown. */
    val durationSeconds: Long,
    /** Current playback rate, where 1 is normal. */
    val speed: Double,
)

/** Current Brink sleep timer. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class BrinkFunctionTimer(
    /** Off, Time, Episodes or Chapters. */
    val mode: String,
    /** Seconds left on a timed stop, otherwise zero. */
    val remainingSeconds: Long,
    /** Episode or chapter boundaries left before stopping, otherwise zero. */
    val remainingCount: Int,
)

internal fun BrinkSleepTimerState.functionTimer(nowMs: Long): BrinkFunctionTimer {
    val seconds = if (mode == BrinkSleepMode.Time && deadlineMs > nowMs) {
        (deadlineMs - nowMs - 1) / 1000 + 1
    } else 0L
    val count = if (mode == BrinkSleepMode.Episodes || mode == BrinkSleepMode.Chapters) remainingCount else 0
    return BrinkFunctionTimer(mode.name, seconds, count)
}

internal fun assistantLatestPage(
    ids: List<String>,
    offset: Int,
    limit: Int,
    lookup: (String) -> BrinkFunctionEpisode?,
): BrinkFunctionSearchPage {
    val matches = ArrayList<BrinkFunctionEpisode>(limit)
    var next = offset
    var budget = 64
    while (next < ids.size && budget-- > 0 && matches.size < limit) {
        val id = ids[next++]
        if (id != "local-files") lookup(id)?.let(matches::add)
    }
    return BrinkFunctionSearchPage(matches, if (next < ids.size) next else 0)
}

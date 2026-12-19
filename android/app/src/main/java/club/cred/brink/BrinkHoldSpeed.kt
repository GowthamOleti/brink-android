package club.cred.brink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Own the live rate only while it still matches our last command for this episode. */
internal class BrinkHoldSpeed(
    private val scope: CoroutineScope,
    private val readSpeed: (String) -> Float?,
    private val writeSpeed: (Float) -> Unit,
) {
    var heldEpisode by mutableStateOf<String?>(null)
        private set
    private var episode: String? = null
    private var original = 1f
    private var expected = 1f
    private var ramp: Job? = null

    fun begin(id: String): Boolean {
        val speed = readSpeed(id) ?: return false
        if (speed >= 2f || heldEpisode != null) return false
        // A second hold during the return must keep the initial rate.
        if (episode != id || speed != expected) original = speed
        ramp?.cancel()
        episode = id
        heldEpisode = id
        setRate(2f)
        return true
    }

    fun release(id: String) {
        if (heldEpisode != id) return
        heldEpisode = null
        ramp = scope.launch {
            // Bound MediaSession updates, each of which also refreshes widgets and media controls.
            for (step in 1..6) {
                delay(40)
                if (!ownsRate()) return@launch
                val t = step / 6f
                if (step == 6) finish()
                else setRate(2f + (original - 2f) * t * t * (3f - 2f * t))
            }
        }
    }

    fun onPlayerChanged(playing: Boolean) {
        if (!ownsRate()) return
        if (!playing) finish()
    }

    private fun ownsRate(): Boolean {
        val id = episode ?: return false
        if (readSpeed(id) == expected) return true
        clear()
        return false
    }

    private fun setRate(rate: Float) {
        expected = rate
        writeSpeed(rate)
    }

    private fun finish() {
        clear()
        setRate(original)
    }

    private fun clear() {
        episode = null
        heldEpisode = null
        ramp?.cancel()
        ramp = null
    }
}

package club.cred.brink

import android.os.Bundle
import androidx.media3.session.SessionCommand

/** IDs only. The service reloads and validates the saved queue rather than trusting UI payloads. */
internal object BrinkQueueHistoryCommands {
    const val RESTORE = "club.cred.brink.queueHistory.RESTORE"
    val restore = SessionCommand(RESTORE, Bundle.EMPTY)
    fun arguments(value: BrinkQueueHistoryResolved, action: BrinkQueueHistoryAction) = Bundle().apply {
        putString("entry", value.header.id); putString("generation", value.generation); putLong("epoch", value.restoreEpoch)
        putString("action", action.name)
    }
}

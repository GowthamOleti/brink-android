package club.cred.brink

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkLaunchRequestStateTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    @Test fun pendingEpisodeSurvivesSavedStateWithItsOriginalConsumptionToken() {
        val request = BrinkShortcutRequest("token", BrinkShortcutTarget.Episode("saved-episode"))
        val state = Bundle()
        BrinkLaunchRequestState.save(context, state, request)
        assertEquals(request, BrinkLaunchRequestState.restore(state))
        val intent = requireNotNull(state.getParcelable<Intent>("brink.launch.pending"))
        assertEquals(BrinkEpisodeLaunchIntents.ACTION, intent.action)
    }
    @Test fun consumedRequestDoesNotReplayAfterRecreationAndNewestPendingRequestWins() {
        val state = Bundle()
        BrinkLaunchRequestState.save(context, state, BrinkShortcutRequest("old", BrinkShortcutTarget.Episode("old")))
        BrinkLaunchRequestState.save(context, state, BrinkShortcutRequest("new", BrinkShortcutTarget.Episode("new")))
        assertEquals("new", requireNotNull(BrinkLaunchRequestState.restore(state)).token)
        BrinkLaunchRequestState.save(context, state, null)
        assertNull(BrinkLaunchRequestState.restore(state))
        assertTrue(state.isEmpty)
    }
    @Test fun allExistingLauncherAndVoiceRequestsKeepTheirSemantics() {
        listOf(BrinkShortcutTarget.Resume, BrinkShortcutTarget.Player, BrinkShortcutTarget.UpNext,
            BrinkShortcutTarget.Search, BrinkShortcutTarget.Downloads, BrinkShortcutTarget.Show("show")).forEach { target ->
            val state = Bundle()
            val request = BrinkShortcutRequest("original-token", target, if (target == BrinkShortcutTarget.Resume) "தமிழ்" else null)
            BrinkLaunchRequestState.save(context, state, request)
            assertEquals(request, BrinkLaunchRequestState.restore(state))
        }
    }
    @Test fun malformedSavedPayloadCannotAddVoicePlaybackToAnEpisodeRequest() {
        val state = Bundle()
        BrinkLaunchRequestState.save(context, state, BrinkShortcutRequest("token", BrinkShortcutTarget.Episode("one")))
        state.putString("brink.launch.voice", "unrequested playback")
        assertNull(BrinkLaunchRequestState.restore(state))
        state.remove("brink.launch.voice"); state.putParcelable("brink.launch.pending", Intent(Intent.ACTION_VIEW))
        assertNull(BrinkLaunchRequestState.restore(state))
    }
}

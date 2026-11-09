package club.cred.brink

import android.app.Application
import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkServiceCommandsTest {
    @Test fun mediaActionCommandsRoundTripAndRejectOtherActions() {
        BrinkMediaAction.entries.forEach { assertEquals(it, BrinkMediaActionCommands.parse(BrinkMediaActionCommands.command(it).customAction)) }
        assertNull(BrinkMediaActionCommands.parse("club.cred.brink.media.Teleport"))
        assertNull(BrinkMediaActionCommands.parse(BrinkPlayerMenuCommands.EXECUTE))
        assertNull(BrinkMediaActionCommands.parse(BrinkEpisodeCommands.ACTION))
    }

    @Test fun episodeCommandsAcceptOnlyExactArguments() {
        val play = BrinkEpisodeCommands.parse(BrinkEpisodeCommands.args(BrinkEpisodeCommand.Play, "episode", 4))
        assertEquals(BrinkEpisodeCommands.Request(BrinkEpisodeCommand.Play, "episode", 4), play)
        assertEquals(BrinkEpisodeCommand.EndPlayback, BrinkEpisodeCommands.parse(BrinkEpisodeCommands.args(BrinkEpisodeCommand.EndPlayback, null, 0))?.command)
        assertNull(BrinkEpisodeCommands.parse(BrinkEpisodeCommands.args(BrinkEpisodeCommand.Play, null, 4)))
        assertNull(BrinkEpisodeCommands.parse(BrinkEpisodeCommands.args(BrinkEpisodeCommand.EndPlayback, "episode", 4)))
        assertNull(BrinkEpisodeCommands.parse(BrinkEpisodeCommands.args(BrinkEpisodeCommand.Archive, "episode", -1)))
        assertNull(BrinkEpisodeCommands.parse(BrinkEpisodeCommands.args(BrinkEpisodeCommand.Play, "episode", 4).apply { putString("url", "https://evil") }))
        assertNull(BrinkEpisodeCommands.parse(Bundle().apply { putString("command", "Delete"); putLong("epoch", 1); putString("id", "e") }))
        assertNull(BrinkEpisodeCommands.parse(Bundle().apply { putString("command", "Play"); putInt("epoch", 1); putString("id", "e") }))
    }
}

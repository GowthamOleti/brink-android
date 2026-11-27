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

    @Test fun explicitHandoffRequiresABoundedLongPositionAndCannotSmuggleItIntoOtherCommands() {
        val args = BrinkEpisodeCommands.args(BrinkEpisodeCommand.PlayFrom, "saved", 8, 42_000)
        assertEquals(BrinkEpisodeCommands.Request(BrinkEpisodeCommand.PlayFrom, "saved", 8, 42_000), BrinkEpisodeCommands.parse(args))
        assertNull(BrinkEpisodeCommands.parse(Bundle(args).apply { putInt("position", 42) }))
        assertNull(BrinkEpisodeCommands.parse(Bundle(args).apply { putLong("position", -1) }))
        assertNull(BrinkEpisodeCommands.parse(Bundle(args).apply { putLong("position", 360_000_001) }))
        assertNull(BrinkEpisodeCommands.parse(Bundle(args).apply { remove("position") }))
        assertNull(BrinkEpisodeCommands.parse(Bundle(args).apply { putString("command", "Play") }))
        assertEquals(BrinkEpisodeCommand.Bookmark, BrinkEpisodeCommands.parse(BrinkEpisodeCommands.args(BrinkEpisodeCommand.Bookmark, "saved", 8))?.command)
    }

    @Test fun seekCarriesAPositionLikeHandoffAndNothingElseDoes() {
        val args = BrinkEpisodeCommands.args(BrinkEpisodeCommand.Seek, "restored", 3, 1_800_000)
        assertEquals(BrinkEpisodeCommands.Request(BrinkEpisodeCommand.Seek, "restored", 3, 1_800_000), BrinkEpisodeCommands.parse(args))
        assertNull(BrinkEpisodeCommands.parse(Bundle(args).apply { remove("position") }))
        assertNull(BrinkEpisodeCommands.parse(Bundle(args).apply { remove("id") }))
        assertNull(BrinkEpisodeCommands.parse(Bundle(args).apply { putString("command", "Archive") }))
        assertThrows(IllegalArgumentException::class.java) { BrinkEpisodeCommands.args(BrinkEpisodeCommand.Seek, "restored", 3) }
    }
}

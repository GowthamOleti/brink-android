package club.cred.brink

import android.app.Application
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class BrinkPlayerMenuTest {
    private val source = BrinkPlayerMenuSource(1, "current", "next", 2, 3, 4, 5, 6, 7)
    @Test fun aTicketIsSingleUseAndOldTicketsCannotConsumeANewerMenu() {
        val authority = BrinkPlayerMenuAuthority()
        val old = authority.open(source); val latest = authority.open(source)
        assertNull(authority.consume(old.token, BrinkPlayerMenuAction.MarkPlayed, source))
        assertNotNull(authority.consume(latest.token, BrinkPlayerMenuAction.MarkPlayed, source))
        assertNull(authority.consume(latest.token, BrinkPlayerMenuAction.MarkPlayed, source))
    }
    @Test fun everySourceChangeRevokesTheTicketEvenWhenTheEpisodeIdReturns() {
        val changed = listOf(source.copy(epoch = 2), source.copy(id = "other"), source.copy(nextId = "other"),
            source.copy(timeline = 3), source.copy(intent = 4), source.copy(seek = 5), source.copy(transition = 6),
            source.copy(request = 7), source.copy(library = 8))
        for (newSource in changed) {
            val authority = BrinkPlayerMenuAuthority(); val ticket = authority.open(source)
            assertNull(authority.consume(ticket.token, BrinkPlayerMenuAction.NextEpisode, newSource))
            assertNull(authority.consume(ticket.token, BrinkPlayerMenuAction.NextEpisode, source))
        }
        val authority = BrinkPlayerMenuAuthority(); val ticket = authority.open(source)
        assertNull(authority.consume(ticket.token, BrinkPlayerMenuAction.MarkPlayed, source.copy(transition = 99)))
    }
    @Test fun noNextCanFinishButCannotSkipIntoPastHistory() {
        val authority = BrinkPlayerMenuAuthority(); val empty = source.copy(nextId = null)
        assertNull(authority.consume(authority.open(empty).token, BrinkPlayerMenuAction.NextEpisode, empty))
        assertNotNull(authority.consume(authority.open(empty).token, BrinkPlayerMenuAction.MarkPlayed, empty))
    }
    @Test fun requestsContainOnlyTypedIdsEpochOrTicketAndEnum() {
        assertEquals("current" to 1L, BrinkPlayerMenuCommands.opening(BrinkPlayerMenuCommands.opening("current", 1)))
        for (action in BrinkPlayerMenuAction.entries) assertEquals("ticket" to action,
            BrinkPlayerMenuCommands.execution(BrinkPlayerMenuCommands.execution("ticket", action)))
        assertNull(BrinkPlayerMenuCommands.opening(BrinkPlayerMenuCommands.opening("current", 1).apply { putInt("epoch", 1) }))
        assertNull(BrinkPlayerMenuCommands.opening(BrinkPlayerMenuCommands.opening("", 1)))
        assertNull(BrinkPlayerMenuCommands.opening(BrinkPlayerMenuCommands.opening("current", -1)))
        assertNull(BrinkPlayerMenuCommands.execution(BrinkPlayerMenuCommands.execution("ticket", BrinkPlayerMenuAction.MarkPlayed).apply { putString("id", "other") }))
        assertNull(BrinkPlayerMenuCommands.execution(BrinkPlayerMenuCommands.execution("ticket", BrinkPlayerMenuAction.MarkPlayed).apply { putString("action", "Play") }))
    }
    @Test fun menuReplyRejectsMalformedOrExpandedAuthority() {
        val valid = Bundle().apply { putString("ticket", "a"); putString("id", "current"); putLong("epoch", 1); putBoolean("hasNext", true) }
        assertEquals(BrinkPlayerMenuView("a", "current", 1, true), BrinkPlayerMenuView.decode(valid))
        assertNull(BrinkPlayerMenuView.decode(Bundle(valid).apply { putString("hasNext", "true") }))
        assertNull(BrinkPlayerMenuView.decode(Bundle(valid).apply { putString("url", "https://example.com") }))
    }
    private fun item(id: String) = MediaItem.Builder().setMediaId(id).setUri("https://example.com/$id.mp3").build()
    @Test fun realEngineRemovesHistoryAndCurrentButRetainsFutureItemsAndPauseIntent() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            val future = listOf(item("next"), item("last"))
            for (playWhenReady in listOf(false, true)) {
                player.setMediaItems(listOf(item("past"), item("current")) + future, 1, 5000)
                player.playWhenReady = playWhenReady
                BrinkPlayerMenuEngine.apply(player, "current", listOf("next", "last"), 1234)
                assertEquals("next", player.currentMediaItem!!.mediaId)
                assertEquals(future[0], player.currentMediaItem)
                assertEquals(future[1], player.getMediaItemAt(1))
                assertEquals(1234L, player.currentPosition)
                assertEquals(playWhenReady, player.playWhenReady)
                assertEquals(Player.STATE_IDLE, player.playbackState)
                assertEquals(2, player.mediaItemCount)
            }
        } finally { player.release() }
    }
    @Test fun realEngineFinishingLastItemDoesNotResurrectAPastWindow() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            player.setMediaItems(listOf(item("past"), item("current")), 1, 5000)
            BrinkPlayerMenuEngine.apply(player, "current", emptyList(), 0)
            assertNull(player.currentMediaItem); assertEquals(0, player.mediaItemCount)
        } finally { player.release() }
    }
    @Test fun stalePendingOrCurrentCannotPartiallyMutateTheEngine() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            player.setMediaItems(listOf(item("current"), item("next")), 0, 5000)
            assertThrows(IllegalArgumentException::class.java) { BrinkPlayerMenuEngine.apply(player, "other", listOf("next"), 0) }
            assertThrows(IllegalArgumentException::class.java) { BrinkPlayerMenuEngine.apply(player, "current", listOf("wrong"), 0) }
            assertEquals("current", player.currentMediaItem!!.mediaId); assertEquals(5000L, player.currentPosition)
        } finally { player.release() }
    }
    @Test fun failedActionResumesItsInternalPauseAfterSeekOrQueueEditButNeverAfterUserPauseOrNewMedia() {
        assertTrue(BrinkPlayerMenuResumePolicy.allowed(source, source.copy(seek = 99, timeline = 99, nextId = "new", library = 99)))
        for (changed in listOf(source.copy(intent = 99), source.copy(transition = 99), source.copy(id = "other"), source.copy(epoch = 99)))
            assertFalse(BrinkPlayerMenuResumePolicy.allowed(source, changed))
        assertFalse(BrinkPlayerMenuResumePolicy.allowed(source, null))
    }

}

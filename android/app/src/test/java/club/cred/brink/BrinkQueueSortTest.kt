package club.cred.brink

import android.app.Application
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import club.cred.brink.thirdparty.PocketCastsUpNextSortEntry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CancellationException

/** Host-side queue/data/engine tests; no activity, UI or network playback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class BrinkQueueSortTest {
    private fun entry(id: String, date: Long?, remaining: Long?, showName: String? = null) =
        BrinkQueueSortKey(PocketCastsUpNextSortEntry(id, date, remaining), showName)
    @Test fun fourModesKeepUnknownLastAndManualOrderForTies() {
        val keys = listOf(entry("unknown", null, null), entry("a", 100, 50), entry("b", 200, 10), entry("tie", 100, 50), entry("unknown2", null, null))
        assertEquals(listOf("b", "a", "tie", "unknown", "unknown2"), BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.Newest))
        assertEquals(listOf("a", "tie", "b", "unknown", "unknown2"), BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.Oldest))
        assertEquals(listOf("b", "a", "tie", "unknown", "unknown2"), BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.Shortest))
        assertEquals(listOf("a", "tie", "b", "unknown", "unknown2"), BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.Longest))
    }
    @Test fun previewsUseRemainingTimeAndPreserveUnresolvedIds() {
        val episodes = listOf("a", "b").associateWith { id -> Episode(id, "show", id, "Show", "", "https://example.com/$id.mp3", if (id == "a") 100 else 40, "", 0, detailsLoaded = false) }
        val keys = BrinkQueueSortPolicy.keys(listOf("missing", "a", "b"), mapOf("a" to 90_000), episodes::get) {}
        assertEquals(listOf("a", "b", "missing"), BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.Shortest))
        assertEquals(listOf(10_000L, 40_000L), keys.drop(1).map { it.entry.remainingMs })
    }
    @Test fun invalidPreviewAndDuplicateIdsFailInsteadOfMixingShowMetadata() {
        val wrong = Episode("wrong", "show", "Wrong", "Show", "", "https://example.com/w.mp3", 1, "", 0, detailsLoaded = false)
        assertThrows(IllegalArgumentException::class.java) { BrinkQueueSortPolicy.keys(listOf("a"), emptyMap(), { wrong }) {} }
        assertThrows(IllegalArgumentException::class.java) { BrinkQueueSortPolicy.keys(listOf("a", "a"), emptyMap(), { null }) {} }
    }
    @Test fun largeSortKeepsEveryIdAndCanCancelDuringComparisons() {
        val keys = List(10_001) { entry("id-$it", it.toLong(), it.toLong()) }
        assertEquals(keys.map { it.entry.id }.reversed(), BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.Newest))
        var checks = 0
        assertThrows(CancellationException::class.java) { BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.Newest) { if (++checks == 20) throw CancellationException() } }
    }
    @Test fun showSortUsesStableLocalizedNamesAndKeepsMissingRows() {
        val keys = listOf(entry("unknown", null, null), entry("z", 0, 0, "Zulu"),
            entry("b", 0, 0, "beta"), entry("tie", 0, 0, "Beta"), entry("a", 0, 0, "Alpha"))
        assertEquals(listOf("a", "b", "tie", "z", "unknown"),
            BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.ShowName, java.util.Locale.US))
    }

    @Test fun shuffleKeepsTheSameQueueMembership() {
        val keys = List(20) { entry("episode/$it", null, null) }
        val shuffled = BrinkQueueSortPolicy.sorted(keys, BrinkQueueSort.Shuffle)
        assertEquals(keys.size, shuffled.size)
        assertEquals(keys.map { it.entry.id }.toSet(), shuffled.toSet())
    }

    @Test fun commandAcceptsOnlyModeAndLongEpoch() {
        for (mode in BrinkQueueSort.entries) assertEquals(mode to 7L, BrinkQueueSortCommands.parse(BrinkQueueSortCommands.arguments(mode, 7)))
        assertNull(BrinkQueueSortCommands.parse(BrinkQueueSortCommands.arguments(BrinkQueueSort.Newest, -1)))
        assertNull(BrinkQueueSortCommands.parse(BrinkQueueSortCommands.arguments(BrinkQueueSort.Newest, 0).apply { putString("url", "https://example.com") }))
        assertNull(BrinkQueueSortCommands.parse(BrinkQueueSortCommands.arguments(BrinkQueueSort.Newest, 0).apply { putInt("epoch", 0) }))
    }
    @Test fun realMedia3PendingReplacementPreservesCurrentPositionAndPlayIntent() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            val items = listOf("current", "a", "b").map { MediaItem.Builder().setMediaId(it).setUri(Uri.parse("https://example.com/$it.mp3")).build() }
            for (playing in listOf(false, true)) {
                player.setMediaItems(items, 0, 1_234)
                player.playWhenReady = playing
                val current = player.currentMediaItem
                assertTrue(BrinkQueueSortPolicy.apply(player, listOf("a", "b"), listOf("b", "a")))
                assertEquals(current, player.currentMediaItem)
                assertEquals(1_234L, player.currentPosition)
                assertEquals(playing, player.playWhenReady)
                assertEquals(Player.STATE_IDLE, player.playbackState)
                assertEquals(listOf("current", "b", "a"), (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })
                assertFalse(BrinkQueueSortPolicy.apply(player, listOf("b", "a"), listOf("b", "a")))
                assertThrows(IllegalArgumentException::class.java) { BrinkQueueSortPolicy.apply(player, listOf("b", "a"), listOf("b", "b")) }
                assertThrows(IllegalArgumentException::class.java) { BrinkQueueSortPolicy.apply(player, listOf("a", "b"), listOf("b", "a")) }
                assertEquals("current", player.currentMediaItem!!.mediaId)
            }
        } finally { player.release() }
    }
}

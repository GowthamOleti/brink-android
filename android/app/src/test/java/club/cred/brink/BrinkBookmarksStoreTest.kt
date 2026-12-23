package club.cred.brink

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkBookmarksStoreTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() { BrinkStorage.closeForTests() }

    @Test fun membershipOnlyGatesAuthorshipAndKeepsExistingBookmarksAfterExpiry() {
        context.getSharedPreferences("brink-plus", Context.MODE_PRIVATE).edit().clear().commit()
        val access = BrinkPlusAccessStore(locks = true).apply { install(context) }
        val store = BrinkBookmarksStore(context) { true } { access.unlocked.value }
        val first = Bookmark("episode", 10_000, "Saved")
        val second = Bookmark("episode", 20_000, "Later")
        assertFalse(store.add(first))
        access.reportPlay(active = true, checked = true)
        assertTrue(store.add(first))
        assertTrue(store.add(second))
        val existing = store.snapshot().first()
        val revision = store.revision()

        access.reportPlay(active = false, checked = true)
        assertFalse(store.add(Bookmark("episode", 30_000)))
        store.edit(existing, "Locked edit")
        assertFalse(store.suggestTitle(existing.episodeId, existing.positionMs, "Locked title"))
        assertEquals(revision, store.revision())
        assertEquals(existing, store.snapshot().first())
        store.remove(second)
        assertEquals(listOf(existing), store.snapshot())

        access.reportApple(true)
        store.edit(existing, "Restored access")
        assertEquals("Restored access", store.snapshot().single().note)
    }

    @Test fun ungatedBetaCanAuthorBookmarksWithoutAStorePurchase() {
        val access = BrinkPlusAccessStore(locks = false).apply { install(context) }
        val store = BrinkBookmarksStore(context) { true } { access.unlocked.value }
        val bookmark = Bookmark("episode", 1000)
        access.reportPlay(active = false, checked = true)
        assertTrue(store.add(bookmark))
        store.edit(bookmark, "Available in beta")
        assertEquals("Available in beta", store.snapshot().single().note)
    }

    @Test fun duplicateWindowIsPerEpisodeStrictAndDoesNotAdvanceRevision() {
        val store = BrinkBookmarksStore(context) { true }
        assertEquals(0L, store.revision())
        assertTrue(store.add(Bookmark("episode", 10_000, "First")))
        assertFalse(store.add(Bookmark("episode", 10_999, "Duplicate")))
        assertEquals(1L, store.revision())
        assertTrue(store.add(Bookmark("episode", 11_000, "Exact boundary")))
        assertTrue(store.add(Bookmark("other", 10_000, "Different episode")))
        assertEquals(3L, store.revision())
        assertEquals(listOf("First", "Exact boundary", "Different episode"), store.snapshot().map { it.note })
    }

    @Test fun uiEditMergesAgainstAHeadphoneAddThatArrivedAfterItsSnapshot() {
        val ui = BrinkBookmarksStore(context) { true }
        val headphones = BrinkBookmarksStore(context) { true }
        val original = Bookmark("episode", 20_000, "Original note")
        val remote = Bookmark("another-episode", 40_000, "Headphone moment")
        ui.add(original)
        val staleUiSnapshot = ui.snapshot()
        assertEquals(listOf(original), staleUiSnapshot.unstamped())
        assertTrue(staleUiSnapshot.single().createdAt > 0)
        headphones.add(remote)
        ui.edit(staleUiSnapshot.single(), "  Edited note  ")
        assertEquals(listOf(original.copy(note = "Edited note"), remote), ui.snapshot().unstamped())
        assertEquals(3L, ui.revision())
        ui.remove(original.copy(note = "Edited note"))
        assertEquals(listOf(remote), headphones.snapshot().unstamped())
        assertEquals(4L, headphones.revision())
    }

    @Test fun staleOrMissingTargetsNeverOverwriteANewerNoteOrAdvanceRevision() {
        val store = BrinkBookmarksStore(context) { true }
        val original = Bookmark("episode", 1234, "Old")
        store.add(original)
        store.edit(original, "Latest")
        val revision = store.revision()
        store.edit(original, "Stale edit")
        store.remove(original)
        store.edit(Bookmark("missing", 0), "Missing edit")
        store.remove(Bookmark("missing", 0))
        assertEquals(listOf(original.copy(note = "Latest")), store.snapshot().unstamped())
        assertEquals(revision, store.revision())
    }

    @Test fun removalIsIdempotentAndPreservesOtherPositionsAndUnrelatedPreferences() {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putString("queue", "[\"queued\"]").putFloat("speed", 1.7f).commit()
        val store = BrinkBookmarksStore(context) { true }
        val first = Bookmark("episode", 0, "Start")
        val second = Bookmark("episode", 5_000, "Later")
        store.add(first); store.add(second)
        store.remove(first)
        val revision = store.revision()
        store.remove(first)
        assertEquals(listOf(second), store.snapshot().unstamped())
        assertEquals(revision, store.revision())
        assertEquals("[\"queued\"]", prefs.getString("queue", null))
        assertEquals(1.7f, prefs.getFloat("speed", 0f))
    }

    @Test fun rejectedMutationsLeaveTheDurableBankAndRevisionUnchanged() {
        val store = BrinkBookmarksStore(context) { true }
        val valid = Bookmark("episode", 2000, "Valid")
        store.add(valid)
        val revision = store.revision()
        assertThrows(IllegalArgumentException::class.java) { store.add(Bookmark("", 0)) }
        assertThrows(IllegalArgumentException::class.java) { store.add(Bookmark("episode", -1)) }
        assertThrows(IllegalArgumentException::class.java) { store.add(Bookmark("other", 0, "x".repeat(20_001))) }
        assertThrows(IllegalArgumentException::class.java) { store.edit(valid, "x".repeat(20_001)) }
        assertEquals(listOf(valid), store.snapshot().unstamped())
        assertEquals(revision, store.revision())
    }

    @Test fun separateWritersDoNotLoseConcurrentHeadphoneAndUiBookmarks() {
        val ui = BrinkBookmarksStore(context) { true }
        val headphones = BrinkBookmarksStore(context) { true }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val writes = (0 until 20).map { index -> CompletableFuture.supplyAsync({
                val store = if (index % 2 == 0) ui else headphones
                store.add(Bookmark("episode-$index", index * 1000L))
            }, executor) }
            CompletableFuture.allOf(*writes.toTypedArray()).get(10, TimeUnit.SECONDS)
            assertTrue(writes.all { it.get() })
            assertEquals((0 until 20).map { "episode-$it" }.toSet(), ui.snapshot().map { it.episodeId }.toSet())
            assertEquals(20L, ui.revision())
        } finally { executor.shutdownNow() }
    }

    @Test fun movingBetweenFoldersPreservesNotesAndEmptyFoldersAndDoesNotRewriteTheBank() {
        val bank = BrinkBookmarksStore(context) { true }
        val folders = BrinkBookmarkFolderStore(context)
        val bookmark = Bookmark("episode/one", 4000L, note = "Original", excerpt = "Excerpt")
        bank.add(bookmark)
        val revision = bank.revision()
        val first = folders.create("  Ideas ")
        assertEquals(first, folders.create("ideas"))
        val second = folders.create("Examples")
        folders.move(bookmark, first.id)
        folders.move(bookmark, second.id)
        assertEquals(second.id, folders.folderFor(bookmark.episodeId, bookmark.positionMs))
        assertEquals(revision, bank.revision())
        assertEquals(listOf(bookmark), bank.snapshot().unstamped())

        bank.edit(bookmark, "Edited")
        val saved = bank.snapshot().single()
        assertTrue(bank.containsMoment(bookmark))
        assertEquals(second.id, folders.folderFor(saved.episodeId, saved.positionMs))
        folders.delete(second.id)
        assertNull(folders.folderFor(saved.episodeId, saved.positionMs))
        BrinkStorage.closeForTests()
        assertEquals(listOf(first), BrinkBookmarkFolderStore(context).folders())
        assertEquals(listOf(saved), BrinkBookmarksStore(context) { true }.snapshot())
    }

    @Test fun deletingABookmarkClearsItsMembershipWithoutMovingOtherMoments() {
        val bank = BrinkBookmarksStore(context) { true }
        val folders = BrinkBookmarkFolderStore(context)
        val folder = folders.create("Ideas")
        val first = Bookmark("episode", 0)
        val later = Bookmark("episode", 1200)
        bank.add(first)
        bank.add(later)
        folders.move(first, folder.id)
        folders.move(later, folder.id)
        bank.remove(first)
        assertNull(folders.folderFor(first.episodeId, first.positionMs))
        assertEquals(folder.id, folders.folderFor(later.episodeId, later.positionMs))
        folders.move(later, null)
        assertNull(folders.folderFor(later.episodeId, later.positionMs))
    }

    @Test fun bookmarksAndRevisionSurviveReopeningTheDatabase() {
        val value = Bookmark("episode", 42_123, "A saved passage")
        BrinkBookmarksStore(context) { true }.add(value)
        BrinkStorage.closeForTests()
        val reopened = BrinkBookmarksStore(context) { true }
        assertEquals(listOf(value), reopened.snapshot().unstamped())
        assertEquals(1L, reopened.revision())
    }
}

/** Adding stamps a creation time; these tests compare the rest of each row. */
private fun List<Bookmark>.unstamped(): List<Bookmark> = map { it.copy(createdAt = 0) }

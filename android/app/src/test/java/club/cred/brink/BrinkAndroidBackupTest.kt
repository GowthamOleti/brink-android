package club.cred.brink

import android.app.Application
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The file Android's cloud backup carries is the trimmed library backup, restorable as a file restore is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAndroidBackupTest {
    private lateinit var context: Context
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        File(context.filesDir, "catalog-v2.json").delete()
        BrinkAndroidBackup.file(context).parentFile?.deleteRecursively()
    }
    @After fun tearDown() {
        BrinkAndroidBackup.file(context).parentFile?.deleteRecursively()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }

    private fun episode(id: String) = Episode(id, "show", "Episode $id", "Show", "About $id", "https://example.org/$id.mp3", 60, "", 0,
        feedUrl = "https://example.org/feed", guid = "guid-$id")

    @Test fun theFileHoldsTheListenersDataWithoutTheWholeCatalogue() = runBlocking {
        val shows = listOf(Show("show", "Show", "Publisher", "", "", 0, List(200) { episode("e$it") }, "https://example.org/feed"))
        BrinkCatalogStore.save(context, shows)
        check(BrinkStorage.preferences(context, "brink-native").edit()
            .putStringSet("followed", setOf("show")).putStringSet("liked", setOf("e3", "e7")).commit())
        assertNull("nothing to restore before a backup", BrinkAndroidBackup.restoredFile(context))

        BrinkAndroidBackup.write(context)
        val file = requireNotNull(BrinkAndroidBackup.restoredFile(context))
        assertFalse(File(file.parentFile, "library.json.tmp").exists())
        file.inputStream().use { BrinkPreparedBackup.fromInput(context, it) {} }.use { backup ->
            assertEquals(1, backup.preview.shows)
            assertTrue("only episodes the listener's data points at", backup.preview.episodes in 2..10)
            assertTrue(backup.containsEpisode("e3") && backup.containsEpisode("e7"))
        }
    }

    @Test fun bookmarkFoldersRoundTripAndLegacyBackupsLeaveBookmarksUnfiled() = runBlocking(Dispatchers.IO) {
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "Publisher", "", "", 0,
            listOf(episode("episode")), "https://example.org/feed")))
        // Adding stamps a creation time when none is set, so the fixture carries one to compare whole rows.
        val bookmark = Bookmark("episode", 5000, "Saved", createdAt = 1_700_000_000_000)
        BrinkBookmarksStore(context).add(bookmark)
        val folders = BrinkBookmarkFolderStore(context)
        val folder = folders.create("Ideas")
        val empty = folders.create("Later")
        folders.move(bookmark, folder.id)

        BrinkBackupSnapshot.persisted(context).use { backup ->
            val doc = backup.metadata
            assertEquals(listOf(folder, empty), BrinkBookmarkFolderStore.foldersFromDocument(doc))
            assertEquals(folder.id, doc.getJSONArray("bookmarks").getJSONObject(0).getString("folderId"))
            folders.delete(folder.id)
            val restored = folders.replace(doc)
            assertFalse(restored.getJSONObject(0).has("folderId"))
            assertEquals(folder.id, folders.folderFor("episode", 5000))
            assertEquals(listOf(folder, empty), folders.folders())

            doc.remove(BrinkBookmarkFolderStore.DOCUMENT_FIELD)
            doc.put("bookmarks", restored)
            folders.replace(doc)
            assertTrue(folders.folders().isEmpty())
            assertNull(folders.folderFor("episode", 5000))
            assertEquals(listOf(bookmark), BrinkBookmarksStore(context).snapshot())
        }
    }

    @Test fun backupKeepsColoursForBothPlaylistTypesAndDropsOrphanedColours() = runBlocking(Dispatchers.IO) {
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "Publisher", "", "", 0,
            listOf(episode("episode")), "https://example.org/feed")))
        val manual = org.json.JSONObject().put("id", "mix").put("name", "Mix")
            .put("episodes", org.json.JSONArray().put("episode"))
        check(BrinkStorage.preferences(context, "brink-native").edit()
            .putString("playlists", org.json.JSONArray().put(manual).toString()).commit())
        BrinkCollectionsStore(context).save(BrinkCollections(
            smartPlaylists = listOf(BrinkSmartPlaylist("mix", "Smart mix", BrinkSmartRules())),
        ))
        val settings = BrinkLibrarySettings(
            folderColors = mapOf("ordinary" to 1),
            playlistFolderColors = mapOf("manual:mix" to 0, "smart:mix" to 5, "manual:deleted" to 7),
        )
        BrinkLibrarySettingsStore(context).save(settings)

        BrinkBackupSnapshot.persisted(context).use { backup ->
            val restored = BrinkLibrarySettingsCodec.decode(backup.metadata.getJSONObject("librarySettings"))
            assertEquals(mapOf("manual:mix" to 0, "smart:mix" to 5), restored.playlistFolderColors)
            assertEquals(settings.folderColors, restored.folderColors)
        }
    }

}

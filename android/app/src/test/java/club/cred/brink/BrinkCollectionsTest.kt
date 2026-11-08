package club.cred.brink

import club.cred.brink.thirdparty.PocketCastsFolderPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkCollectionsTest {
    @Test fun movingShowsUsesExclusiveMembershipAndStableFolderOrder() {
        val before = listOf(BrinkFolder("a", "A", listOf("one", "two")), BrinkFolder("b", "B", listOf("three")))
        val after = PocketCastsFolderPolicy.upsert(before, BrinkFolder("b", "Renamed", listOf("two", "three")))
        assertEquals(listOf("a", "b"), after.map { it.id })
        assertEquals(listOf("one"), after[0].showIds)
        assertEquals(listOf("two", "three"), after[1].showIds)
        assertEquals(before[0].showIds, listOf("one", "two"))
        assertEquals(listOf(after[0]), PocketCastsFolderPolicy.delete(after, "b"))
        assertEquals(listOf("b", "a"), PocketCastsFolderPolicy.move(after, "b", -1).map { it.id })
    }
    @Test fun oldMetadataDecodesEmptyAndBothCollectionKindsRoundTrip() {
        assertEquals(BrinkCollections(), BrinkCollectionsStore.decode(JSONObject()))
        val value = BrinkCollections(listOf(BrinkFolder("folder", "Technology", listOf("show"))),
            listOf(BrinkSmartPlaylist("smart", "Recent", BrinkSmartRules(folderId = "folder", releasedWithinDays = 7))))
        assertEquals(value, BrinkCollectionsStore.decode(BrinkCollectionsStore.encode(value)))
    }
    @Test fun malformedCollectionsCannotBroadenOrCrossLinkRules() {
        val folder = BrinkFolder("folder", "Folder", listOf("show"))
        for (invalid in listOf(
            BrinkCollections(listOf(folder, folder.copy(id = "other"))),
            BrinkCollections(listOf(folder.copy(showIds = listOf("show", "show")))),
            BrinkCollections(listOf(folder.copy(name = " "))),
            BrinkCollections(listOf(folder.copy(name = "x".repeat(81)))),
            BrinkCollections(listOf(folder), listOf(BrinkSmartPlaylist("smart", "Smart", BrinkSmartRules(folderId = "missing"))))
        )) assertThrows(IllegalArgumentException::class.java) { BrinkCollectionsStore.validate(invalid) }
        assertThrows(IllegalArgumentException::class.java) { BrinkCollectionsStore.validate(BrinkCollections(listOf(folder))) { false } }
        assertThrows(IllegalArgumentException::class.java) { BrinkCollectionsStore.decode(JSONObject().put("folders", "not a list")) }
        assertThrows(IllegalArgumentException::class.java) {
            BrinkCollectionsStore.decode(JSONObject().put("folders", JSONArray().put(JSONObject().put("id", "folder").put("name", 7).put("showIds", JSONArray()))))
        }
    }
    @Test fun portableExportNeverTurnsAnExplicitLocalScopeIntoAllShows() {
        val value = BrinkCollections(listOf(BrinkFolder("folder", "Files", listOf("local-files"))),
            listOf(BrinkSmartPlaylist("local", "My files", BrinkSmartRules(showIds = setOf("local-files"))),
                BrinkSmartPlaylist("folder-list", "Folder", BrinkSmartRules(folderId = "folder")),
                BrinkSmartPlaylist("mixed", "Both", BrinkSmartRules(showIds = setOf("remote", "local-files")))))
        val exported = BrinkCollectionsStore.portable(value) { it != "local-files" }
        assertEquals(emptyList<String>(), exported.folders.single().showIds)
        assertEquals(listOf("folder-list", "mixed"), exported.smartPlaylists.map { it.id })
        assertEquals(setOf("remote"), exported.smartPlaylists.last().rules.showIds)
        assertEquals("folder", exported.smartPlaylists.first().rules.folderId)
    }
}

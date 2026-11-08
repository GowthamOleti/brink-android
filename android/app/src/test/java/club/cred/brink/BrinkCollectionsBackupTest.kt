package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BrinkCollectionsBackupTest {
    private val episode = Episode("episode", "show", "Episode", "Show", "", "https://example.com/audio.mp3", 60, "Today", R.drawable.vergecast)
    private val show = Show("show", "Show", "Publisher", "Tech", "", R.drawable.vergecast, listOf(episode))
    private fun progress() = JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0)
    private fun document(): JSONObject = BrinkBackupSnapshot.create(BrinkState(shows = listOf(show),
        folders = listOf(BrinkFolder("folder", "Technology", listOf("show"))),
        smartPlaylists = listOf(BrinkSmartPlaylist("smart", "Recent", BrinkSmartRules(folderId = "folder")))), progress(), JSONObject())
    private fun validate(json: JSONObject) = BrinkBackup.validateDocument(json, File("/tmp/brink-collection-backup"))

    @Test fun portableCollectionsRoundTripAndOldBackupsRemainValid() {
        val document = document()
        validate(document)
        val decoded = BrinkCollectionsStore.decode(document)
        assertEquals(listOf("show"), decoded.folders.single().showIds)
        assertEquals("folder", decoded.smartPlaylists.single().rules.folderId)
        document.remove("folders"); document.remove("smartPlaylists")
        validate(document)
        assertEquals(BrinkCollections(), BrinkCollectionsStore.decode(document))
    }
    @Test fun folderAndSmartScopeReferencesAreValidatedBeforeRestoreWrites() {
        val missingShow = document().apply { getJSONArray("folders").getJSONObject(0).put("showIds", JSONArray().put("missing")) }
        assertThrows(IllegalArgumentException::class.java) { validate(missingShow) }
        val missingFolder = document().apply { getJSONArray("smartPlaylists").getJSONObject(0).getJSONObject("rules").put("folderId", "missing") }
        assertThrows(IllegalArgumentException::class.java) { validate(missingFolder) }
        val wrongShape = document().put("folders", true)
        assertThrows(IllegalArgumentException::class.java) { validate(wrongShape) }
    }
    @Test fun collectionReferencesSupportTheStagedCatalogValidationCallback() {
        val document = document().put("catalog", JSONArray())
        BrinkBackup.validateDocument(document, File("/tmp/brink-collection-backup"), { it == "show" }, { it == "episode" })
        assertThrows(IllegalArgumentException::class.java) {
            BrinkBackup.validateDocument(document, File("/tmp/brink-collection-backup"), { false }, { it == "episode" })
        }
    }
}

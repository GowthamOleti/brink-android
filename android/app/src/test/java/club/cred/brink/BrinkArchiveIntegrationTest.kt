package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BrinkArchiveIntegrationTest {
    private fun episode(id: String, published: Long = 1000) = Episode(id, "show", id, "Show", "",
        "https://example.com/$id.mp3", 60, "Today", R.drawable.vergecast, publishedAt = published, detailsLoaded = false)
    private fun context(archived: Set<String>) = BrinkSmartPlaylistContext(setOf("show"), emptyList(), emptySet(),
        emptySet(), emptySet(), emptySet(), 100_000, archived)
    private fun document(): JSONObject {
        val show = Show("show", "Show", "Publisher", "Tech", "", R.drawable.vergecast, listOf(episode("episode")))
        return BrinkBackupSnapshot.create(BrinkState(shows = listOf(show),
            playlists = listOf(Playlist("manual", "Manual", listOf("episode"))),
            smartPlaylists = listOf(BrinkSmartPlaylist("smart", "Smart"))),
            JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0), JSONObject())
    }
    private fun validate(json: JSONObject) = BrinkBackup.validateDocument(json, File("/tmp/brink-archive-integration"))

    @Test fun archivedMembershipIsAppliedBeforeTopKAndTotalCountAcrossLargeCatalog() {
        val source = (1..10_000).map { episode("ep-$it", it.toLong()) }
        val archived = source.filter { it.publishedAt > 5000 }.map { it.id }.toSet()
        val result = BrinkSmartPlaylistEngine.evaluate(source.asSequence(), BrinkSmartRules(), context(archived), 50)
        assertEquals(5000, result.totalCount)
        assertEquals((5000 downTo 4951).map { "ep-$it" }, result.ids)
        assertEquals(50, result.episodes.size)
        assertTrue(result.ids.none { it in archived })
        val optedIn = BrinkSmartPlaylistEngine.evaluate(source.asSequence(), BrinkSmartRules(includeArchived = true), context(archived), 50)
        assertEquals(10_000, optedIn.totalCount)
        assertEquals((10_000 downTo 9951).map { "ep-$it" }, optedIn.ids)
    }

    @Test fun archiveOptInIsStrictAndOldSmartRulesDefaultToHidden() {
        val original = BrinkSmartPlaylist("smart", "Smart", BrinkSmartRules(includeArchived = true))
        val json = BrinkSmartPlaylistCodec.encode(original)
        assertEquals(original, BrinkSmartPlaylistCodec.decode(json))
        json.getJSONObject("rules").remove("includeArchived")
        assertFalse(BrinkSmartPlaylistCodec.decode(json).rules.includeArchived)
        for (bad in listOf<Any>("true", 1, JSONObject.NULL)) {
            val invalid = BrinkSmartPlaylistCodec.encode(original)
            invalid.getJSONObject("rules").put("includeArchived", bad)
            assertThrows(IllegalArgumentException::class.java) { BrinkSmartPlaylistCodec.decode(invalid) }
        }
    }

    @Test fun legacyBackupsWithoutArchiveOrAutomationStillValidate() {
        validate(document().apply { remove("archive"); remove("downloadAutomation") })
    }

    @Test fun automaticDownloadPlaylistReferencesValidateManualAndSmartCollections() {
        val settings = BrinkDownloadAutomationSettings(playlistIds = setOf("manual:manual", "smart:smart"), autoDownloadOnFollow = true)
        val valid = document().put("downloadAutomation", BrinkDownloadAutomationCodec.encode(settings))
        validate(valid)
        assertEquals(settings, BrinkDownloadAutomationCodec.decode(valid.getJSONObject("downloadAutomation")))
        for (ids in listOf(JSONArray().put("missing"), JSONArray().put("manual:manual").put("manual:manual"), JSONArray().put(3))) {
            val bad = document().put("downloadAutomation", BrinkDownloadAutomationCodec.encode(settings).put("playlistIds", ids))
            assertThrows(Exception::class.java) { validate(bad) }
        }
    }
    private fun archiveDocument(): JSONObject = JSONObject().put("version", 1)
        .put("settings", JSONObject().put("played", "Hours24").put("inactive", "Days30").put("includeLiked", false))
        .put("shows", JSONObject().put("show", JSONObject().put("played", "Never").put("episodeLimit", 5)))
        .put("entries", JSONArray().put(JSONObject().put("id", "episode").put("archived", true).put("excludeLimit", false)))

    @Test fun archiveBackupValidatesKnownReferencesAndStagedCatalogCallbacks() {
        val backup = document().put("archive", archiveDocument())
        validate(backup)
        backup.put("catalog", JSONArray())
        BrinkBackup.validateDocument(backup, File("/tmp/brink-archive-integration"), { it == "show" }, { it == "episode" })
        assertThrows(IllegalArgumentException::class.java) {
            BrinkBackup.validateDocument(backup, File("/tmp/brink-archive-integration"), { false }, { it == "episode" })
        }
        assertThrows(IllegalArgumentException::class.java) {
            BrinkBackup.validateDocument(backup, File("/tmp/brink-archive-integration"), { it == "show" }, { false })
        }
    }

    @Test fun archiveBackupRejectsUnknownIdsMalformedFlagsAndInvalidRetentionBeforeRestore() {
        val variants = listOf(
            archiveDocument().apply { getJSONArray("entries").getJSONObject(0).put("id", "missing") },
            archiveDocument().apply { getJSONArray("entries").getJSONObject(0).put("id", "") },
            archiveDocument().apply { getJSONArray("entries").getJSONObject(0).put("archived", "true") },
            archiveDocument().apply { getJSONArray("entries").getJSONObject(0).put("excludeLimit", 1) },
            archiveDocument().apply { getJSONObject("shows").put("missing", JSONObject().put("episodeLimit", 1)) },
            archiveDocument().apply { getJSONObject("shows").getJSONObject("show").put("episodeLimit", 3) },
            archiveDocument().apply { getJSONObject("settings").put("played", "Tomorrow") },
            archiveDocument().apply { getJSONObject("settings").put("includeLiked", "false") },
        )
        variants.forEach { archive -> assertThrows(IllegalArgumentException::class.java) { validate(document().put("archive", archive)) } }
        assertThrows(IllegalArgumentException::class.java) { validate(document().put("archive", true)) }
    }

}

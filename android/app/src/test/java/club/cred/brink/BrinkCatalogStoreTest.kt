package club.cred.brink

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Real SQLite and streaming JSON fixtures; never creates an activity, player or UI. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkCatalogStoreTest {
    private lateinit var context: Context
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        File(context.filesDir, "catalog-v2.json").delete()
    }
    @After fun tearDown() { BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db"); File(context.filesDir, "catalog-v2.json").delete() }
    private fun episode(id: String, notes: String = "Full <b>notes</b>") = Episode(id, "show", "Episode $id", "Show", "description-".repeat(100),
        "https://example.com/$id.mp3", 60, "Today", R.drawable.vergecast, notesHtml = notes)
    private fun show(episodes: List<Episode>) = Show("show", "Show", "Publisher", "Technology", "About", R.drawable.vergecast, episodes, "https://example.com/feed")

    @Test fun startupUsesSharedPreviewsAndSelectedEpisodeKeepsItsFullBody() {
        val full = episode("stable-😀", "<p>" + "original notes 😀\\\"\n".repeat(1000) + "</p>")
        BrinkCatalogStore.save(context, listOf(show(listOf(full))))
        val first = requireNotNull(BrinkCatalogStore.load(context))
        val again = requireNotNull(BrinkCatalogStore.load(context))
        assertSame(first, again)
        val preview = first.single().episodes.single()
        assertFalse(preview.detailsLoaded); assertTrue(preview.description.length <= 500); assertEquals("", preview.notesHtml)
        val selected = requireNotNull(BrinkCatalogStore.episode(context, full.id))
        assertTrue(selected.detailsLoaded); assertEquals(full.id, selected.id)
        assertEquals(full.description, selected.description); assertEquals(full.notesHtml, selected.notesHtml)
    }

    @Test fun headersKeepPreviewsOnDiskAndShowPagesHydrateOnlyTheirRequestedIds() {
        val archive = List(150) { index -> episode("episode-$index").copy(publishedAt = index + 1L) }
        BrinkCatalogStore.save(context, listOf(show(archive)))
        val headers = BrinkRepository(context).cachedHeaders()
        assertEquals(listOf("show"), headers.map { it.id })
        assertTrue(headers.single().episodes.isEmpty())
        val keys = BrinkCatalogStore.browseKeys(context, "show")
        val query = BrinkShowEpisodeQuery("Episodes", BrinkShowDisplaySettings(), "test")
        val index = BrinkShowEpisodeQueries.browseIndex(query, keys, BrinkShowEpisodeQueryContext(), 0) {}
        assertEquals(150, index.count)
        val firstIds = List(40, index::idAt)
        val nextIds = List(40) { index.idAt(it + 40) }
        assertEquals(archive.takeLast(40).asReversed().map { it.id }, firstIds)
        assertEquals(archive.subList(70, 110).asReversed().map { it.id }, nextIds)
        assertEquals(firstIds, BrinkCatalogStore.previews(context, "show", firstIds).map { it.id })
        assertEquals(nextIds, BrinkCatalogStore.previews(context, "show", nextIds).map { it.id })
        assertEquals(archive.takeLast(10).map { it.id }.toSet(),
            BrinkCatalogStore.recentPreviews(context, "show", 141, includeUndated = false) {}.map { it.id }.toSet())
        assertEquals(archive.first().notesHtml, BrinkCatalogStore.episode(context, archive.first().id)!!.notesHtml)
    }

    @Test fun releaseScheduleSamplesOnePodcastPerLocalDayAndSkipsFutureAndYouTubeEntries() {
        val zone = java.time.ZoneId.of("Asia/Kolkata")
        val today = java.time.LocalDate.of(2026, 11, 26)
        fun published(daysAgo: Long, hour: Int) = today.minusDays(daysAgo).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        val rows = listOf(episode("video").copy(publishedAt = published(0, 8), mimeType = BrinkYouTubeFeedUrl.MIME_TYPE),
            episode("old").copy(publishedAt = published(2, 9)), episode("early").copy(publishedAt = published(0, 4)),
            episode("future").copy(publishedAt = published(0, 20)), episode("latest").copy(publishedAt = published(0, 7)),
            episode("yesterday").copy(publishedAt = published(1, 23)))
        BrinkCatalogStore.save(context, listOf(show(rows)))
        val sample = BrinkCatalogStore.releasePreviews(context, "show", published(5, 0), published(0, 10), zone, 2) {}.toList()
        assertEquals(listOf("latest", "yesterday"), sample.map(Episode::id))
        assertTrue(sample.none(Episode::detailsLoaded))
    }

    @Test fun automaticDownloadsFindRecentEligibleRowsAcrossUnsortedArchivePages() {
        val archive = List(300) { index -> episode("episode-$index").copy(publishedAt = index.toLong()) }
        val ties = listOf(episode("first-tie"), episode("second-tie")).map { it.copy(publishedAt = 285) }
        BrinkCatalogStore.save(context, listOf(show(ties + archive)))
        var checkpoints = 0
        val candidates = BrinkDownloadAutomation.releaseCandidates(context, "show", 280L..290L, 3,
            setOf("episode-290"), setOf("episode-289"), { it == "episode-288" || it == "episode-287" || it == "episode-286" }) {
            checkpoints++
        }
        assertEquals(listOf("first-tie", "second-tie", "episode-285"), candidates.map(Episode::id))
        assertTrue(candidates.none(Episode::detailsLoaded))
        assertTrue(checkpoints > 10)
    }

    @Test fun browseKeysBackfillExistingCatalogAndFollowRefreshAndRecovery() {
        val old = episode("old").copy(publishedAt = 5)
        val latest = episode("latest").copy(publishedAt = 10)
        BrinkCatalogStore.save(context, listOf(show(listOf(latest, old))))
        context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { db ->
            assertEquals(2, db.delete("episode_browse_keys", null, null))
        }
        val revision = BrinkStorage.playbackRevision().library
        assertEquals(listOf(latest.id), BrinkCatalogStore.recentPreviews(context, "show", 8, false) {}.map { it.id })
        assertEquals(revision, BrinkStorage.playbackRevision().library)
        BrinkStorage.saveRecoveryPoint(context)

        val edited = latest.copy(title = "Edited title", publishedAt = 20, seasonNumber = 3, notesHtml = "Edited notes")
        BrinkCatalogStore.upsertShow(context, show(listOf(edited)))
        assertEquals(listOf(latest.id, old.id), BrinkCatalogStore.episodeIds(context, "show").toList())
        assertEquals(old.notesHtml, BrinkCatalogStore.episode(context, old.id)!!.notesHtml)
        val revised = BrinkCatalogStore.browseKeys(context, "show").first()
        assertEquals(edited.title, revised.title)
        assertEquals(edited.seasonNumber, revised.seasonNumber)
        assertEquals(listOf(edited.id), BrinkCatalogStore.recentPreviews(context, "show", 15, false) {}.map { it.id })

        BrinkStorage.recoverPreviousLibrary(context) { assertEquals(latest.title, BrinkCatalogStore.browseKeys(context, "show").first().title) }
        assertTrue(BrinkCatalogStore.recentPreviews(context, "show", 15, false) {}.isEmpty())
        assertEquals(latest.notesHtml, BrinkCatalogStore.episode(context, latest.id)!!.notesHtml)
    }

    @Test fun deepPreviewPagesSeekAcrossIdPagesAndShowsWithoutRescanningHeaders() {
        val smallShows = List(72) { index ->
            val id = "small-$index"
            show(listOf(episode("early-$index").copy(showId = id))).copy(id = id)
        }
        val largeShow = show(List(130) { index -> episode("deep-$index") })
        val empty = show(emptyList()).copy(id = "empty")
        val last = show(listOf(episode("last").copy(showId = "last-show"))).copy(id = "last-show")
        BrinkCatalogStore.save(context, smallShows + listOf(largeShow, empty, last))
        val expectedOrder = largeShow.episodes.map(Episode::id)
        assertEquals(expectedOrder, BrinkCatalogStore.load(context)!!.first { it.id == largeShow.id }.episodes.map(Episode::id))
        assertEquals(expectedOrder, BrinkCatalogStore.show(context, largeShow.id)!!.episodes.map(Episode::id))

        val first = BrinkCatalogStore.previewPage(context, -1, 1)
        assertEquals(listOf("early-0"), first.episodes.map(Episode::id))
        assertEquals(203, first.total)
        assertEquals(75, BrinkCatalogStore.lastPreviewDirectoryHeaderReads)

        val acrossIdPages = BrinkCatalogStore.previewPage(context, 72 + 127, 3)
        assertEquals(listOf("deep-127", "deep-128", "deep-129"), acrossIdPages.episodes.map(Episode::id))
        assertEquals(202, acrossIdPages.nextOffset)
        assertEquals(0, BrinkCatalogStore.lastPreviewDirectoryHeaderReads)

        val acrossShows = BrinkCatalogStore.previewPage(context, 201, 128)
        assertEquals(listOf("deep-129", "last"), acrossShows.episodes.map(Episode::id))
        assertEquals(acrossShows.total, acrossShows.nextOffset)
        assertEquals(0, BrinkCatalogStore.lastPreviewDirectoryHeaderReads)
        assertTrue(BrinkCatalogStore.previewPage(context, Int.MAX_VALUE).episodes.isEmpty())
    }

    @Test fun batchedPreviewsPreserveOversizedLegacyTextAndCheckFullBodyPresenceAtStartup() {
        val title = "a".repeat(99_999) + "😀" + "b".repeat(120_000)
        val oversized = episode("oversized").copy(title = title)
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("first"), oversized))))
        val loaded = BrinkCatalogStore.load(context)!!.single().episodes
        assertEquals(title, loaded[1].title)
        assertFalse(loaded[1].detailsLoaded)

        context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { db ->
            assertEquals(2, db.delete("records", "name LIKE 'catalog-v3/episode/%'", null))
        }
        BrinkCatalogStore.clearMemory()
        assertEquals(listOf("first", "oversized"), BrinkCatalogStore.showPreviewPage(context, "show", 0).episodes.map(Episode::id))
        val failure = assertThrows(IllegalStateException::class.java) { BrinkCatalogStore.load(context) }
        assertEquals("A saved episode body is missing", failure.message)
    }

    @Test fun previewDirectoryTracksCommitRollbackAndRecoveryGenerations() {
        fun assertPage(vararg expected: String) {
            val page = BrinkCatalogStore.previewPage(context, 0)
            assertEquals(expected.toList(), page.episodes.map(Episode::id))
            assertEquals(expected.size, page.total)
        }

        BrinkCatalogStore.save(context, listOf(show(listOf(episode("before")))))
        assertPage("before")
        BrinkStorage.saveRecoveryPoint(context)
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("after"), episode("added")))))
        assertPage("after", "added")
        assertEquals(1, BrinkCatalogStore.lastPreviewDirectoryHeaderReads)

        assertTrue(runCatching {
            BrinkStorage.transaction(context) {
                BrinkCatalogStore.save(context, listOf(show(listOf(episode("staged")))))
                assertPage("staged")
                error("Forced rollback")
            }
        }.isFailure)
        assertPage("after", "added")
        BrinkStorage.recoverPreviousLibrary(context) { assertPage("before") }
        assertPage("before")
    }

    @Test fun malformedEmptyIdPageFailsInsteadOfRetryingTheSameOffset() {
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("saved")))))
        val slot = context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { db ->
            db.rawQuery("SELECT value FROM records WHERE name LIKE 'catalog-v3/show/%'", null).use { row ->
                check(row.moveToFirst())
                JSONObject(row.getString(0)).getString("slot")
            }
        }
        BrinkStorage.write(context, "catalog-v3/ids/$slot/0", "[]")
        assertThrows(IllegalStateException::class.java) { BrinkCatalogStore.previewPage(context, 0) }
    }

    @Test fun targetedReleaseMergePreservesCurrentHeadersOtherShowsAndEveryOldEpisodeBody() {
        val old = episode("old", "<p>Full original notes</p>")
        val other = show(listOf(episode("other-episode").copy(showId = "other"))).copy(id = "other", title = "Other show")
        BrinkCatalogStore.save(context, listOf(show(listOf(old)), other))
        val before = requireNotNull(BrinkCatalogStore.show(context, "show"))
        assertFalse(before.episodes.single().detailsLoaded)
        assertEquals("", before.episodes.single().notesHtml)
        val current = requireNotNull(BrinkCatalogStore.load(context)).map { if (it.id == "show") it.copy(title = "Latest local metadata") else it }
        BrinkCatalogStore.save(context, current)
        BrinkCatalogStore.addReleases(context, before.copy(title = "Stale fetch metadata", episodes = listOf(episode("new"))))
        val target = requireNotNull(BrinkCatalogStore.show(context, "show"))
        assertEquals("Latest local metadata", target.title)
        assertEquals(setOf("new", "old"), target.episodes.map { it.id }.toSet())
        assertEquals(old.notesHtml, BrinkCatalogStore.episode(context, "old")!!.notesHtml)
        assertEquals(other.title, BrinkCatalogStore.show(context, "other")!!.title)
        assertEquals(other.episodes.single().notesHtml, BrinkCatalogStore.episode(context, "other-episode")!!.notesHtml)
        val revision = BrinkStorage.playbackRevision().library
        BrinkCatalogStore.addReleases(context, before)
        assertEquals(revision, BrinkStorage.playbackRevision().library)
        assertEquals(setOf("new", "old"), BrinkCatalogStore.show(context, "show")!!.episodes.map { it.id }.toSet())
    }

    @Test fun savingPreviewModelsNeverOverwritesFullNotesAndUnchangedWritesAreSkipped() {
        val full = episode("episode", "<p>Preserve all original notes</p>")
        BrinkCatalogStore.save(context, listOf(show(listOf(full))))
        val summaries = requireNotNull(BrinkCatalogStore.load(context))
        val before = BrinkStorage.playbackRevision().library
        BrinkCatalogStore.save(context, summaries)
        assertEquals(0, BrinkCatalogStore.lastSaveWrittenRows)
        assertEquals(before, BrinkStorage.playbackRevision().library)
        BrinkCatalogStore.save(context, listOf(summaries.single().copy(title = "New show title")))
        assertTrue("A header edit must not rewrite every episode", BrinkCatalogStore.lastSaveWrittenRows <= 3)
        BrinkCatalogStore.clearMemory()
        assertEquals(full.notesHtml, BrinkCatalogStore.episode(context, full.id)!!.notesHtml)
        assertEquals("New show title", BrinkCatalogStore.load(context)!!.single().title)
    }

    @Test fun aLargeLegacyDatabaseRowIsStreamedIntoIndividualRowsAndRetainedAsMigrationInput() {
        val file = File(context.filesDir, "catalog-v2.json")
        // More than a CursorWindow and a normal show-sized blob; emitted one frame at a time.
        val body = "saved notes 😀 ".repeat(600)
        file.bufferedWriter().use { output ->
            output.write("[{\"episodes\":[") // Header deliberately follows episodes.
            repeat(350) { index ->
                if (index > 0) output.write(",")
                output.write(BrinkCatalogCodec.episode(episode("legacy-$index", body)).toString())
            }
            output.write("],\"id\":\"show\",\"title\":\"Legacy show\"}]")
        }
        val bytes = file.length()
        assertTrue(bytes > 2_000_000)
        // Construct the old database format as a fixture. Production migration never readText's it.
        val expectedChars = file.bufferedReader().use { reader ->
            val oldRecord = reader.readText()
            BrinkStorage.write(context, "catalog", oldRecord)
            oldRecord.length
        }
        val loaded = requireNotNull(BrinkCatalogStore.load(context)).single()
        assertEquals(350, loaded.episodes.size)
        assertEquals("legacy-0", loaded.episodes.first().id); assertEquals("legacy-349", loaded.episodes.last().id)
        assertTrue(loaded.episodes.all { !it.detailsLoaded && it.notesHtml.isEmpty() })
        assertEquals(body, BrinkCatalogStore.episode(context, "legacy-349")!!.notesHtml)
        assertTrue(file.exists()); assertEquals(bytes, file.length())
        BrinkStorage.recordReader(context, "catalog")!!.use { reader ->
            val buffer = CharArray(4096)
            var chars = 0
            while (true) { val read = reader.read(buffer); if (read < 0) break; chars += read }
            assertEquals(expectedChars, chars)
        }
    }

    @Test fun corruptMigrationCannotPublishHalfALibraryOrOverwriteItsInput() {
        val raw = "[" + BrinkCatalogCodec.legacyShow(show(listOf(episode("good")))).toString() + ",{\"id\":\"broken\",\"episodes\":[{}]}]"
        BrinkStorage.write(context, "catalog", raw)
        assertTrue(runCatching { BrinkCatalogStore.load(context) }.isFailure)
        assertFalse(BrinkStorage.hasRecord(context, "catalog-v3/root"))
        assertEquals(raw, BrinkStorage.read(context, "catalog"))
        assertTrue(runCatching { BrinkCatalogStore.save(context, emptyList()) }.isFailure)
    }

    @Test fun aFailedReplacementRollsBackHeadersBodiesAndMembershipIndexesTogether() {
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("before")))))
        assertTrue(runCatching {
            BrinkStorage.transaction(context) {
                BrinkCatalogStore.save(context, listOf(show(listOf(episode("after")))))
                error("Interrupted replacement")
            }
        }.isFailure)
        BrinkCatalogStore.clearMemory()
        assertEquals(listOf("before"), BrinkCatalogStore.load(context)!!.single().episodes.map { it.id })
        assertTrue(BrinkCatalogStore.containsEpisode(context, "before"))
        assertFalse(BrinkCatalogStore.containsEpisode(context, "after"))
    }

    @Test fun resolvingLikedEpisodeOwnersSkipsMissingEpisodesAndKeepsMultipleLikesFromOneShow() {
        val first = show(listOf(episode("liked-1"), episode("liked-2")))
        val second = show(listOf(episode("liked-3").copy(showId = "other")))
            .copy(id = "other", feedUrl = "https://example.com/other")
        BrinkCatalogStore.save(context, listOf(first, second))
        val liked = linkedSetOf("liked-1", "missing", "liked-3", "liked-2")

        assertEquals(listOf("show", "other", "show"), BrinkCatalogStore.episodeShowIds(context, liked) {}.toList())
    }

    @Test fun aMissingStructuredManifestNeverSilentlyReloadsTheOlderLegacyInput() {
        BrinkStorage.write(context, "catalog", JSONArray().put(BrinkCatalogCodec.legacyShow(show(listOf(episode("old"))))).toString())
        BrinkCatalogStore.load(context)
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("new")))))
        context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { db ->
            db.delete("records", "name = ?", arrayOf("catalog-v3/root"))
        }
        BrinkCatalogStore.clearMemory()
        assertTrue(runCatching { BrinkCatalogStore.load(context) }.isFailure)
        assertTrue(BrinkStorage.hasCatalogRecords(context))
        assertTrue(runCatching { BrinkCatalogStore.save(context, emptyList()) }.isFailure)
    }

    @Test fun sqlRecoverySnapshotsSwapIncrementalCatalogsWithoutEmbeddingTheirBodiesInTheMarker() {
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("before", "Old notes")))))
        BrinkStorage.transaction(context) {
            BrinkStorage.saveRecoveryPoint(context)
            BrinkCatalogStore.save(context, listOf(show(listOf(episode("after", "New notes")))))
        }
        val marker = BrinkStorage.read(context, "pre-restore")!!
        assertTrue(marker.length < 100); assertEquals("recovery_records", JSONObject(marker).getString("storage"))
        BrinkStorage.recoverPreviousLibrary(context) { BrinkCatalogStore.load(context) }
        assertEquals("Old notes", BrinkCatalogStore.episode(context, "before")!!.notesHtml)
        assertFalse(BrinkCatalogStore.containsEpisode(context, "after"))
        BrinkStorage.recoverPreviousLibrary(context) { BrinkCatalogStore.load(context) }
        assertEquals("New notes", BrinkCatalogStore.episode(context, "after")!!.notesHtml)
    }

    @Test fun oldEscapedRecoveryStringsRemainCompatibleAcrossUnicodeChunkBoundaries() {
        val expected = "x".repeat(99_999) + "😀\nquoted\"backslash\\tail"
        val legacy = JSONObject().put("text", expected).put("catalog", JSONArray().put(BrinkCatalogCodec.legacyShow(show(listOf(episode("legacy"))))).toString())
        BrinkStorage.write(context, "pre-restore", legacy.toString())
        BrinkStorage.write(context, "text", "Current")
        BrinkStorage.recoverPreviousLibrary(context) { BrinkCatalogStore.load(context) }
        assertEquals(expected, BrinkStorage.read(context, "text"))
        assertEquals("legacy", BrinkCatalogStore.load(context)!!.single().episodes.single().id)
    }

    @Test fun recordReaderPreservesSupplementaryUnicodeWithoutBuildingTheWholeRecord() {
        val expected = "a".repeat(99_999) + "😀" + "b".repeat(100_001) + "🧭"
        BrinkStorage.write(context, "stream-fixture", expected)
        BrinkStorage.recordReader(context, "stream-fixture")!!.use { reader ->
            val buffer = CharArray(777)
            val result = StringBuilder()
            while (true) { val count = reader.read(buffer); if (count < 0) break; result.append(buffer, 0, count) }
            assertEquals(expected, result.toString())
        }
    }
    @Test fun repeatedReplacementsAndRemovalsCollectOnlyUnreachableActiveRows() {
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("original", "Keep recovery notes")))))
        BrinkStorage.write(context, "catalog", "Retained legacy migration input")
        BrinkStorage.saveRecoveryPoint(context)
        val boundedCount = BrinkStorage.catalogRecordCount(context)
        repeat(6) { number ->
            BrinkCatalogStore.replace(context) { writer ->
                val target = writer.beginShow()
                target.episode(BrinkCatalogCodec.episode(episode("replacement-$number")))
                target.finish(BrinkCatalogCodec.header(show(emptyList())))
            }
            assertEquals(boundedCount, BrinkStorage.catalogRecordCount(context))
            assertFalse(BrinkCatalogStore.containsEpisode(context, "original"))
        }
        BrinkCatalogStore.save(context, emptyList())
        assertEquals(1L, BrinkStorage.catalogRecordCount(context)) // Empty root, no old slots/pages/indexes.
        assertEquals("Retained legacy migration input", BrinkStorage.read(context, "catalog"))
        BrinkStorage.recoverPreviousLibrary(context) { BrinkCatalogStore.load(context) }
        assertEquals("Keep recovery notes", BrinkCatalogStore.episode(context, "original")!!.notesHtml)
        val restored = BrinkCatalogStore.load(context)!!
        BrinkCatalogStore.save(context, listOf(restored.single().copy(title = "Recovered header edit")))
        assertEquals(boundedCount, BrinkStorage.catalogRecordCount(context))
        assertTrue(BrinkCatalogStore.lastSaveWrittenRows <= 3)
    }

    @Test fun addReleasesAndRemoveLocalEpisodesStayOnSingleShowSlot() {
        val other = Show("other", "Other", "Publisher", "News", "About", R.drawable.vergecast,
            listOf(episode("other-1").copy(showId = "other")), "https://example.com/other")
        val localShow = Show("local-files", "Files", "Local", "Files", "", R.drawable.vergecast,
            listOf(episode("local-1").copy(showId = "local-files"), episode("local-2").copy(showId = "local-files")), "")
        val initial = show(listOf(episode("existing-1")))
        BrinkCatalogStore.save(context, listOf(initial, other, localShow))
        val before = BrinkCatalogStore.fullReplacements
        BrinkCatalogStore.addReleases(context, initial.copy(episodes = listOf(episode("existing-1"), episode("added-1"))))
        assertEquals(before, BrinkCatalogStore.fullReplacements)
        assertEquals(setOf("existing-1", "added-1"), BrinkCatalogStore.episodeIds(context, "show").toSet())
        assertEquals(listOf("other-1"), BrinkCatalogStore.episodeIds(context, "other").toList())
        BrinkCatalogStore.removeLocalEpisodes(context, setOf("local-1"))
        assertEquals(before, BrinkCatalogStore.fullReplacements)
        assertEquals(listOf("local-2"), BrinkCatalogStore.episodeIds(context, "local-files").toList())
        assertNull(BrinkCatalogStore.episode(context, "local-1"))
        assertEquals(listOf("other-1"), BrinkCatalogStore.episodeIds(context, "other").toList())
    }

    @Test fun forEachOwnedEpisodeSkipsExcludedIdsBeforeReadingRecords() {
        val kept = episode("kept")
        val skipped = episode("skipped")
        BrinkCatalogStore.save(context, listOf(show(listOf(kept, skipped))))
        // Corrupt the excluded episode's index so any read or JSON parse would throw.
        BrinkStorage.write(context, "catalog-v3/index/" + BrinkDigests.sha256Hex("skipped"), "not-json")
        val visited = mutableListOf<String>()
        BrinkCatalogStore.forEachOwnedEpisode(context, "show", include = { it == "kept" }) {
            visited += it.getString("id")
        }
        assertEquals(listOf("kept"), visited)
    }

    @Test fun oversizedLegacyEntityFailsClosedBeforeBuildingAnUnboundedJsonToken() {
        val input = File(context.filesDir, "catalog-v2.json")
        input.bufferedWriter().use { output ->
            output.write("[{\"id\":\"show\",\"title\":\"Show\",\"episodes\":[{\"id\":\"huge\",\"showId\":\"show\",\"title\":\"Huge\",\"audio\":\"https://example.com/audio.mp3\",\"notesHtml\":\"")
            repeat(600) { output.write("x".repeat(1024)) }
            output.write("\"}]}]")
        }
        val bytes = input.length()
        assertTrue(runCatching { BrinkCatalogStore.load(context) }.isFailure)
        assertFalse(BrinkStorage.hasRecord(context, "catalog-v3/root"))
        assertTrue(input.exists()); assertEquals(bytes, input.length())
    }

    @Test fun deeplyNestedLegacyMetadataFailsClosedWithoutAStackOverflow() {
        val original = "[{\"id\":\"show\",\"title\":\"Show\",\"unknown\":" + "[".repeat(40) + "0" + "]".repeat(40) + ",\"episodes\":[]}]"
        BrinkStorage.write(context, "catalog", original)
        assertTrue(runCatching { BrinkCatalogStore.load(context) }.exceptionOrNull() is IllegalStateException)
        assertFalse(BrinkStorage.hasRecord(context, "catalog-v3/root"))
        assertEquals(original, BrinkStorage.read(context, "catalog"))
    }

}

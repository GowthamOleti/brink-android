package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDownloadManager
import java.net.URI
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkDownloadManagementTest {
    private lateinit var context: Context
    private fun episode(id: String) = Episode(id, "show", id, "Show", "not retained", "https://example.invalid/$id.mp3", 60, "", 0)
    // Download requests queue BrinkDownloadAutomation.requestRun on the process-wide persistence thread. Its
    // reconcile builds BrinkDownloads with the test's Application. If it outlives the test, it reopens the shared
    // library database and wipes the next test's ownership with a stale installation token. Drain it at both
    // edges before resetting storage.
    private fun drainPersistence() { BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS) }
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        drainPersistence()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-downloads").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        BrinkDownloadPlaybackProtection.update(emptySet())
    }
    @After fun teardown() { BrinkDownloadPlaybackProtection.update(emptySet()); drainPersistence(); BrinkStorage.closeForTests() }
    private fun status(downloads: BrinkDownloads, id: String, status: Int) {
        val row = downloads.lookup(id)!!
        val request = Shadows.shadowOf(context.getSystemService(DownloadManager::class.java)).getRequest(row.downloadId)
        Shadow.extract<ShadowDownloadManager.ShadowRequest>(request).setStatus(status)
    }
    @Test fun playbackLookupObservesRemovedAndReplacedDownloadOwnership() {
        val playback = BrinkDownloads(context)
        val writer = BrinkDownloads(context)
        val episode = episode("a")
        assertNull(playback.completedCopy(episode.id))
        writer.request(episode)
        val first = requireNotNull(playback.lookup(episode.id)).downloadId
        assertNull(playback.completedCopy(episode.id))
        writer.remove(episode.id)
        assertNull(playback.lookup(episode.id))
        writer.request(episode)
        assertNotEquals(first, requireNotNull(playback.lookup(episode.id)).downloadId)
    }
    @Test fun manualTransfersWaitInBoundedQueueAndCompletionFreesOnlyOneSlot() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode("a")); status(downloads, "a", DownloadManager.STATUS_RUNNING)
        downloads.request(episode("b"))
        if (!downloads.lookup("b")!!.pendingSlot) status(downloads, "b", DownloadManager.STATUS_RUNNING)
        downloads.request(episode("c"))
        assertTrue(downloads.lookup("c")!!.pendingSlot)
        status(downloads, "a", DownloadManager.STATUS_FAILED)
        assertEquals(1, downloads.drainPending(BrinkStorage.restoreEpoch()))
        assertFalse(downloads.lookup("b")!!.pendingSlot)
        assertFalse(BrinkStorage.preferences(context, "brink-downloads").getString("pending", "")!!.contains("not retained"))
    }
    @Test
    @Config(shadows = [ReportedDownloadReasons::class])
    fun explicitWifiOverrideTakesItsFreedSlotAheadOfYoungerWaitingRequests() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode("first"), automatic = true, unmeteredOnly = true)
        status(downloads, "first", DownloadManager.STATUS_PAUSED)
        val original = downloads.lookup("first")!!.downloadId
        // Fill the second OS slot on normal-memory profiles; constrained devices have only one.
        if (club.cred.brink.thirdparty.PocketCastsDownloadAdmission.concurrentTransfers(BrinkDeviceProfile.from(context).constrained) == 2) {
            downloads.request(episode("other")); status(downloads, "other", DownloadManager.STATUS_RUNNING)
        }
        downloads.request(episode("younger"))
        assertTrue(downloads.lookup("younger")!!.pendingSlot)
        assertTrue(downloads.downloadNow(episode("first")))
        val replaced = downloads.lookup("first")!!
        assertFalse(replaced.pendingSlot); assertNotEquals(original, replaced.downloadId)
        assertTrue(downloads.lookup("younger")!!.pendingSlot)
        assertFalse(downloads.snapshot().getValue("first").automatic)
        val request = Shadows.shadowOf(context.getSystemService(DownloadManager::class.java)).getRequest(replaced.downloadId)
        assertTrue(Shadow.extract<ShadowDownloadManager.ShadowRequest>(request).allowedOverMetered)
    }

    @Test
    @Config(shadows = [ReportedDownloadReasons::class])
    fun redirectRecoveryReplacesTheOwnedTransferOnceAndKeepsThePublisherSource() {
        val downloads = BrinkDownloads(context)
        val episode = episode("redirect")
        // Real DownloadManager IDs are positive. The shadow allocates 0 for its first row.
        downloads.request(episode("seed"))
        downloads.remove("seed")
        downloads.setMetered(false)
        downloads.request(episode)
        status(downloads, episode.id, DownloadManager.STATUS_FAILED)
        val first = requireNotNull(downloads.lookup(episode.id)).downloadId
        val plan = requireNotNull(downloads.redirectPlan(first))
        assertEquals(episode.audio, plan.episode.audio)
        assertFalse(plan.allowedOverMetered)
        val cdn = URI("https://cdn.example.invalid/episode.mp3?token=temporary")
        assertTrue(downloads.recoverRedirect(plan, cdn))
        val retry = requireNotNull(downloads.lookup(episode.id)).downloadId
        assertNotEquals(first, retry)
        val manager = Shadows.shadowOf(context.getSystemService(DownloadManager::class.java))
        val request = Shadow.extract<ShadowDownloadManager.ShadowRequest>(manager.getRequest(retry))
        assertEquals(cdn.toString(), request.uri.toString())
        assertFalse(request.allowedOverMetered)
        status(downloads, episode.id, DownloadManager.STATUS_FAILED)
        assertNull(downloads.redirectPlan(retry))
        assertTrue(downloads.recoverRedirect(plan, cdn))
        assertEquals(retry, downloads.lookup(episode.id)?.downloadId)
        val saved = BrinkStorage.preferences(context, "brink-downloads").getString("sources", "{}").orEmpty()
        assertEquals(episode.audio, JSONObject(saved).getJSONObject(episode.id).getString("audio"))
        assertFalse(saved.contains("token=temporary"))
    }

    /** Robolectric's stock DownloadManager shadow omits the reason column value. */
    @org.robolectric.annotation.Implements(DownloadManager::class)
    class ReportedDownloadReasons : ShadowDownloadManager() {
        @org.robolectric.annotation.Implementation
        override fun query(query: DownloadManager.Query): android.database.Cursor? {
            val cursor = super.query(query) ?: return null
            return object : android.database.CursorWrapper(cursor) {
                override fun getInt(columnIndex: Int): Int {
                    if (columnIndex != getColumnIndex(DownloadManager.COLUMN_REASON)) return super.getInt(columnIndex)
                    return when (super.getInt(getColumnIndex(DownloadManager.COLUMN_STATUS))) {
                        DownloadManager.STATUS_PAUSED -> DownloadManager.PAUSED_QUEUED_FOR_WIFI
                        DownloadManager.STATUS_FAILED -> DownloadManager.ERROR_TOO_MANY_REDIRECTS
                        else -> super.getInt(columnIndex)
                    }
                }
            }
        }
    }
    @Test fun stoppingActiveIncludesWaitingSlotsAndSuppressesAutomaticRecreation() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode("a")); status(downloads, "a", DownloadManager.STATUS_RUNNING)
        downloads.request(episode("b")); if (!downloads.lookup("b")!!.pendingSlot) status(downloads, "b", DownloadManager.STATUS_RUNNING)
        downloads.request(episode("c"))
        val result = downloads.manage(BrinkDownloadManagementAction.CancelActive)
        assertEquals(3, result.processed); assertEquals(0, result.remaining)
        assertTrue(downloads.snapshot().isEmpty()); assertTrue(downloads.isAutoSuppressed("c"))
    }
    @Test fun explicitRetryPromotesAutomaticFailureAndClearFailedDoesNotRetry() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode("a"), automatic = true); status(downloads, "a", DownloadManager.STATUS_FAILED)
        val first = downloads.lookup("a")!!.downloadId
        assertEquals(1, downloads.manage(BrinkDownloadManagementAction.RetryFailed).processed)
        assertNotEquals(first, downloads.lookup("a")!!.downloadId)
        assertFalse(downloads.snapshot().getValue("a").automatic)
        status(downloads, "a", DownloadManager.STATUS_FAILED)
        assertEquals(1, downloads.manage(BrinkDownloadManagementAction.ClearFailed).processed)
        assertNull(downloads.lookup("a"))
    }
    @Test fun playbackQueueDoesNotPreventCancellingNetworkTransfers() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode("a")); status(downloads, "a", DownloadManager.STATUS_RUNNING)
        BrinkDownloadPlaybackProtection.update(setOf("a"))
        BrinkPlaybackStore(context).save(PlaybackSnapshot(queue = listOf("a")))
        downloads.remove("a"); assertNull(downloads.lookup("a"))
    }
    @Test fun archivedAutomaticRequestsFailClosedButManualRequestsUnarchive() {
        val store = BrinkArchiveStore(context); store.archive(listOf("a"))
        val downloads = BrinkDownloads(context)
        downloads.request(episode("a"), automatic = true); assertNull(downloads.lookup("a"))
        downloads.request(episode("a")); assertFalse(store.isArchived("a")); assertNotNull(downloads.lookup("a"))
    }
    @Test fun restoreOwnershipDropsLogicalQueueAndMakesExistingFilesManual() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode("a"), automatic = true); status(downloads, "a", DownloadManager.STATUS_RUNNING)
        downloads.request(episode("b")); if (!downloads.lookup("b")!!.pendingSlot) status(downloads, "b", DownloadManager.STATUS_RUNNING)
        downloads.request(episode("c")); assertTrue(downloads.hasPending())
        downloads.resetAutomaticOwnership(); assertFalse(downloads.hasPending()); assertTrue(downloads.automaticIds().isEmpty())
    }
    @Test fun managementCursorContinuesAfterDeletingFirstThirtyTwoRows() {
        val downloads = BrinkDownloads(context)
        repeat(40) { index -> val id = "item-%02d".format(index); downloads.request(episode(id)); status(downloads, id, DownloadManager.STATUS_FAILED) }
        val first = downloads.manage(BrinkDownloadManagementAction.ClearFailed, 100)
        assertEquals(32, first.processed); assertEquals(8, first.remaining)
        val second = downloads.manage(BrinkDownloadManagementAction.ClearFailed)
        assertEquals(8, second.processed); assertEquals(0, second.remaining)
        assertTrue(downloads.snapshot().isEmpty())
    }
    @Test fun chargingConstraintRequiresObservedChargingAndIsOptionalForManualWork() {
        assertTrue(BrinkDownloadConstraints.chargingAllowed(context, false))
        context.sendStickyBroadcast(android.content.Intent(android.content.Intent.ACTION_BATTERY_CHANGED)
            .putExtra(android.os.BatteryManager.EXTRA_STATUS, android.os.BatteryManager.BATTERY_STATUS_DISCHARGING))
        assertFalse(BrinkDownloadConstraints.chargingAllowed(context, true))
        context.sendStickyBroadcast(android.content.Intent(android.content.Intent.ACTION_BATTERY_CHANGED)
            .putExtra(android.os.BatteryManager.EXTRA_STATUS, android.os.BatteryManager.BATTERY_STATUS_CHARGING))
        assertTrue(BrinkDownloadConstraints.chargingAllowed(context, true))
    }
    @Test fun playlistAdmissionRechecksDeletedAndEditedManualMembership() {
        val native = BrinkStorage.preferences(context, "brink-native")
        native.edit().putString("playlists", "[{\"episodes\":[\"a\"],\"id\":\"list\"}]").commit()
        assertTrue(BrinkDownloadPlaylistCandidates.contains(context, "manual:list", "a"))
        native.edit().putString("playlists", "[{\"id\":\"list\",\"episodes\":[\"b\"]}]").commit()
        assertFalse(BrinkDownloadPlaylistCandidates.contains(context, "manual:list", "a"))
        native.edit().putString("playlists", "[]").commit()
        assertFalse(BrinkDownloadPlaylistCandidates.contains(context, "manual:list", "a"))
    }
    @Test fun playlistAdmissionRechecksLatestSmartRulesAndFollowedScopeUsingOnePreview() {
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", 0, listOf(episode("a")))))
        val native = BrinkStorage.preferences(context, "brink-native")
        native.edit().putStringSet("followed", setOf("show")).commit()
        val store = BrinkCollectionsStore(context)
        store.save(BrinkCollections(smartPlaylists = listOf(BrinkSmartPlaylist("smart", "Smart", BrinkSmartRules()))))
        assertTrue(BrinkDownloadPlaylistCandidates.contains(context, "smart:smart", "a"))
        store.save(BrinkCollections(smartPlaylists = listOf(BrinkSmartPlaylist("smart", "Smart", BrinkSmartRules(likedOnly = true)))))
        assertFalse(BrinkDownloadPlaylistCandidates.contains(context, "smart:smart", "a"))
        native.edit().putStringSet("liked", setOf("a")).commit()
        assertTrue(BrinkDownloadPlaylistCandidates.contains(context, "smart:smart", "a"))
        native.edit().putStringSet("followed", emptySet()).commit()
        assertFalse(BrinkDownloadPlaylistCandidates.contains(context, "smart:smart", "a"))
        store.save(BrinkCollections())
        assertFalse(BrinkDownloadPlaylistCandidates.contains(context, "smart:smart", "a"))
    }
    @Test fun settingsCodecRoundTripsNewConstraintsWithoutChangingLegacyDefaults() {
        assertEquals(BrinkDownloadAutomationSettings(), BrinkDownloadAutomationCodec.decode(JSONObject()))
        val settings = BrinkDownloadAutomationSettings(perShowLimit = 10, enabled = false, onlyWhenCharging = true,
            playlistIds = setOf("manual:a", "smart:b"), autoDownloadOnFollow = true)
        assertEquals(settings, BrinkDownloadAutomationCodec.decode(BrinkDownloadAutomationCodec.encode(settings)))
        assertEquals(2, BrinkShowPreferences.decode(JSONObject().put("autoDownloadLimit", 2)).autoDownloadLimit)
        assertNull(BrinkShowPreferences.decode(JSONObject()).autoDownloadLimit)
    }
    @Test fun settingsCodecRejectsCoercedBooleansFractionalLimitsAndDuplicateSelections() {
        listOf(JSONObject().put("enabled", "false"), JSONObject().put("perShowLimit", 1.5),
            JSONObject("{\"playlistIds\":[\"manual:a\",\"manual:a\"]}"), JSONObject().put("perShowLimit", 4)).forEach { json ->
            assertTrue(runCatching { BrinkDownloadAutomationCodec.decode(json) }.isFailure)
        }
        assertTrue(runCatching { BrinkShowPreferences.decode(JSONObject().put("autoDownloadLimit", 2.5)) }.isFailure)
    }
    @Test fun fairRotationPassesProtectedPrefixAndManagementChunksAreBounded() {
        val ids = (0 until 100).map { "%03d".format(it) }
        assertEquals(ids.take(32), BrinkDownloadManagementPolicy.page(ids, "", 100))
        assertEquals(ids.drop(32).take(32), BrinkDownloadManagementPolicy.page(ids, "031"))
        assertEquals(listOf("098", "099", "000", "001"), BrinkDownloadManagementPolicy.rotating(ids, 98, 4))
    }
    @Test fun deletePlayedNeverMatchesFailedOrActiveAndDeleteAllMeansOfflineCopies() {
        assertTrue(BrinkDownloadManagementPolicy.matches(BrinkDownloadManagementAction.DeletePlayed, DownloadManager.STATUS_SUCCESSFUL, false, true))
        assertFalse(BrinkDownloadManagementPolicy.matches(BrinkDownloadManagementAction.DeletePlayed, DownloadManager.STATUS_SUCCESSFUL, false, false))
        assertFalse(BrinkDownloadManagementPolicy.matches(BrinkDownloadManagementAction.DeleteAll, DownloadManager.STATUS_RUNNING, false, true))
        assertTrue(BrinkDownloadManagementPolicy.matches(BrinkDownloadManagementAction.CancelActive, DownloadManager.STATUS_PENDING, true, false))
    }
}

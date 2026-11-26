package club.cred.brink

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Host-side SQLite/storage tests. No Brink application, activity, service or UI is started. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkStorageTest {
    private lateinit var context: Context
    private val families = listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads")

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        drainBrinkPersistence()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        families.forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        File(context.filesDir, "catalog-v2.json").delete()
    }

    @After fun tearDown() {
        drainBrinkPersistence()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
    }

    @Test fun smallAndMultiChunkRecordsKeepTheirExactText() {
        val text = "a".repeat(99_999) + "😀" + "b".repeat(100_005)
        BrinkStorage.write(context, "catalog-v3/test-small", "😀")
        BrinkStorage.write(context, "catalog-v3/test-large", text)
        assertEquals("😀", BrinkStorage.read(context, "catalog-v3/test-small"))
        assertEquals(text, BrinkStorage.read(context, "catalog-v3/test-large"))
        assertNull(BrinkStorage.read(context, "catalog-v3/test-missing"))
    }

    @Test fun migratesTypedPreferencesAndCatalogWithoutDestroyingLegacyInputs() {
        val legacy = context.getSharedPreferences("brink-native", Context.MODE_PRIVATE)
        assertTrue(legacy.edit().putString("name", "Listener").putBoolean("haptics", false)
            .putInt("count", 7).putLong("position", 9_876_543_210L).putFloat("speed", 1.25f)
            .putStringSet("followed", setOf("one", "two")).putBoolean("restoring", true).commit())
        families.drop(1).forEach { family ->
            context.getSharedPreferences(family, Context.MODE_PRIVATE).edit().putString("legacy", family).commit()
        }
        val catalog = File(context.filesDir, "catalog-v2.json").apply { writeText("[{\"id\":\"show\",\"title\":\"Show\",\"episodes\":[]}]") }

        BrinkStorage.initialize(context)
        val migrated = BrinkStorage.preferences(context, "brink-native")
        assertEquals("Listener", migrated.getString("name", null))
        assertFalse(migrated.getBoolean("haptics", true))
        assertEquals(7, migrated.getInt("count", 0))
        assertEquals(9_876_543_210L, migrated.getLong("position", 0))
        assertEquals(1.25f, migrated.getFloat("speed", 0f), 0f)
        assertEquals(setOf("one", "two"), migrated.getStringSet("followed", null))
        assertFalse(migrated.contains("restoring"))
        families.drop(1).forEach { family ->
            assertEquals(family, BrinkStorage.preferences(context, family).getString("legacy", null))
        }
        assertNull(BrinkStorage.read(context, "catalog")) // File migration is deferred and streamed.
        assertEquals("show", BrinkCatalogStore.load(context)!!.single().id)
        assertTrue(catalog.exists())
        assertEquals("Listener", legacy.getString("name", null))
        assertTrue(legacy.getBoolean("restoring", false))
    }

    @Test fun reopenedDatabaseDoesNotImportLegacyPreferencesAgain() {
        val legacy = context.getSharedPreferences("brink-native", Context.MODE_PRIVATE)
        legacy.edit().putString("name", "Before migration").commit()
        BrinkStorage.initialize(context)
        BrinkStorage.preferences(context, "brink-native").edit().putString("name", "Current library").commit()
        legacy.edit().putString("name", "Stale legacy write").putString("extra", "Must not appear").commit()

        BrinkStorage.closeForTests()
        BrinkStorage.initialize(context)
        val reopened = BrinkStorage.preferences(context, "brink-native")
        assertEquals("Current library", reopened.getString("name", null))
        assertFalse(reopened.contains("extra"))
    }

    @Test fun exceptionsAtEveryReplacementBoundaryRollbackAllFamiliesAndRecoveryPoint() {
        BrinkStorage.initialize(context)
        families.forEach { family -> BrinkStorage.preferences(context, family).edit().putString("generation", "old").commit() }
        BrinkStorage.write(context, "catalog", "old catalog")
        BrinkStorage.write(context, "playback", "old playback")
        val names = families + listOf("catalog", "playback")
        val original = names.associateWith { BrinkStorage.read(context, it) }

        for (boundary in names.indices) {
            val result = runCatching {
                BrinkStorage.transaction(context) {
                    BrinkStorage.saveRecoveryPoint(context)
                    names.forEachIndexed { index, family ->
                        if (family in families) BrinkStorage.preferences(context, family).edit().putString("generation", "new").commit()
                        else BrinkStorage.write(context, family, "new $family")
                        if (index == boundary) throw InterruptedReplacement()
                    }
                }
            }
            assertTrue(result.exceptionOrNull() is InterruptedReplacement)
            assertFalse(BrinkStorage.hasRecoveryPoint(context))
            names.forEach { name -> assertEquals("Boundary $boundary, family $name", original[name], BrinkStorage.read(context, name)) }
            // A fresh connection must see the same fully rolled-back generation.
            BrinkStorage.closeForTests()
            BrinkStorage.initialize(context)
            names.forEach { name -> assertEquals(original[name], BrinkStorage.read(context, name)) }
        }
    }

    @Test fun successfulReplacementCanRecoverThePreviousLibraryAfterReopen() {
        BrinkStorage.initialize(context)
        BrinkStorage.preferences(context, "brink-native").edit().putString("name", "Original").commit()
        BrinkStorage.preferences(context, "brink-progress").edit().putLong("total", 1234).commit()
        BrinkStorage.write(context, "catalog", "original catalog")
        BrinkStorage.write(context, "playback", "original queue")

        BrinkStorage.transaction(context) {
            BrinkStorage.saveRecoveryPoint(context)
            BrinkStorage.preferences(context, "brink-native").edit().putString("name", "Restored").commit()
            BrinkStorage.preferences(context, "brink-progress").edit().putLong("total", 9999).commit()
            BrinkStorage.write(context, "catalog", "restored catalog")
            BrinkStorage.write(context, "playback", "restored queue")
        }
        BrinkStorage.closeForTests()
        BrinkStorage.initialize(context)
        assertEquals("Restored", BrinkStorage.preferences(context, "brink-native").getString("name", null))
        assertTrue(BrinkStorage.hasRecoveryPoint(context))

        BrinkStorage.recoverPreviousLibrary(context)
        assertEquals("Original", BrinkStorage.preferences(context, "brink-native").getString("name", null))
        assertEquals(1234L, BrinkStorage.preferences(context, "brink-progress").getLong("total", 0))
        assertEquals("original catalog", BrinkStorage.read(context, "catalog"))
        assertEquals("original queue", BrinkStorage.read(context, "playback"))
        // Recovery itself keeps the replaced generation as a new recovery point.
        BrinkStorage.recoverPreviousLibrary(context)
        assertEquals("Restored", BrinkStorage.preferences(context, "brink-native").getString("name", null))
        assertEquals("restored queue", BrinkStorage.read(context, "playback"))
    }

    @Test fun failedTransactionNeverNotifiesListenersOrLeaksItsKeysIntoNextCommit() {
        BrinkStorage.initialize(context)
        val prefs = BrinkStorage.preferences(context, "brink-native")
        val changed = mutableListOf<String?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> changed.add(key) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            assertTrue(runCatching {
                BrinkStorage.transaction(context) {
                    prefs.edit().putString("aborted", "discard").commit()
                    throw InterruptedReplacement()
                }
            }.isFailure)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(changed.isEmpty())
            assertFalse(prefs.contains("aborted"))

            BrinkStorage.transaction(context) {
                prefs.edit().putString("committed", "keep").commit()
                assertTrue("Listeners must wait for the outer transaction", changed.isEmpty())
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("committed"), changed)
        } finally { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    @Test fun progressRetainsOldResumeAcrossDatabaseReopenAndHistoryClear() {
        val progress = BrinkProgress(context)
        repeat(501) { progress.record("episode-$it", 30_000L + it, 100) }
        assertEquals(500, progress.snapshot().history.size)
        assertEquals(30_000L, progress.position("episode-0"))
        BrinkStorage.closeForTests()

        val reopened = BrinkProgress(context)
        assertEquals(30_000L, reopened.position("episode-0"))
        reopened.clearHistory()
        assertTrue(reopened.snapshot().history.isEmpty())
        assertEquals(30_000L, reopened.position("episode-0"))
        reopened.markCompleted("episode-0", true)
        assertEquals(0L, reopened.position("episode-0"))
        reopened.replay("episode-0")
        reopened.record("episode-0", 1500, 100)
        BrinkStorage.closeForTests()
        assertEquals(1500L, BrinkProgress(context).position("episode-0"))
    }

    @Test fun corruptCatalogWithoutRecoveryNeverFallsBackToStarterShowsOrGetsOverwritten() {
        BrinkStorage.write(context, "catalog", "damaged catalog")
        val repository = BrinkRepository(context)
        assertTrue(runCatching { repository.cachedShows() }.isFailure)
        assertTrue(runCatching { repository.saveShows(emptyList()) }.isFailure)
        assertEquals("damaged catalog", BrinkStorage.read(context, "catalog"))
    }

    @Test fun lastGoodCatalogRecoversWhilePreservingDamagedBytes() {
        val repository = BrinkRepository(context)
        val show = Show("show", "Show", "Publisher", "Tech", "", R.drawable.vergecast, emptyList())
        val previous = org.json.JSONArray().put(BrinkCatalogCodec.legacyShow(show)).toString()
        BrinkStorage.write(context, "catalog-last-good", previous)
        BrinkStorage.write(context, "catalog", "damaged catalog")
        assertEquals("Show", repository.cachedShows().single().title)
        assertEquals("damaged catalog", BrinkStorage.read(context, "catalog"))
        assertEquals(previous, BrinkStorage.read(context, "catalog-last-good"))
    }

    @Test fun failedRecoveryValidationKeepsCurrentLibraryAndRecoveryPoint() {
        BrinkStorage.write(context, "catalog", "unreadable earlier catalog")
        BrinkStorage.transaction(context) {
            BrinkStorage.saveRecoveryPoint(context)
            BrinkStorage.write(context, "catalog", "[]")
        }
        val recovery = BrinkStorage.read(context, "pre-restore")
        assertTrue(runCatching {
            BrinkStorage.recoverPreviousLibrary(context) { BrinkRepository(context).cachedShows() }
        }.isFailure)
        assertEquals("[]", BrinkStorage.read(context, "catalog"))
        assertEquals(recovery, BrinkStorage.read(context, "pre-restore"))
    }

    @Test fun largeCatalogAndRecoveryPointReadWithoutCursorWindowTruncation() {
        val document = "\"Brink 🪔 é नमस्ते\"".repeat(150_000)
        BrinkStorage.write(context, "catalog", document)
        BrinkStorage.transaction(context) {
            BrinkStorage.saveRecoveryPoint(context)
            BrinkStorage.write(context, "catalog", "[]")
        }
        BrinkStorage.closeForTests()
        BrinkStorage.recoverPreviousLibrary(context)
        assertEquals(document, BrinkStorage.read(context, "catalog"))
    }

    @Test fun markingAnEndedEpisodeUnplayedResetsItsResume() {
        val progress = BrinkProgress(context)
        progress.record("episode", 60_000, 1000, completed = true)
        progress.markCompleted("episode", false)
        BrinkStorage.closeForTests()
        assertEquals(0L, BrinkProgress(context).position("episode"))
        assertFalse("episode" in BrinkProgress(context).snapshot().completed)
    }

    @Test fun transferredDatabaseNeverClaimsAnotherInstallationsDownloadIds() {
        BrinkStorage.preferences(context, "brink-downloads").edit()
            .putString("ids", "{\"episode\":123}").putBoolean("metered", false).commit()
        BrinkStorage.write(context, "download-owner", "another-device")
        val downloads = BrinkDownloads(context)
        assertTrue(downloads.snapshot().isEmpty())
        assertFalse(downloads.metered())
    }

    @Test fun preferenceReadsDoNotWaitForCatalogWritesAndPublishOnlyCommittedValues() {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putString("name", "Before").commit()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val writer = pool.submit {
                BrinkStorage.transaction(context) {
                    prefs.edit().putString("name", "After").commit()
                    assertEquals("After", prefs.getString("name", null))
                    entered.countDown()
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    BrinkStorage.write(context, "catalog", "[]")
                }
            }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val reader = pool.submit<String> { prefs.getString("name", null) }
            assertEquals("Before", reader.get(1, java.util.concurrent.TimeUnit.SECONDS))
            release.countDown()
            writer.get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("After", prefs.getString("name", null))
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun rolledBackPreferenceWritesNeverReachTheCommittedReadSnapshot() {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putString("name", "Before").commit()
        assertTrue(runCatching {
            BrinkStorage.transaction(context) {
                prefs.edit().putString("name", "Uncommitted").commit()
                throw InterruptedReplacement()
            }
        }.isFailure)
        assertEquals("Before", prefs.getString("name", null))
        BrinkStorage.closeForTests()
        assertEquals("Before", BrinkStorage.preferences(context, "brink-native").getString("name", null))
    }

    @Test fun preferenceFamilyFirstAcquiredInsideFailedTransactionDoesNotCacheRolledBackValues() {
        lateinit var acquired: SharedPreferences
        assertTrue(runCatching {
            BrinkStorage.transaction(context) {
                BrinkStorage.write(context, "first-acquired", "{\"name\":{\"type\":\"string\",\"value\":\"Uncommitted\"}}")
                acquired = BrinkStorage.preferences(context, "first-acquired")
                assertEquals("Uncommitted", acquired.getString("name", null))
                throw InterruptedReplacement()
            }
        }.isFailure)
        assertNull(acquired.getString("name", null))
        assertNull(BrinkStorage.read(context, "first-acquired"))
    }

    @Test fun aFirstAcquiredPreferenceObjectSharedDuringAWriteReadsTheCommittedPreimage() {
        BrinkStorage.write(context, "late-family", "{\"name\":{\"type\":\"string\",\"value\":\"Before\"}}")
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val acquired = java.util.concurrent.atomic.AtomicReference<SharedPreferences>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val writer = pool.submit {
                runCatching {
                    BrinkStorage.transaction(context) {
                        BrinkStorage.write(context, "late-family", "{\"name\":{\"type\":\"string\",\"value\":\"Pending\"}}")
                        acquired.set(BrinkStorage.preferences(context, "late-family"))
                        entered.countDown()
                        check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                        throw InterruptedReplacement()
                    }
                }
            }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val reader = pool.submit<String> { acquired.get().getString("name", null) }
            assertEquals("Before", reader.get(1, java.util.concurrent.TimeUnit.SECONDS))
            release.countDown()
            writer.get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("Before", acquired.get().getString("name", null))
        } finally { release.countDown(); pool.shutdownNow() }
    }

    private class InterruptedReplacement : RuntimeException()
}

package club.cred.brink

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrinkPlusAccessTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before fun clear() {
        context.getSharedPreferences("brink-plus", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun nongatedBuildsLockNothing() {
        val store = BrinkPlusAccessStore(locks = false).apply { install(context) }
        assertTrue(store.unlocked.value)
        store.reportPlay(active = false, checked = true)
        store.reportApple(false)
        assertTrue(store.unlocked.value)
    }

    @Test fun productionPackageRequiresEntitlementRegardlessOfCheckoutConfiguration() {
        if (BuildConfig.APPLICATION_ID != "com.brinkpod.app") return
        val requiresEntitlement = BuildConfig.CLOSED_BETA_UNTIL_MS == 0L
        assertTrue(requiresEntitlement == BrinkPlusAccess.locksFeatures)

        if (requiresEntitlement && BuildConfig.PLAY_BILLING_PUBLIC_KEY.isEmpty()) {
            val store = BrinkPlusAccessStore(BrinkPlusAccess.locksFeatures).apply { install(context) }
            val billing = BrinkPlayBillingViewModel(RuntimeEnvironment.getApplication())
            billing.refresh()
            assertFalse(billing.state.value.configured)
            assertFalse(billing.state.value.canPurchase)
            assertTrue(billing.state.value.prices.isEmpty())
            assertFalse(store.unlocked.value)
            assertFalse(BrinkBookmarksStore(context).add(Bookmark("production-guest", 1_000)))
        }
    }

    @Test fun eitherStoreUnlocksAndConfirmedLossLocks() {
        val store = BrinkPlusAccessStore(locks = true).apply { install(context) }
        assertFalse(store.unlocked.value)
        store.reportApple(true)
        assertTrue(store.unlocked.value)
        store.reportPlay(active = true, checked = true)
        store.reportApple(false)
        assertTrue("Play still unlocks after the Apple session ends", store.unlocked.value)
        store.reportPlay(active = false, checked = true)
        assertFalse(store.unlocked.value)
    }

    @Test fun playbackEffectsRespectEntitlementWithoutChangingSpeedOrSavedPreferences() {
        val store = BrinkPlusAccessStore(locks = true).apply { install(context) }
        val global = BrinkPlaybackSettings(speed = 1.5f, trimMode = BrinkTrimMode.Mild, volumeBoost = true,
            skipPublisherAds = true, skipRepeatedAds = true)
        val show = BrinkShowPreferences(customPlayback = true, speed = 2f, skipSilence = true,
            volumeBoost = true, trimMode = BrinkTrimMode.Mild)
        fun settings(show: BrinkShowPreferences) = BrinkPlaybackSettingsPolicy.effective(show, global, store.unlocked.value)

        assertTrue(!settings(BrinkShowPreferences()).skipSilence && !settings(BrinkShowPreferences()).volumeBoost)
        assertTrue(settings(BrinkShowPreferences()).speed == 1.5f)
        store.reportPlay(active = true, checked = true)
        assertTrue(settings(show).skipSilence && settings(show).volumeBoost)
        assertTrue(settings(show).skipPublisherAds && settings(show).skipRepeatedAds)
        store.reportPlay(active = false, checked = true)
        assertTrue(!settings(show).skipSilence && !settings(show).volumeBoost)
        assertFalse(settings(show).skipPublisherAds || settings(show).skipRepeatedAds)
        assertTrue(global.skipPublisherAds && global.skipRepeatedAds)
        assertTrue(settings(show).speed == 2f)
        assertTrue(show.skipSilence && show.volumeBoost)
        store.reportApple(true)
        assertTrue(settings(show).skipSilence && settings(show).volumeBoost)

        val noBilling = BrinkPlusAccessStore(locks = false).apply { install(context) }
        assertTrue(BrinkPlaybackSettingsPolicy.effective(show, global, noBilling.unlocked.value).skipSilence)
        assertTrue(BrinkPlaybackSettingsPolicy.effective(show, global, noBilling.unlocked.value).volumeBoost)
    }

    @Test fun lockedListenerCanRemoveSavedChapterSkipsButCannotAddThem() {
        val episodeId = "existing-chapter-skips"
        BrinkChapterSkipStore.write(context, episodeId, setOf(10_000, 20_000), canAuthor = { true })
        assertThrows(IllegalStateException::class.java) {
            BrinkChapterSkipStore.write(context, episodeId, setOf(10_000, 30_000), canAuthor = { false })
        }
        assertEquals(setOf(10_000L, 20_000L), BrinkChapterSkipStore.read(context, episodeId))
        BrinkChapterSkipStore.write(context, episodeId, setOf(20_000), canAuthor = { false })
        assertEquals(setOf(20_000L), BrinkChapterSkipStore.read(context, episodeId))
    }

    @Test fun failedChecksKeepTheCachedAnswer() {
        val store = BrinkPlusAccessStore(locks = true).apply { install(context) }
        store.reportPlay(active = true, checked = true)
        store.reportPlay(active = false, checked = false)
        assertTrue("An unverified Play query must not lock a subscriber", store.unlocked.value)
        store.reportApple(null)
        assertTrue(store.unlocked.value)
    }

    @Test fun confirmedAccessSurvivesARestartUntilAStoreSaysOtherwise() {
        BrinkPlusAccessStore(locks = true).apply { install(context); reportPlay(active = true, checked = true) }
        val relaunched = BrinkPlusAccessStore(locks = true).apply { install(context) }
        assertTrue("A cold start must not lock a subscriber before Play answers", relaunched.unlocked.value)
        relaunched.reportPlay(active = false, checked = true)
        assertFalse(BrinkPlusAccessStore(locks = true).apply { install(context) }.unlocked.value)
    }
}

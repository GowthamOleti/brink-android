package club.cred.brink

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertFalse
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

    @Test fun buildsThatCannotSellBrinkPlusLockNothing() {
        val store = BrinkPlusAccessStore(locks = false).apply { install(context) }
        assertTrue(store.unlocked.value)
        store.reportPlay(active = false, checked = true)
        store.reportApple(false)
        assertTrue(store.unlocked.value)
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
        val global = BrinkPlaybackSettings(speed = 1.5f, trimMode = BrinkTrimMode.Mild, volumeBoost = true)
        val show = BrinkShowPreferences(customPlayback = true, speed = 2f, skipSilence = true,
            volumeBoost = true, trimMode = BrinkTrimMode.Mild)
        fun settings(show: BrinkShowPreferences) = BrinkPlaybackSettingsPolicy.effective(show, global, store.unlocked.value)

        assertTrue(!settings(BrinkShowPreferences()).skipSilence && !settings(BrinkShowPreferences()).volumeBoost)
        assertTrue(settings(BrinkShowPreferences()).speed == 1.5f)
        store.reportPlay(active = true, checked = true)
        assertTrue(settings(show).skipSilence && settings(show).volumeBoost)
        store.reportPlay(active = false, checked = true)
        assertTrue(!settings(show).skipSilence && !settings(show).volumeBoost)
        assertTrue(settings(show).speed == 2f)
        assertTrue(show.skipSilence && show.volumeBoost)
        store.reportApple(true)
        assertTrue(settings(show).skipSilence && settings(show).volumeBoost)

        val noBilling = BrinkPlusAccessStore(locks = false).apply { install(context) }
        assertTrue(BrinkPlaybackSettingsPolicy.effective(show, global, noBilling.unlocked.value).skipSilence)
        assertTrue(BrinkPlaybackSettingsPolicy.effective(show, global, noBilling.unlocked.value).volumeBoost)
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

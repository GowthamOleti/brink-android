package club.cred.brink

import android.app.DownloadManager
import org.junit.Assert.*
import org.junit.Test

class BrinkExperienceSettingsTest {
    @Test fun freshInstallIsOnlyStartupBookkeeping() {
        assertTrue(BrinkInstallDefaults.isFreshInstall(emptySet()))
        assertTrue(BrinkInstallDefaults.isFreshInstall(setOf("lastRefreshAt", "releasesRefreshedAt")))
        // Any saved playback choice means an existing phone: keep its behaviour.
        assertFalse(BrinkInstallDefaults.isFreshInstall(setOf("lastRefreshAt", "autoPlayOnEmpty")))
        assertFalse(BrinkInstallDefaults.isFreshInstall(setOf("speed")))
    }

    @Test fun libraryFollowsPickerAndOtherListsNeedTheSwitch() {
        val play = BrinkExperienceSettings(episodeTap = BrinkEpisodeTapAction.Play)
        assertEquals(BrinkEpisodeTapAction.Play, BrinkEpisodeTapPolicy.action(play, BrinkEpisodeTapSurface.Library))
        assertEquals(BrinkEpisodeTapAction.Details, BrinkEpisodeTapPolicy.action(play, BrinkEpisodeTapSurface.Other))
        assertEquals(BrinkEpisodeTapAction.Play,
            BrinkEpisodeTapPolicy.action(play.copy(episodeTapEverywhere = true), BrinkEpisodeTapSurface.Other))
        assertEquals(BrinkEpisodeTapAction.Details, BrinkEpisodeTapPolicy.action(BrinkExperienceSettings(), BrinkEpisodeTapSurface.Library))
    }

    @Test fun downloadPlaysWhenAlreadyDownloadingOrUnavailable() {
        val download = BrinkEpisodeTapAction.Download
        assertTrue(BrinkEpisodeTapPolicy.downloadInstead(download, downloadable = true, downloadStatus = null))
        assertTrue(BrinkEpisodeTapPolicy.downloadInstead(download, true, DownloadManager.STATUS_FAILED))
        assertFalse(BrinkEpisodeTapPolicy.downloadInstead(download, true, DownloadManager.STATUS_SUCCESSFUL))
        assertFalse(BrinkEpisodeTapPolicy.downloadInstead(download, true, DownloadManager.STATUS_RUNNING))
        assertFalse(BrinkEpisodeTapPolicy.downloadInstead(download, false, null))
        assertFalse(BrinkEpisodeTapPolicy.downloadInstead(BrinkEpisodeTapAction.Play, true, null))
    }

    @Test fun defaultsKeepExistingBehaviour() {
        val defaults = BrinkExperienceSettings()
        assertFalse(defaults.reduceAnimations)
        assertFalse(defaults.minimiseTabBar)
        assertTrue(defaults.interfaceSounds)
        assertEquals(BrinkEpisodeTapAction.Details, defaults.episodeTap)
    }

    @Test fun calmMotionCoversConstrainedAndReduceAnimations() {
        val roomy = BrinkDeviceProfile(constrained = false, imageCacheBytes = 0L)
        assertFalse(roomy.calmMotion)
        assertTrue(roomy.decorativeEffects)
        assertTrue(roomy.copy(reduceMotion = true).calmMotion)
        assertFalse(roomy.copy(reduceMotion = true).decorativeEffects)
        assertTrue(BrinkDeviceProfile(constrained = true, imageCacheBytes = 0L).calmMotion)
    }

    @Test fun settingsIndexCoversEveryPageWithAboutSeventyRows() {
        val entries = BrinkSettingsIndex.entries
        assertTrue("indexed ${entries.size}", entries.size >= 70)
        assertEquals(entries.size, entries.map { it.category to it.title }.distinct().size)
        val covered = entries.map { it.category }.toSet()
        assertEquals(BrinkSettingsCategory.entries.toSet(), covered)
    }

    @Test fun settingsIndexMatchesSynonymsAndNamesThePage() {
        // Titles are resolved from resources in the app; synonyms alone must still find the row.
        val results = BrinkSettingsIndex.matching("jump ahead", title = { "" }, page = { it.name })
        assertEquals(R.string.brink_ui_skip_forward_328404, results.first().title)
        assertEquals(BrinkSettingsCategory.General, results.first().category)
        val motion = BrinkSettingsIndex.matching("reduce motion", title = { "" }, page = { it.name })
        assertEquals(R.string.brink_p15_ex_reduce, motion.first().title)
        assertTrue(BrinkSettingsIndex.matching("zzqx", title = { "" }, page = { it.name }).isEmpty())
    }

    @Test fun whatsNewIsUnreadUntilOpenedOnThisVersion() {
        assertTrue(BrinkLearnCatalog.whatsNewUnread("", "1.4"))
        assertTrue(BrinkLearnCatalog.whatsNewUnread("1.3", "1.4"))
        assertFalse(BrinkLearnCatalog.whatsNewUnread("1.4", "1.4"))
        assertEquals(11, BrinkLearnCatalog.topics.size)
    }
}

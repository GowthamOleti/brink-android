package club.cred.brink

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
class BrinkProductionReadinessTest {

    private fun appFile(relative: String): File = File(relative).takeIf { it.exists() }
        ?: File("android/app/$relative").also { check(it.exists()) { "Missing file: $relative" } }

    private fun excludedSharedPrefs(parent: Element): Set<String> {
        val nodes = parent.getElementsByTagName("exclude")
        return buildSet {
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                if (el.getAttribute("domain") == "sharedpref") add(el.getAttribute("path"))
            }
        }
    }

    @Test
    fun backupRulesExcludeDeviceBoundAndTransientPreferences() {
        val factory = DocumentBuilderFactory.newInstance()
        val legacyDoc = factory.newDocumentBuilder().parse(appFile("src/main/res/xml/backup_rules.xml"))
        val extractionDoc = factory.newDocumentBuilder().parse(appFile("src/main/res/xml/data_extraction_rules.xml"))

        val cloudRoot = extractionDoc.getElementsByTagName("cloud-backup").item(0) as Element
        val transferRoot = extractionDoc.getElementsByTagName("device-transfer").item(0) as Element

        val legacyExcluded = excludedSharedPrefs(legacyDoc.documentElement)
        val cloudExcluded = excludedSharedPrefs(cloudRoot)
        val transferExcluded = excludedSharedPrefs(transferRoot)

        val requiredAll = setOf(
            "brink-feed-credentials.xml",
            "brink-playback-push.xml",
            "brink-live-alerts.xml",
            "brink-account.xml",
            "brink-drive.xml",
            "brink-plus.xml",
            "brink-downloads.xml",
            "brink-download-enqueue.xml",
            "brink-audio-outputs.xml",
        )
        val requiredCloudOnly = setOf(
            "brink-feed-validators.xml",
            "brink-cloud-transcripts.xml",
        )

        assertTrue("backup_rules missing: ${requiredAll + requiredCloudOnly - legacyExcluded}",
            legacyExcluded.containsAll(requiredAll + requiredCloudOnly))
        assertTrue("cloud-backup missing: ${requiredAll + requiredCloudOnly - cloudExcluded}",
            cloudExcluded.containsAll(requiredAll + requiredCloudOnly))
        assertTrue("device-transfer missing: ${requiredAll - transferExcluded}",
            transferExcluded.containsAll(requiredAll))
    }

    @Test
    fun proguardRulesKeepBridgeTaskerAndCast() {
        val rules = appFile("proguard-rules.pro").readText()
        assertFalse("Stale BrinkWebBridge rule should be removed", rules.contains("BrinkWebBridge"))
        assertTrue(rules.contains("-keepattributes JavascriptInterface"))
        assertTrue(rules.contains("@android.webkit.JavascriptInterface <methods>;"))
        assertTrue(rules.contains("enum club.cred.brink.BrinkTaskerAction"))
        assertTrue(rules.contains("valueOf(java.lang.String);"))
        assertTrue(rules.contains("class club.cred.brink.BrinkCastOptionsProvider"))
    }

    @Test
    fun liveAlertsRefreshCleansUpCorruptedEntriesWithoutThrowing() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("brink-live-alerts", Context.MODE_PRIVATE)
        val showId = "corrupt-show-test"
        val key = BrinkFeedParser.stableId(showId)
        prefs.edit().putString(key, "{not-valid-json").commit()

        val show = Show(
            id = showId,
            title = "Test Show",
            publisher = "Host",
            category = "News",
            description = "",
            artwork = 0,
            episodes = emptyList(),
            feedUrl = "https://example.com/feed.xml",
        )
        BrinkLiveAlerts.refresh(context, show)

        assertFalse("Show's corrupted entry should be removed", prefs.contains(key))
    }
}

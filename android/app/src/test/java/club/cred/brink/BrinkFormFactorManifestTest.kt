package club.cred.brink

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

/**
 * :automotive and :tv compile the phone sources but own their manifests. These contracts keep
 * their store/launcher declarations and the shared playback components from drifting apart.
 */
class BrinkFormFactorManifestTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private val androidRoot: File = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "android")) }.first { File(it, "settings.gradle.kts").isFile && File(it, "app").isDirectory }

    private fun manifest(module: String): Element = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File(androidRoot, "$module/src/main/AndroidManifest.xml")).documentElement

    private fun Element.all(tag: String): List<Element> = getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
    private fun Element.name(): String = getAttributeNS(ns, "name")
    private fun Element.actions(): Set<String> = all("action").map { it.name() }.toSet()
    private fun Element.categories(): Set<String> = all("category").map { it.name() }.toSet()
    private fun Element.feature(name: String): Element? = all("uses-feature").singleOrNull { it.name() == name }
    private fun qualified(name: String) = if (name.startsWith(".")) "club.cred.brink$name" else name

    private fun serviceActions(module: String): Set<String> =
        manifest(module).all("service").single { qualified(it.name()) == "club.cred.brink.BrinkPlaybackService" }.actions()

    @Test fun bothFormFactorsDeclareTheSharedMediaLibraryServiceExactlyLikeThePhone() {
        val phone = serviceActions("app")
        assertTrue("android.media.browse.MediaBrowserService" in phone)
        for (module in listOf("automotive", "tv")) {
            assertEquals(module, phone, serviceActions(module))
            val root = manifest(module)
            val service = root.all("service").single { qualified(it.name()) == "club.cred.brink.BrinkPlaybackService" }
            assertEquals("true", service.getAttributeNS(ns, "exported"))
            assertEquals("mediaPlayback", service.getAttributeNS(ns, "foregroundServiceType"))
            assertEquals("club.cred.brink.BrinkApplication", qualified(root.all("application").single().name()))
            assertTrue(root.all("provider").any { qualified(it.name()) == "club.cred.brink.BrinkAutoArtworkProvider" })
            val receiver = root.all("receiver").single { qualified(it.name()) == "club.cred.brink.BrinkDownloadCompletionReceiver" }
            assertEquals("android.permission.SEND_DOWNLOAD_COMPLETED_INTENTS", receiver.getAttributeNS(ns, "permission"))
            // Phone-only surfaces stay out of car/TV builds.
            assertTrue(root.all("receiver").none { it.name().contains("Widget") })
            assertTrue(root.all("activity").none { qualified(it.name()) == "club.cred.brink.MainActivity" })
        }
    }

    @Test fun automotiveBuildIsAStandaloneMediaAppWithParkedOnlySettingsAndNoLauncher() {
        val root = manifest("automotive")
        assertEquals("true", root.feature("android.hardware.type.automotive")?.getAttributeNS(ns, "required"))
        for (optional in listOf("android.hardware.wifi", "android.hardware.screen.portrait", "android.hardware.screen.landscape"))
            assertEquals(optional, "false", root.feature(optional)?.getAttributeNS(ns, "required"))
        val application = root.all("application").single()
        assertEquals("audio", application.getAttributeNS(ns, "appCategory"))
        val descriptor = application.all("meta-data").single { it.name() == "com.android.automotive" }
        assertEquals("@xml/automotive_app_desc", descriptor.getAttributeNS(ns, "resource"))
        val desc = File(androidRoot, "app/src/main/res/xml/automotive_app_desc.xml").readText()
        assertTrue(desc.contains("<uses name=\"media\""))
        val activities = root.all("activity")
        assertTrue("Automotive OS media apps are launched by the media center", activities.none { "android.intent.category.LAUNCHER" in it.categories() })
        val settings = activities.single { "android.intent.action.APPLICATION_PREFERENCES" in it.actions() }
        assertEquals("true", settings.getAttributeNS(ns, "exported"))
        // Settings must be blocked while driving: it must never be marked distraction optimized.
        assertTrue(settings.all("meta-data").none { it.name() == "distractionOptimized" })
        assertTrue(File(androidRoot, "automotive/src/main/java/club/cred/brink/automotive/BrinkCarSettingsActivity.kt").isFile)
    }

    @Test fun tvBuildIsLeanbackLaunchableWithBannerAndNoTouchRequirement() {
        val root = manifest("tv")
        assertEquals("true", root.feature("android.software.leanback")?.getAttributeNS(ns, "required"))
        assertEquals("false", root.feature("android.hardware.touchscreen")?.getAttributeNS(ns, "required"))
        val application = root.all("application").single()
        assertEquals("@drawable/brink_tv_banner", application.getAttributeNS(ns, "banner"))
        val vectorBanner = File(androidRoot, "tv/src/main/res/drawable/brink_tv_banner.xml")
        if (vectorBanner.isFile) {
            val vector = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                .newDocumentBuilder().parse(vectorBanner).documentElement
            assertEquals("vector", vector.tagName)
            assertEquals("320dp", vector.getAttributeNS(ns, "width"))
            assertEquals("180dp", vector.getAttributeNS(ns, "height"))
        } else {
            assertTrue("TV launcher needs a bundled banner drawable",
                File(androidRoot, "tv/src/main/res/drawable-xhdpi/brink_tv_banner.png").isFile)
        }
        val launcher = root.all("activity").single { "android.intent.category.LEANBACK_LAUNCHER" in it.categories() }
        assertEquals("club.cred.brink.tv.BrinkTvActivity", qualified(launcher.name()))
        assertEquals("true", launcher.getAttributeNS(ns, "exported"))
        assertEquals("@drawable/brink_tv_banner", launcher.getAttributeNS(ns, "banner"))
        // Shared PendingIntents target club.cred.brink.MainActivity; on TV that name must reach the TV UI privately.
        val alias = root.all("activity-alias").single { qualified(it.name()) == "club.cred.brink.MainActivity" }
        assertEquals("club.cred.brink.tv.BrinkTvActivity", qualified(alias.getAttributeNS(ns, "targetActivity")))
        assertEquals("false", alias.getAttributeNS(ns, "exported"))
        for (permission in root.all("uses-permission").map { it.name() })
            assertFalse(permission, permission in setOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO", "android.permission.CALL_PHONE"))
    }
}

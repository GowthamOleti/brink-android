package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BrinkRemainingParityTest {
    @Test fun folderColoursRoundTripAndRejectBadIndexes() {
        val value = BrinkLibrarySettings(folderColors = mapOf("folder-a" to 0, "folder-b" to BrinkFolderColors.palette.lastIndex))
        assertEquals(value, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(value)))
        assertEquals(emptyMap<String, Int>(), BrinkLibrarySettingsCodec.decode(JSONObject()).folderColors)
        assertTrue(runCatching { BrinkLibrarySettingsCodec.decode(JSONObject().put("folderColors", JSONObject().put("a", 99))) }.isFailure)
        assertTrue(runCatching { BrinkLibrarySettingsCodec.decode(JSONObject().put("folderColors", JSONObject().put("a", "red"))) }.isFailure)
        assertEquals(BrinkFolderColors.palette.size, BrinkFolderColors.names.size)
    }

    @Test fun videoFramesConvertAndTheBarFills() {
        val white = BrinkClipVideo.yuv(IntArray(4) { 0xFFFFFFFF.toInt() }, 2, 2)
        assertEquals(235, white.y[0].toInt() and 0xFF); assertEquals(128, white.u[0].toInt() and 0xFF); assertEquals(128, white.v[0].toInt() and 0xFF)
        val black = BrinkClipVideo.yuv(IntArray(4) { 0xFF000000.toInt() }, 2, 2)
        assertEquals(16, black.y[3].toInt() and 0xFF)
        assertEquals(1, black.u.size)
        assertTrue(runCatching { BrinkClipVideo.yuv(IntArray(3), 3, 1) }.isFailure)
        assertEquals(60, BrinkClipVideo.frameCount(30_000))
        assertEquals(1, BrinkClipVideo.frameCount(0))
        assertEquals(602, BrinkClipVideo.frameCount(Long.MAX_VALUE / 4))
        val full = BrinkClipVideo.SIZE - 2 * BrinkClipVideo.BAR_MARGIN
        assertEquals(0, BrinkClipVideo.filled(0, 60)); assertEquals(full, BrinkClipVideo.filled(59, 60)); assertEquals(full, BrinkClipVideo.filled(0, 1))
    }

    @Test fun helpTipsMatchTheErrorAndNeverOmitTheBasics() {
        val network = BrinkDiagnostics.tips("Network connection lost")
        assertEquals(R.string.brink_ui2_help_tip_connection, network.first())
        // The player's own connection message is in the app language, so it is matched as a whole.
        assertEquals(R.string.brink_ui2_help_tip_connection, BrinkDiagnostics.tips("Сеть", connectionError = "Сеть").first())
        val format = BrinkDiagnostics.tips("Unsupported format")
        assertEquals(R.string.brink_ui2_help_tip_format, format.first())
        val none = BrinkDiagnostics.tips(null)
        assertTrue(R.string.brink_ui2_help_tip_retry in none && R.string.brink_ui2_help_tip_diagnostics in none)
    }

    @Test fun everyAppIconHasAManifestAlias() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"), File("android/app/src/main/AndroidManifest.xml"))
            .first { it.exists() }.readText()
        BrinkAppIcon.entries.forEach { icon -> assertTrue(icon.alias, manifest.contains("android:name=\".${icon.alias.substringAfterLast('.')}\"")) }
        // Exactly one alias is enabled by default so the launcher always has an entry.
        assertEquals(1, Regex("<activity-alias[^>]*android:enabled=\"true\"").findAll(manifest).count())
    }
}

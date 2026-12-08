package club.cred.brink

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkSettingsHeaderInsetsTest {
    @Test fun settingsRootAndCategoryHeadersReserveTheInsetOutsideTheCollapsingBar() {
        val source = File("src/main/java/club/cred/brink")
        val settings = File(source, "BrinkScreens.kt").readText()
            .substringAfter("val settingsTitle = ").substringBefore("if (repairDownloads)")
        assertEquals(2, Regex("pinTopInset = true").findAll(settings).count())
        val header = File(source, "BrinkPageHeader.kt").readText()
        assertTrue(header.contains("Modifier.padding(top = topInset)"))
        assertTrue(header.contains("WindowInsets(top = if (pinTopInset) 0.dp else topInset)"))
    }
}

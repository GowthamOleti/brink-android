package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkSettingsLayoutTest {
    @Test fun settingsCategoriesFollowPocketCastsOrder() {
        assertEquals(listOf("General", "Notifications", "Appearance", "Storage & data use", "Auto archive", "Auto download",
            "Auto add to Up Next", "Headphone controls", "Import & export", "Privacy", "Advanced", "Help & feedback", "About"),
            BrinkSettingsCategory.entries.map { it.title })
        assertTrue(BrinkSettingsCategory.entries.all { it.summary.isNotBlank() })
    }

    @Test fun profileRowsOpenCollectionsBrinkCanShow() {
        val supported = setOf("Downloads", "Bookmarks", "Files", "Liked", "History")
        assertEquals(BrinkProfileSection.Stats, BrinkProfileSection.entries.first())
        assertTrue(BrinkProfileSection.entries.drop(1).all { it.collection in supported })
        assertEquals(listOf("Stats", "Downloads", "Files", "Liked", "Bookmarks", "Listening history"), BrinkProfileSection.entries.map { it.title })
    }
}

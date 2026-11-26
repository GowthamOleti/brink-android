package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkSettingsLayoutTest {
    @Test fun settingsIndexGroupsPagesByTask() {
        val groups = BrinkSettingsCategory.groups.map { group -> group.map { it.name } }
        assertEquals(listOf(
            listOf("Appearance", "HomeSections", "Notifications"),
            listOf("Playback", "General", "Headphones"),
            listOf("UpNext", "AutoAdd", "AutoArchive", "Inbox"),
            listOf("AutoDownload", "Storage", "ImportExport"),
            listOf("Privacy", "Advanced"),
            listOf("Help", "About"),
        ), groups)
        assertEquals(BrinkSettingsCategory.entries.toSet(), BrinkSettingsCategory.groups.flatten().toSet())
        assertTrue(BrinkSettingsCategory.entries.all { it.summary.isNotBlank() })
    }

    @Test fun profileRowsOpenCollectionsBrinkCanShow() {
        val supported = setOf("Downloads", "Bookmarks", "Files", "Liked", "History", "Archive")
        assertEquals(BrinkProfileSection.Stats, BrinkProfileSection.entries.first())
        assertTrue(BrinkProfileSection.entries.drop(1).all { it.collection in supported })
        assertEquals(listOf("Listening stats", "Downloads", "Files", "Liked", "Bookmarks", "Listening history", "Archive"), BrinkProfileSection.entries.map { it.title })
    }
}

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
        assertTrue(BrinkSettingsCategory.entries.all { it.summary != 0 })
    }

    @Test fun profileRowsOpenCollectionsBrinkCanShow() {
        val supported = setOf("Downloads", "Bookmarks", "Files", "Liked", "History", "Archive")
        assertEquals(BrinkProfileSection.Stats, BrinkProfileSection.entries.first())
        assertTrue(BrinkProfileSection.entries.drop(1).all { it.collection in supported })
        assertEquals(listOf("Listening stats", "Downloads", "Files", "Liked", "Bookmarks", "Listening history", "Archive"), BrinkProfileSection.entries.map { it.title })
    }

    @Test fun neighbouringSettingsCategoriesNeverShareAPastel() {
        // Search lists every category in one run, so check that alongside each group.
        val runs = BrinkSettingsCategory.groups + listOf(BrinkSettingsCategory.entries)
        runs.forEach { run ->
            val pastels = brinkNeighbourPastels(run.map { it.ordinal })
            assertTrue("$run -> $pastels", pastels.zipWithNext().none { (a, b) -> a == b })
        }
        // Storage and Import & export (ordinals 7 and 12) used to share sky; only the second one moves.
        assertEquals(listOf(4, 2, 3), brinkNeighbourPastels(BrinkSettingsCategory.groups[3].map { it.ordinal }))
        assertEquals(listOf(0, 3, 4), brinkNeighbourPastels(BrinkSettingsCategory.groups[0].map { it.ordinal }))
    }
}

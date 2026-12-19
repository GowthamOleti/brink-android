package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkSettingsLayoutTest {
    @Test fun settingsIndexGroupsPagesByTask() {
        val groups = BrinkSettingsCategory.groups.map { group -> group.map { it.name } }
        assertEquals(listOf(
            listOf("Appearance", "HomeSections", "Notifications", "Language"),
            listOf("Playback", "General", "AdSkipping", "Headphones", "Transcripts", "Bookmarks"),
            listOf("Inbox", "UpNext", "AutoAdd", "AutoArchive"),
            listOf("AutoDownload", "Storage", "ImportExport"),
            listOf("Privacy", "Advanced"),
            listOf("Help", "About"),
        ), groups)
        assertEquals(BrinkSettingsCategory.entries.toSet(), BrinkSettingsCategory.groups.flatten().toSet())
        assertTrue(BrinkSettingsCategory.entries.all { it.summary != 0 })
    }

    @Test fun searchPointsToTheReorganizedControls() {
        val pages = BrinkSettingsIndex.entries.associate { it.title to it.category }
        assertEquals(BrinkSettingsCategory.HomeSections, pages[R.string.brink_p15_open_brink_to])
        assertEquals(BrinkSettingsCategory.Inbox, pages[R.string.brink_p15_ex_tap_title])
        assertEquals(BrinkSettingsCategory.Inbox, pages[R.string.brink_ui_show_archived_episodes_3ddea7])
        assertEquals(BrinkSettingsCategory.Language, pages[R.string.brink_ui_app_language_b8352b])
        assertEquals(BrinkSettingsCategory.Language, pages[R.string.brink_ui_discover_and_search_region_7c735e])
        assertEquals(BrinkSettingsCategory.Appearance, pages[R.string.brink_ui_haptic_feedback_153d8b])
    }

    @Test fun inboxAndGestureSearchResultsPointToTheirControls() {
        val pages = BrinkSettingsIndex.entries.associate { it.title to it.category }
        listOf(R.string.brink_label_group, R.string.brink_label_sort, R.string.brink_p15_episodes_per_show,
            R.string.brink_settings_filter_start, R.string.brink_settings_filter_first).forEach { title ->
            assertEquals(BrinkSettingsCategory.Inbox, pages[title])
        }
        assertEquals(BrinkSettingsCategory.HomeSections, pages[R.string.brink_p15_carousel_cards])
        assertEquals(BrinkSettingsCategory.UpNext, pages[R.string.brink_settings_right_swipe])
    }

    @Test fun categoryNamesQualifySearchWithoutFloodingResults() {
        val page = "Appearance"
        assertEquals(0, BrinkSettingsSearch.score("appearance", "Theme", "dark light", page))
        assertTrue(BrinkSettingsSearch.score("appearance dark", "Theme", "dark light", page) > 0)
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
        assertEquals(listOf(0, 3, 4, 3), brinkNeighbourPastels(BrinkSettingsCategory.groups[0].map { it.ordinal }))
    }
}

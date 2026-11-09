package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkSettingsCategoryGroupsTest {
    @Test fun landingGroupsListEveryCategoryExactlyOnce() {
        val listed = BrinkSettingsCategory.groups.flatten()
        assertEquals(BrinkSettingsCategory.entries.size, listed.size)
        assertEquals(BrinkSettingsCategory.entries.toSet(), listed.toSet())
    }
}

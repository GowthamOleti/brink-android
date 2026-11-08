package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkExtrasStateTest {
    @Test fun initialProfileIsUnloadedUntilHydrationHasCompleted() {
        assertFalse(BrinkExtrasState().loaded)
        val hydrated = BrinkExtrasViewModel.profileState(emptyMap<String, Any>())
        assertTrue(hydrated.loaded)
        assertFalse(hydrated.onboardingComplete)
    }

    @Test fun profileHydrationDoesNotDecodeOrModifyLegacyNewsPayloads() {
        val legacyArticles = "This legacy field is intentionally not JSON"
        val values = mutableMapOf<String, Any>("displayName" to "Listener", "onboardingComplete" to true,
            "topics" to setOf("Science"), "articles" to legacyArticles, "savedArticles" to legacyArticles)
        val state = BrinkExtrasViewModel.profileState(values)
        assertTrue(state.loaded)
        assertEquals("Listener", state.displayName)
        assertEquals(setOf("Science"), state.topics)
        assertTrue(state.onboardingComplete)
        assertTrue(state.articles.isEmpty())
        assertTrue(state.savedArticles.isEmpty())
        assertEquals(legacyArticles, values["articles"])
        assertEquals(legacyArticles, values["savedArticles"])
    }

    @Test fun profileSetsAreCopiedAndMissingProfileFieldsUseSafeDefaults() {
        val topics = mutableSetOf("Science")
        val profile = BrinkExtrasViewModel.profileState(mapOf("topics" to topics))
        topics += "History"
        assertEquals(setOf("Science"), profile.topics)
        assertEquals("", profile.displayName)
        assertFalse(profile.onboardingComplete)
    }
}

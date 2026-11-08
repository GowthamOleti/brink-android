package club.cred.brink

import club.cred.brink.thirdparty.PocketCastsAutoDownloadPolicy
import org.junit.Assert.*
import org.junit.Test

class BrinkDownloadAutomationPolicyTest {
    @Test fun onlyNewUnplayedUnownedEnabledReleasesAreSelectedInOrder() {
        val selected = PocketCastsAutoDownloadPolicy.candidates(sequenceOf("old", "played", "owned", "disabled", "new", "new", "next", "extra"),
            setOf("played", "owned", "disabled", "new", "next", "extra"), setOf("played"), setOf("owned"), { it == "disabled" }, 2)
        assertEquals(listOf("new", "next"), selected)
    }
    @Test fun queueAdmissionIsLazyAndBoundedInsteadOfCopyingTheEntireQueue() {
        var visited = 0
        val queue = generateSequence(0) { it + 1 }.map { visited++; "episode-$it" }
        assertEquals(2, PocketCastsAutoDownloadPolicy.candidates(queue, null, emptySet(), emptySet(), { false }, 2).size)
        assertEquals(2, visited)
    }
    @Test fun boundedProbeWindowIncludesLaterItemsWhenTheFirstSourcesCannotBeDownloaded() {
        val window = PocketCastsAutoDownloadPolicy.candidates((0..99).asSequence().map { "episode-$it" },
            null, emptySet(), emptySet(), { false }, 10)
        assertEquals(10, window.size)
        assertEquals(listOf("episode-2", "episode-3"), window.filter { it !in setOf("episode-0", "episode-1") }.take(2))
    }
    @Test fun cleanupRequiresAutomaticOwnershipCompletionGraceAndNoProtection() {
        val now = BrinkDownloadCleanupPolicy.GRACE_MS + 100
        fun eligible(auto: Set<String> = setOf("episode"), completed: Set<String> = setOf("episode"), protected: Set<String> = emptySet(), at: Long? = 1) =
            BrinkDownloadCleanupPolicy.eligible("episode", auto, completed, protected, at, now)
        assertTrue(eligible())
        assertFalse(eligible(auto = emptySet()))
        assertFalse(eligible(completed = emptySet()))
        assertFalse(eligible(protected = setOf("episode")))
        assertFalse(eligible(at = null))
        assertFalse(eligible(at = now - 100))
        assertFalse(eligible(at = now + 1))
    }
    @Test fun automationDefaultsDoNotDownloadOrDeleteAndLimitsAreValidated() {
        val settings = BrinkDownloadAutomationSettings()
        assertFalse(settings.autoDownloadUpNext); assertFalse(settings.cleanupPlayed); assertTrue(settings.wifiOnly)
        assertThrows(IllegalArgumentException::class.java) { settings.copy(perShowLimit = 0).validated() }
    }
}

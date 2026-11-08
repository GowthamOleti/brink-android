package club.cred.brink

import club.cred.brink.thirdparty.PocketCastsAutoBrowsePolicy as Policy
import org.junit.Assert.*
import org.junit.Test

class BrinkAutoPolicyTest {
    @Test fun libraryTrustRequiresUidOwnershipEvenForTrustedOrCorrectlySignedPackageName() {
        assertTrue(BrinkAutoControllerPolicy.trustsIdentity(10, 10, false, false, false))
        assertFalse(BrinkAutoControllerPolicy.trustsIdentity(10, 20, false, true, true))
        assertFalse(BrinkAutoControllerPolicy.trustsIdentity(10, 20, true, false, false))
        assertTrue(BrinkAutoControllerPolicy.trustsIdentity(10, 20, true, false, true))
        assertTrue(BrinkAutoControllerPolicy.trustsIdentity(10, 20, true, true, false))
    }
    @Test fun resumptionAndSanitizedSetResultsCannotReplaceNewerPlayIntentOrRestoredLibrary() {
        assertTrue(Policy.canApply(1, 1, 4, 4, false, false))
        assertFalse(Policy.canApply(1, 2, 4, 4, false, false))
        assertFalse(Policy.canApply(1, 1, 4, 5, false, false))
        assertFalse(Policy.canApply(1, 1, 4, 4, true, false))
        assertFalse(Policy.canApply(1, 1, 4, 4, false, true))
    }
    @Test fun queueOrderingDeduplicatesCurrentAndVisibilityIsExplicitForHistory() {
        assertEquals(listOf("current", "next", "last"), Policy.upNext("current", listOf("next", "current", "last", "next")))
        assertEquals(listOf("current"), Policy.recent("current"))
        assertTrue(Policy.recent(null).isEmpty())
        assertFalse(Policy.visible(true, false)); assertFalse(Policy.visible(false, true))
        assertTrue(Policy.visible(true, true, true))
    }
}

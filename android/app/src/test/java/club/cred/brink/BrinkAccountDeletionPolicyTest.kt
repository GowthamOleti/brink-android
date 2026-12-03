package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkAccountDeletionPolicyTest {
    @Test fun serverResultsMapToDeletedOrPending() {
        assertEquals(BrinkAccountDeletionOutcome.Deleted, BrinkAccountDeletionPolicy.completed(pending = false))
        assertEquals(BrinkAccountDeletionOutcome.Pending, BrinkAccountDeletionPolicy.completed(pending = true))
    }

    @Test fun refusedSessionsAskToSignInAgainAndOtherFailuresRetry() {
        assertEquals(BrinkAccountDeletionOutcome.SignInAgain, BrinkAccountDeletionPolicy.failed(401))
        assertEquals(BrinkAccountDeletionOutcome.SignInAgain, BrinkAccountDeletionPolicy.failed(403))
        for (status in listOf(null, 404, 429, 500, 503)) {
            assertEquals(BrinkAccountDeletionOutcome.Failed, BrinkAccountDeletionPolicy.failed(status))
        }
    }

    @Test fun onlyUnreachedDeletionsKeepTheAccountSignedIn() {
        assertTrue(BrinkAccountDeletionPolicy.signsOut(BrinkAccountDeletionOutcome.Deleted))
        assertTrue(BrinkAccountDeletionPolicy.signsOut(BrinkAccountDeletionOutcome.Pending))
        assertTrue(BrinkAccountDeletionPolicy.signsOut(BrinkAccountDeletionOutcome.SignInAgain))
        assertFalse(BrinkAccountDeletionPolicy.signsOut(BrinkAccountDeletionOutcome.Failed))
    }

    @Test fun theSharedAppleAccountIsPreselectedOnlyWhenItIsTheOnlyAccount() {
        assertEquals(true to false, BrinkAccountDeletionPolicy.preselected(google = true, apple = true))
        assertEquals(true to false, BrinkAccountDeletionPolicy.preselected(google = true, apple = false))
        assertEquals(false to true, BrinkAccountDeletionPolicy.preselected(google = false, apple = true))
        assertEquals(false to false, BrinkAccountDeletionPolicy.preselected(google = false, apple = false))
    }

    @Test fun confirmingNeedsASelectedAccountAndNoRequestInFlight() {
        assertTrue(BrinkAccountDeletionPolicy.canConfirm(deleteGoogle = true, deleteApple = false, busy = false))
        assertTrue(BrinkAccountDeletionPolicy.canConfirm(deleteGoogle = false, deleteApple = true, busy = false))
        assertFalse(BrinkAccountDeletionPolicy.canConfirm(deleteGoogle = false, deleteApple = false, busy = false))
        assertFalse(BrinkAccountDeletionPolicy.canConfirm(deleteGoogle = true, deleteApple = true, busy = true))
    }
}

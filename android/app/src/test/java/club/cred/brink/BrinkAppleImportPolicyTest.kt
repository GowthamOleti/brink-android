package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Signing in with Apple imports the library the iPhone sent, once, without pausing what is playing. */
class BrinkAppleImportPolicyTest {
    @Test fun aSignInImportsOnlyWhenTheIphoneSentALibrary() {
        assertEquals(true to false, BrinkAppleImportPolicy.afterTransferCheck(signedInJustNow = true, transfer = true))
        assertEquals("nothing sent: done waiting", false to false, BrinkAppleImportPolicy.afterTransferCheck(true, false))
        assertEquals("offline: ask again on the next check", false to true, BrinkAppleImportPolicy.afterTransferCheck(true, null))
        for (transfer in listOf(true, false, null)) {
            assertEquals("a routine check is not a sign-in", false to false, BrinkAppleImportPolicy.afterTransferCheck(false, transfer))
        }
    }

    @Test fun eachLibraryIsImportedAutomaticallyOnce() {
        val sha = "a".repeat(64)
        assertTrue(BrinkAppleImportPolicy.skip(automatic = true, sha256 = sha) { sha })
        assertFalse("a newer library from the iPhone", BrinkAppleImportPolicy.skip(true, sha) { "b".repeat(64) })
        assertFalse("never imported here", BrinkAppleImportPolicy.skip(true, sha) { null })
        assertFalse("Import from iPhone always reads it", BrinkAppleImportPolicy.skip(false, sha) { error("not read") })
    }

    @Test fun theDialogStaysWhenImportingWouldInterruptSomething() {
        assertTrue(BrinkAppleImportPolicy.withoutAsking(automatic = true, playing = false, restoreWaiting = false))
        assertFalse("playing", BrinkAppleImportPolicy.withoutAsking(true, playing = true, restoreWaiting = false))
        assertFalse("player not connected", BrinkAppleImportPolicy.withoutAsking(true, playing = null, restoreWaiting = false))
        assertFalse("another restore waits", BrinkAppleImportPolicy.withoutAsking(true, playing = false, restoreWaiting = true))
        assertFalse("manual import", BrinkAppleImportPolicy.withoutAsking(false, playing = false, restoreWaiting = false))
    }
}

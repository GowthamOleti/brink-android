package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class BrinkGoogleAccountTest {
    @Test fun claimsAreCleanedAndBounded() {
        val account = BrinkGoogleAccounts.fromClaims(" ada@example.com ", "Ada\u0000 Lovelace" + "x".repeat(80), null,
            "https://lh3.googleusercontent.com/a/abc=s96-c")
        assertEquals("ada@example.com", account.email)
        assertEquals(60, account.name.length)
        assertFalse(account.name.contains('\u0000'))
        assertEquals("Ada", account.firstName)
        assertEquals("https://lh3.googleusercontent.com/a/abc=s96-c", account.photoUrl)
    }

    @Test fun invalidEmailsAreRejected() {
        listOf("", "ada", "@example.com", "ada@", "a@b@c", "ada lovelace@example.com").forEach { email ->
            assertThrows(BrinkAccountFailure::class.java) { BrinkGoogleAccounts.fromClaims(email, null, null, null) }
        }
    }

    @Test fun onlyGoogleHostedHttpsAvatarsLoad() {
        assertTrue(BrinkGoogleAccounts.safePhoto("https://lh3.googleusercontent.com/a/abc"))
        assertFalse(BrinkGoogleAccounts.safePhoto("http://lh3.googleusercontent.com/a/abc"))
        assertFalse(BrinkGoogleAccounts.safePhoto("https://googleusercontent.com.evil.test/a"))
        assertFalse(BrinkGoogleAccounts.safePhoto("https://evilgoogleusercontent.com/a"))
        assertFalse(BrinkGoogleAccounts.safePhoto("file:///data/data/club.cred.brink/x"))
        assertNull(BrinkGoogleAccounts.fromClaims("ada@example.com", "Ada", "Ada", "https://example.com/a.png").photoUrl)
    }

    @Test fun userinfoProfileIsParsed() {
        val account = BrinkGoogleAccounts.parseProfile("""{"sub":"1","email":"ada@example.com","email_verified":true,
            "name":"Ada Lovelace","given_name":"Ada","picture":"https://lh3.googleusercontent.com/a/abc=s96-c"}""")
        assertEquals(BrinkGoogleAccount("ada@example.com", "Ada Lovelace", "Ada", "https://lh3.googleusercontent.com/a/abc=s96-c"), account)
        val bare = BrinkGoogleAccounts.parseProfile("""{"sub":"1","email":"ada@example.com","name":null}""")
        assertEquals("", bare.name)
        assertNull(bare.photoUrl)
    }

    @Test fun unverifiedOrMissingEmailIsRefused() {
        assertThrows(BrinkAccountFailure::class.java) { BrinkGoogleAccounts.parseProfile("""{"sub":"1","email":"ada@example.com","email_verified":false}""") }
        assertThrows(BrinkAccountFailure::class.java) { BrinkGoogleAccounts.parseProfile("""{"sub":"1"}""") }
    }

    @Test fun signInMustMatchConnectedDriveAccount() {
        BrinkGoogleAccounts.checkDriveAccount("ada@example.com", null)
        BrinkGoogleAccounts.checkDriveAccount("Ada@Example.com", "ada@example.com")
        assertThrows(BrinkAccountFailure::class.java) { BrinkGoogleAccounts.checkDriveAccount("bob@example.com", "ada@example.com") }
    }

    @Test fun accountRoundTripsThroughPrefsAndCorruptEntriesAreIgnored() {
        val context = RuntimeEnvironment.getApplication()
        val account = BrinkGoogleAccounts.fromClaims("ada@example.com", "Ada Lovelace", "Ada", null)
        BrinkGoogleAccounts.save(context, account)
        assertEquals(account, BrinkGoogleAccounts.read(BrinkGoogleAccounts.prefs(context)))
        BrinkGoogleAccounts.prefs(context).edit().putString("email", "not-an-email").commit()
        assertNull(BrinkGoogleAccounts.read(BrinkGoogleAccounts.prefs(context)))
    }
}

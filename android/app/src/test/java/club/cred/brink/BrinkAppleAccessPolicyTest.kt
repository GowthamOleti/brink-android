package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrinkAppleAccessPolicyTest {
    private val attempt = "brk_" + "a".repeat(43)
    private val authorize = "https://appleid.apple.com/auth/authorize?response_type=code&state=$attempt"

    @Test
    fun acceptsTheAppleAuthorizationEndpointForTheAttemptOnly() {
        assertEquals(authorize, verifiedBrinkAppleAuthorize(authorize, attempt).toString())
        for (url in listOf(authorize.replace("https", "http"), authorize.replace("appleid.apple.com", "appleid.apple.com:443"),
            authorize.replace("appleid.apple.com", "appleid.apple.com@other.example"),
            authorize.replace("appleid.apple.com", "other.example@appleid.apple.com"),
            authorize.replace("/authorize", "/token"), "$authorize#ignored", "$authorize&state=$attempt",
            authorize.replace(attempt, "brk_" + "b".repeat(43)))) {
            assertThrows(IllegalArgumentException::class.java) { verifiedBrinkAppleAuthorize(url, attempt) }
        }
    }
}

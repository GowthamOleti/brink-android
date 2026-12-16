package club.cred.brink

import android.app.Activity
import android.os.Looper
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import java.io.IOException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class BrinkGoogleAccountTest {
    private val app get() = RuntimeEnvironment.getApplication()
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
    @Test fun verifiedIdentityProfileMatchesCredentialAndRequiresVerifiedEmail() {
        fun token(claims: String): String {
            val payload = android.util.Base64.encodeToString(claims.toByteArray(),
                android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
            return "header.$payload.signature"
        }
        val verified = token("""{"sub":"google-123","email":"ada@example.com","email_verified":true,"name":"Ada Lovelace","given_name":"Ada"}""")
        assertEquals("Ada", BrinkGoogleAccounts.verifiedProfile(verified, "ADA@example.com").firstName)
        assertThrows(BrinkAccountFailure::class.java) { BrinkGoogleAccounts.verifiedProfile(verified, "different@example.com") }
        for (claims in listOf(
            """{"email":"ada@example.com","email_verified":false}""",
            """{"email":"ada@example.com","email_verified":"true"}""",
            """{"email":"ada@example.com"}""",
            """{"email_verified":true}""",
            "not valid json",
        )) assertThrows(BrinkAccountFailure::class.java) {
            BrinkGoogleAccounts.verifiedProfile(token(claims), "ada@example.com")
        }
        assertThrows(BrinkAccountFailure::class.java) { BrinkGoogleAccounts.verifiedProfile("bad", "ada@example.com") }
    }

    @Test fun googleServiceErrorsDoNotLookLikeConnectivityErrors() {
        assertTrue(BrinkGoogleAccounts.describe(app, BrinkGoogleSyncHttp(503)).contains("unavailable") ||
            BrinkGoogleAccounts.describe(app, BrinkGoogleSyncHttp(503)).contains("available right now"))
        assertTrue(BrinkGoogleAccounts.describe(app, BrinkGoogleSyncHttp(401)).contains("verify"))
        assertTrue(BrinkGoogleAccounts.describe(app, BrinkGoogleSyncHttp(409)).contains("deletion"))
    }

    private fun api(code: Int) = ApiException(Status(code))

    @Test fun buildsWithoutAWebClientSignInOnTheDevice() {
        assertEquals(BuildConfig.GOOGLE_SYNC_CLIENT_ID.isEmpty(), BrinkGoogleAccounts.deviceSignIn)
    }

    @Test fun deviceSignInAsksOnlyForIdentityAndAlwaysShowsTheChooser() {
        val request = BrinkGoogleAccounts.deviceRequest()
        assertEquals(setOf("openid", "email", "profile"), request.requestedScopes.map { it.scopeUri }.toSet())
        assertEquals(AuthorizationRequest.Prompt.SELECT_ACCOUNT, request.prompt)
    }

    @Test fun preflightNamesMissingPlayServicesAndNetworkBeforeGoogleOpens() {
        assertNull(BrinkGoogleAccounts.preflightProblem(ConnectionResult.SUCCESS, online = true))
        assertEquals(app.getString(BrinkGoogleAccounts.OFFLINE), BrinkGoogleAccounts.preflightProblem(ConnectionResult.SUCCESS, online = false)?.resolve(app))
        assertEquals(app.getString(BrinkGoogleAccounts.NO_PLAY_SERVICES), BrinkGoogleAccounts.preflightProblem(ConnectionResult.SERVICE_MISSING, online = true)?.resolve(app))
        assertEquals(app.getString(BrinkGoogleAccounts.NO_PLAY_SERVICES), BrinkGoogleAccounts.preflightProblem(ConnectionResult.SERVICE_INVALID, online = false)?.resolve(app))
        assertTrue(BrinkGoogleAccounts.preflightProblem(ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED, true)!!.resolve(app).startsWith("Update Google Play services"))
        assertTrue(BrinkGoogleAccounts.preflightProblem(ConnectionResult.SERVICE_DISABLED, true)!!.resolve(app).startsWith("Turn on Google Play services"))
        assertTrue(BrinkGoogleAccounts.preflightProblem(ConnectionResult.SERVICE_UPDATING, true)!!.resolve(app).contains("updating"))
        assertTrue(BrinkGoogleAccounts.preflightProblem(ConnectionResult.SIGN_IN_FAILED, true)!!.resolve(app).contains("code ${ConnectionResult.SIGN_IN_FAILED}"))
    }

    @Test fun signInErrorsGetSpecificMessages() {
        val sha1 = "30:FB:3E:44:91:4B:D4:C7:5E:BD:A0:6D:51:78:D2:16:AA:8B:99:F4"
        assertEquals(app.getString(BrinkGoogleAccounts.CANCELLED), BrinkGoogleAccounts.describe(app, GetCredentialCancellationException()))
        assertEquals(app.getString(BrinkGoogleAccounts.CANCELLED), BrinkGoogleAccounts.describe(app, api(CommonStatusCodes.CANCELED)))
        assertTrue(BrinkGoogleAccounts.describe(app, NoCredentialException()).startsWith("No Google account"))
        assertTrue(BrinkGoogleAccounts.describe(app, api(CommonStatusCodes.SIGN_IN_REQUIRED)).startsWith("Add a Google account"))
        assertEquals(app.getString(BrinkGoogleAccounts.NO_PLAY_SERVICES), BrinkGoogleAccounts.describe(app, api(CommonStatusCodes.API_NOT_CONNECTED)))
        val unregistered = BrinkGoogleAccounts.describe(app, api(CommonStatusCodes.DEVELOPER_ERROR), sha1)
        assertEquals(app.getString(R.string.brink_ui2_google_unregistered_build, app.packageName, sha1), unregistered)
        assertEquals(app.getString(R.string.brink_ui2_google_unregistered_build_no_key, app.packageName),
            BrinkGoogleAccounts.describe(app, api(CommonStatusCodes.DEVELOPER_ERROR)))
        for (offline in listOf(api(CommonStatusCodes.NETWORK_ERROR), UnknownHostException("www.googleapis.com"), IOException("reset")))
            assertTrue(BrinkGoogleAccounts.describe(app, offline).startsWith("Brink couldn't reach Google"))
        // Worker statuses are HTTP answers, not connectivity problems; 404 means its Google routes aren't deployed.
        assertTrue(BrinkGoogleAccounts.describe(app, BrinkGoogleSyncHttp(404)).contains("available right now"))
        val server = BrinkGoogleAccounts.describe(app, BrinkGoogleSyncHttp(500))
        assertTrue(server.contains("HTTP 500") && !server.contains("reach Google"))
        assertTrue(BrinkGoogleAccounts.describe(app, api(CommonStatusCodes.INTERNAL_ERROR)).contains("(${CommonStatusCodes.INTERNAL_ERROR})"))
    }

    @Test fun driveErrorsShareCausesWithSignInButKeepDriveMessages() {
        assertEquals("Google Drive connection cancelled", BrinkGoogleAccounts.describeDrive(app, api(CommonStatusCodes.CANCELED)))
        assertEquals(app.getString(R.string.brink_ui2_drive_access_expired), BrinkGoogleAccounts.describeDrive(app, DriveFailure(401)))
        assertTrue(BrinkGoogleAccounts.describeDrive(app, UnknownHostException("www.googleapis.com")).endsWith("try Google Drive again."))
        assertTrue(BrinkGoogleAccounts.describeDrive(app, api(CommonStatusCodes.DEVELOPER_ERROR), "AA:BB").contains("SHA-1 AA:BB"))
        assertTrue(BrinkGoogleAccounts.describeDrive(app, api(CommonStatusCodes.INTERNAL_ERROR)).contains("test user"))
        assertEquals(app.getString(R.string.brink_ui2_drive_reconnect_account),
            BrinkGoogleAccounts.describeDrive(app, BrinkUserFailure(R.string.brink_ui2_drive_reconnect_account)))
        assertEquals(app.getString(R.string.brink_ui2_drive_connect_failed),
            BrinkGoogleAccounts.describeDrive(app, IllegalStateException("Internal diagnostic")))
    }

    @Test fun signingFingerprintMatchesGoogleCloudFormat() {
        assertEquals("A9:99:3E:36:47:06:81:6A:BA:3E:25:71:78:50:C2:6C:9C:D0:D8:9D", BrinkGoogleAccounts.fingerprint("abc".toByteArray()))
    }

    @Test fun closingTheChooserIsReportedAndReleasesTheButton() {
        val model = BrinkAccountViewModel(RuntimeEnvironment.getApplication())
        model.resolutionResult(Activity.RESULT_CANCELED, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(model.state.value.busy)
        assertEquals(app.getString(BrinkGoogleAccounts.CANCELLED), model.state.value.message)
        assertNull(model.state.value.account)
    }

    @Test fun signInWithoutPlayServicesStopsBeforeGoogleOpens() {
        // Robolectric has no Google Play services package, like a de-Googled phone.
        val model = BrinkAccountViewModel(RuntimeEnvironment.getApplication())
        model.signIn("test", RuntimeEnvironment.getApplication())
        shadowOf(Looper.getMainLooper()).idle()
        val state = model.state.value
        assertFalse(state.busy)
        assertNull(state.resolution)
        assertEquals(app.getString(BrinkGoogleAccounts.NO_PLAY_SERVICES), state.message)
    }
}

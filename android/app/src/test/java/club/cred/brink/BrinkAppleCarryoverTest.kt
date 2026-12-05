package club.cred.brink

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.viewModelScope
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAppleCarryoverTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val attemptId = "brk_" + "a".repeat(43)
    private val buyer = "brk_" + "b".repeat(43)
    private val other = "brk_" + "c".repeat(43)
    private val buyerBackup = iphoneBackupFixture(JSONObject().put("schemaVersion", 1).put("podcasts", JSONArray()
        .put(JSONObject().put("name", "Transferred show").put("feedURL", "https://example.invalid/feed.xml")
            .put("artistName", "Publisher").put("artworkURL", ""))))
    private val requests = LinkedBlockingQueue<Request>()
    private val models = mutableListOf<BrinkAppleAccessViewModel>()
    private lateinit var server: MockWebServer
    private lateinit var api: BrinkAppleAccessApi
    private lateinit var vault: BrinkAppleAccessVault
    @Volatile private var signInToken: String? = buyer
    @Volatile private var accessStatus = 200
    @Volatile private var accessActive: Boolean? = true
    @Volatile private var transferStatus = 200
    @Volatile private var transferDigest = digest(buyerBackup)
    @Volatile private var transferBody = buyerBackup
    @Volatile private var holdCompletion: CountDownLatch? = null

    @Before fun setUp() {
        BrinkStorage.closeForTests()
        app.deleteDatabase("brink-library.db")
        BrinkCatalogStore.save(app, emptyList())
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = respond(request)
        }
        server.start()
        api = BrinkAppleAccessApi(server.url("/").toString().removeSuffix("/"))
        val testKey = SecretKeySpec(ByteArray(16) { it.toByte() }, "AES")
        vault = BrinkAppleAccessVault(app) { testKey }
    }

    @After fun tearDown() {
        holdCompletion?.countDown()
        models.forEach { it.viewModelScope.cancel() }
        server.shutdown()
        BrinkStorage.closeForTests()
    }

    @Test fun existingAccountCanBeManagedWithoutStartingAppleSignInOrCallingTheServer() {
        vault.save(BrinkAppleSession(buyer, Instant.now().plusSeconds(3600)))
        val model = model()
        model.loadSavedSession()
        awaitIdle(model)
        assertTrue(model.state.value.signedIn)
        assertFalse(model.state.value.waitingForBrowser)
        assertTrue(requests.isEmpty())
    }

    @Test fun pendingBrowserSignInSurvivesRestartAndRestoresAccessAndLibrary() {
        signInToken = null
        val first = model()
        val start = beginSignIn(first)
        first.refresh(pendingSignInOnly = true)
        awaitIdle(first)
        assertTrue(first.state.value.waitingForBrowser)
        assertFalse(first.state.value.allowsPlayPurchase)
        assertNull(vault.read())
        val request = requests.single { it.path.endsWith("/complete") }
        assertEquals(attemptId, request.body.getString("id"))
        assertEquals(start.body.getString("challenge"), digest(request.body.getString("verifier").toByteArray()))
        first.viewModelScope.cancel()

        signInToken = buyer
        val reopened = model()
        reopened.refresh(pendingSignInOnly = true)
        awaitIdle(reopened)
        assertTrue(reopened.state.value.signedIn)
        assertEquals(true, reopened.state.value.active)
        assertEquals(true, reopened.state.value.iphoneTransferAvailable)
        assertTrue(reopened.state.value.importAfterSignIn)
        assertFalse(reopened.state.value.allowsPlayPurchase)
        assertNull(vault.readAttempt())
        assertEquals(buyer, vault.read()?.accessToken)
        assertEquals(listOf("GET" to "/v1/entitlements", "HEAD" to "/v1/apple-library/transfer"),
            requests.filter { it.token == buyer }.map { it.method to it.path })
        assertEquals(emptyList<String>(), BrinkCatalogStore.showIds(app))
        val prepared = download(checkNotNull(vault.read()))
        checkNotNull(prepared).use { staged ->
            assertTrue(staged.preview.fromIphone)
            assertEquals(1, staged.preview.shows)
            BrinkStorage.transaction(app) { staged.merge(app) }
        }
        assertEquals(1, BrinkCatalogStore.showIds(app).size)

        val afterRestart = model()
        afterRestart.refresh()
        awaitIdle(afterRestart)
        assertEquals(true, afterRestart.state.value.active)
        assertFalse(afterRestart.state.value.importAfterSignIn)
        assertEquals(2, requests.count { it.path.endsWith("/complete") })
    }

    @Test fun signingOutRevokesAppleAccessAndAnotherAccountKeepsItsOwnStatus() {
        val model = model()
        finishSignIn(model)
        assertTrue(model.state.value.importAfterSignIn)
        model.signOut()
        awaitIdle(model)
        assertTrue(requests.any { it.path == "/v1/auth/revoke" && it.token == buyer })
        assertNull(vault.read())
        assertNull(model.state.value.active)
        assertFalse(model.state.value.importAfterSignIn)

        signInToken = other
        finishSignIn(model)
        assertEquals(false, model.state.value.active)
        assertEquals(false, model.state.value.iphoneTransferAvailable)
        assertFalse(model.state.value.importAfterSignIn)
        assertTrue(model.state.value.allowsPlayPurchase)
        assertEquals(other, vault.read()?.accessToken)
    }

    @Test fun purchaseCheckSurvivesTransferFailureAndLibraryCheckRetries() {
        transferStatus = 503
        val model = model()
        finishSignIn(model)
        assertEquals(true, model.state.value.active)
        assertNull(model.state.value.iphoneTransferAvailable)
        assertFalse(model.state.value.importAfterSignIn)

        transferStatus = 200
        accessStatus = 503
        model.refresh()
        awaitIdle(model)
        assertEquals(true, model.state.value.active)
        assertEquals(R.string.brink_apple_access_unavailable, model.state.value.message)
        assertEquals(true, model.state.value.iphoneTransferAvailable)
        assertTrue(model.state.value.importAfterSignIn)
        assertFalse(model.state.value.allowsPlayPurchase)

        accessStatus = 401
        model.refresh()
        awaitIdle(model)
        assertFalse(model.state.value.signedIn)
        assertNull(model.state.value.active)
        assertFalse(model.state.value.importAfterSignIn)
        assertNull(vault.read())
    }

    @Test fun missingOrMalformedEntitlementBlocksPlayUntilAConclusiveCheck() {
        accessActive = false
        transferStatus = 404
        val model = model()
        finishSignIn(model)
        assertTrue(model.state.value.allowsPlayPurchase)

        accessActive = null
        model.refresh()
        awaitIdle(model)
        assertTrue(model.state.value.signedIn)
        assertNull(model.state.value.active)
        assertFalse(model.state.value.allowsPlayPurchase)

        accessActive = true
        model.refresh()
        awaitIdle(model)
        assertEquals(true, model.state.value.active)
        assertEquals(false, model.state.value.iphoneTransferAvailable)
        assertFalse(model.state.value.importAfterSignIn)
        assertFalse(model.state.value.allowsPlayPurchase)
    }

    @Test fun expiredSessionExpiresLocallyWithoutRequestingPurchaseOrLibrary() {
        vault.save(BrinkAppleSession(buyer, Instant.EPOCH))
        val model = model()
        model.refresh()
        awaitIdle(model)
        assertEquals(R.string.brink_apple_sign_in_expired, model.state.value.message)
        assertNull(vault.read())
        assertFalse(model.state.value.signedIn)
        assertTrue(requests.isEmpty())
    }

    @Test fun cancellingWhileCompletionIsInFlightDiscardsAndRevokesTheLateSession() {
        val completion = CountDownLatch(1)
        holdCompletion = completion
        val model = model()
        beginSignIn(model)
        model.refresh(pendingSignInOnly = true)
        await { requests.any { it.path.endsWith("/complete") } }
        model.cancelSignIn()
        assertTrue(model.state.value.cancellingSignIn)
        completion.countDown()
        awaitIdle(model)
        await { requests.any { it.path == "/v1/auth/revoke" && it.token == buyer } }
        assertFalse(model.state.value.signedIn)
        assertFalse(model.state.value.waitingForBrowser)
        assertFalse(model.state.value.importAfterSignIn)
        assertNull(vault.read())
        assertNull(vault.readAttempt())
        assertFalse(requests.any { it.path.startsWith("/v1/entitlements") || it.path.contains("apple-library") })
    }

    @Test fun incorrectChecksumAndTruncatedFrameNeverLeaveAStagedOrMergedLibrary() {
        val session = BrinkAppleSession(buyer, Instant.now().plusSeconds(600))
        transferDigest = "0".repeat(64)
        assertThrows(IllegalStateException::class.java) { download(session) }
        transferBody = buyerBackup.copyOf(buyerBackup.size / 2)
        transferDigest = digest(transferBody)
        assertThrows(IllegalArgumentException::class.java) { download(session) }
        transferStatus = 404
        assertEquals("missing", assertThrows(IllegalStateException::class.java) { download(session) }.message)
        assertTrue(BrinkCatalogStore.showIds(app).isEmpty())
        assertFalse(app.cacheDir.listFiles().orEmpty().any { it.name.startsWith("brink-iphone-backup-") })
    }

    @Test fun automaticImportSkipsCommittedAndLegacyReceiptsWhileManualImportCanRetry() {
        val session = BrinkAppleSession(buyer, Instant.now().plusSeconds(600))
        val sha256 = digest(buyerBackup)
        fun checkTransfer(automatic: Boolean) = download(session) { sha -> vault.shouldSkipTransfer(automatic, sha) }

        checkNotNull(checkTransfer(automatic = true)).close()
        checkNotNull(checkTransfer(automatic = true)).close()
        assertTrue(BrinkCatalogStore.showIds(app).isEmpty())

        app.noBackupFilesDir.resolve("brink-iphone-transfer-imported").writeText(sha256)
        assertNull(checkTransfer(automatic = true))
        app.noBackupFilesDir.resolve("brink-iphone-transfer-imported").delete()
        val manual = checkNotNull(checkTransfer(automatic = false))
        manual.use { staged ->
            BrinkStorage.transaction(app) {
                staged.merge(app)
                BrinkAppleImportPolicy.recordImport(app, sha256)
            }
        }
        assertNull(checkTransfer(automatic = true))
        checkNotNull(checkTransfer(automatic = false)).close()
    }

    private fun download(session: BrinkAppleSession, skip: (String) -> Boolean = { false }): BrinkIphoneLibraryBackup? =
        api.readIphoneTransfer(session, "missing", "unavailable", skip) { input -> BrinkIphoneLibraryBackup.prepare(app, input) {} }

    private fun model() = BrinkAppleAccessViewModel(app, api, vault).also(models::add)

    private fun beginSignIn(model: BrinkAppleAccessViewModel): Request {
        var authorize: Uri? = null
        model.signIn { authorize = it }
        awaitIdle(model)
        assertEquals("appleid.apple.com", authorize?.host)
        assertEquals(attemptId, authorize?.getQueryParameter("state"))
        assertNotNull(vault.readAttempt())
        return requests.last { it.path.endsWith("/start") }
    }

    private fun finishSignIn(model: BrinkAppleAccessViewModel) {
        beginSignIn(model)
        model.refresh(pendingSignInOnly = true)
        awaitIdle(model)
        assertTrue(model.state.value.signedIn)
    }

    private fun awaitIdle(model: BrinkAppleAccessViewModel) = await { !model.state.value.busy }

    private fun await(condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        assertTrue("Apple operation did not finish", condition())
    }

    private fun respond(exchange: RecordedRequest): MockResponse {
        val input = exchange.body.readUtf8()
        val request = Request(checkNotNull(exchange.method), checkNotNull(exchange.path),
            exchange.getHeader("Authorization")?.removePrefix("Bearer "),
            if (input.isBlank()) JSONObject() else JSONObject(input))
        requests.add(request)
        return when (request.path) {
            "/v1/auth/android/apple/start" -> json(200, JSONObject()
                .put("id", attemptId).put("expiresAt", System.currentTimeMillis() + 600_000)
                .put("authorize", "https://appleid.apple.com/auth/authorize?state=$attemptId"))
            "/v1/auth/android/apple/complete" -> {
                holdCompletion?.await(10, TimeUnit.SECONDS)
                val token = signInToken
                if (token == null) json(202)
                else json(200, BrinkAppleSession(token, Instant.now().plusSeconds(600)).encode())
            }
            "/v1/auth/revoke" -> json(if (request.token in setOf(buyer, other)) 200 else 401)
            "/v1/entitlements" -> when (request.token) {
                buyer -> json(accessStatus, JSONObject().put("active", accessActive))
                other -> json(200, JSONObject().put("active", false))
                else -> MockResponse().setResponseCode(401)
            }
            "/v1/apple-library/transfer" -> when {
                request.token == other -> MockResponse().setResponseCode(404)
                request.token != buyer -> MockResponse().setResponseCode(401)
                request.method == "HEAD" || transferStatus != 200 -> MockResponse().setResponseCode(transferStatus)
                else -> MockResponse().setHeader("X-Brink-SHA256", transferDigest).setBody(Buffer().write(transferBody))
            }
            else -> MockResponse().setResponseCode(500)
        }
    }

    private fun json(status: Int, value: JSONObject = JSONObject()) = MockResponse().setResponseCode(status)
        .setHeader("Content-Type", "application/json").setBody(value.toString())

    private fun digest(value: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(value)
        .joinToString("") { "%02x".format(it) }

    private data class Request(val method: String, val path: String, val token: String?, val body: JSONObject)
}

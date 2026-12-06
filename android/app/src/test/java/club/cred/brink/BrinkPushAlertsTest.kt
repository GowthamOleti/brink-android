package club.cred.brink

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkPushAlertsTest {
    private val token = "f".repeat(22) + ":APA91b" + "X_-9".repeat(34)

    @Test fun identityMatchesWhatTheWorkerAccepts() {
        val first = BrinkPushIdentity.generate()
        val second = BrinkPushIdentity.generate()
        // Backend/notifications: ANONYMOUS_DEVICE_ID and the `Device <secret>` header.
        assertTrue(first.userId.matches(Regex("^device-[0-9a-f]{32}$")))
        assertTrue(first.secret.matches(Regex("^[A-Za-z0-9_-]{32,128}$")))
        assertNotEquals(first.userId, second.userId)
        assertNotEquals(first.secret, second.secret)
        assertThrows(IllegalArgumentException::class.java) { BrinkPushIdentity("account-1", first.secret) }
    }

    @Test fun feedKeyMatchesTheWorkersNormalisation() {
        assertEquals("https://feeds.example.com/show.xml", BrinkPushRoster.feedKey(" HTTP://Feeds.Example.com/Show.xml// "))
        assertEquals(BrinkPushRoster.feedKey("https://a.example/feed"), BrinkPushRoster.feedKey("http://A.example/feed/"))
        assertNotEquals(BrinkPushRoster.feedKey("https://a.example/feed"), BrinkPushRoster.feedKey("https://a.example/feed2"))
    }

    @Test fun memberAndPasswordFeedsNeverReachTheRoster() {
        val feeds = BrinkPushRoster.feeds(listOf(
            "https://feeds.example.com/b.xml", "https://feeds.example.com/a.xml", "http://feeds.example.com/a.xml/",
            "https://www.patreon.com/rss/show?auth=secret", "https://user:pass@feeds.example.com/c.xml",
            "https://feeds.example.com/d.xml?token=abc", "https://private.example.com/locked.xml",
            "", "file:///sdcard/show.xml", "x".repeat(3_000),
        )) { it.contains("private.example.com") }
        assertEquals(listOf("https://feeds.example.com/a.xml", "https://feeds.example.com/b.xml"), feeds)
    }

    @Test fun unchangedRosterIsNotUploadedAgainUntilAWeekPasses() {
        val feeds = listOf("https://feeds.example.com/a.xml")
        val print = BrinkPushRoster.fingerprint(token, true, "1.0", feeds)
        val state = BrinkPushState(BrinkPushIdentity.generate(), print, 1_000)
        assertTrue(BrinkPushRoster.current(state, print, 2_000))
        assertFalse(BrinkPushRoster.current(state, print, 1_000 + 7 * 86_400_000L))
        assertFalse(BrinkPushRoster.current(null, print, 2_000))
        // A clock set back must not hide a registration for good.
        assertFalse(BrinkPushRoster.current(state, print, 500))
        for (changed in listOf(
            BrinkPushRoster.fingerprint(token + "x", true, "1.0", feeds),
            BrinkPushRoster.fingerprint(token, false, "1.0", feeds),
            BrinkPushRoster.fingerprint(token, true, "1.1", feeds),
            BrinkPushRoster.fingerprint(token, true, "1.0", feeds + "https://feeds.example.com/b.xml"),
            BrinkPushRoster.fingerprint(token, true, "1.0", emptyList()),
        )) assertFalse(BrinkPushRoster.current(state, changed, 2_000))
    }

    @Test fun registrationAndRosterUseTheWorkersContract() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("{\"ok\":true}"))
        server.enqueue(MockResponse().setBody("{\"ok\":true}"))
        server.enqueue(MockResponse().setResponseCode(403).setBody("{\"error\":\"device_credential_mismatch\"}"))
        server.start()
        try {
            val origin = server.url("").toString().trimEnd('/')
            val identity = BrinkPushIdentity.generate()
            BrinkPushApi.register(identity, token, alertsAllowed = false, origin = origin)
            val register = server.takeRequest()
            assertEquals("/v1/devices/register", register.path)
            assertEquals("POST", register.method)
            assertEquals("Device ${identity.secret}", register.getHeader("Authorization"))
            val device = JSONObject(register.body.readUtf8())
            assertEquals(identity.userId, device.getString("userId"))
            assertEquals(token, device.getString("deviceToken"))
            assertEquals("android", device.getString("platform"))
            assertEquals(BuildConfig.APPLICATION_ID, device.getString("bundleId"))
            assertFalse(device.getBoolean("notificationsEnabled"))
            assertTrue(device.getBoolean("releaseAlertsEnabled"))

            BrinkPushApi.syncFollows(identity, listOf("https://feeds.example.com/a.xml"), origin)
            val follows = server.takeRequest()
            assertEquals("/v1/follows/sync", follows.path)
            assertEquals("Device ${identity.secret}", follows.getHeader("Authorization"))
            val roster = JSONObject(follows.body.readUtf8())
            assertEquals(identity.userId, roster.getString("userId"))
            assertEquals(1, roster.getJSONArray("follows").length())
            assertEquals("https://feeds.example.com/a.xml", roster.getJSONArray("follows").getJSONObject(0).getString("feedURL"))
            assertTrue(roster.getJSONArray("follows").getJSONObject(0).getBoolean("notificationsEnabled"))

            val refused = assertThrows(BrinkPushHttp::class.java) { BrinkPushApi.syncFollows(identity, emptyList(), origin) }
            assertEquals(403, refused.status)
        } finally { server.shutdown() }
    }
}

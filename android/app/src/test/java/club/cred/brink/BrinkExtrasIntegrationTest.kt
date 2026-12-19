package club.cred.brink

import android.app.Application
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkExtrasIntegrationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val episode = Episode("a", "s", "One", "Show", "", "https://example.org/episode.mp3", 120, "", 0, publishedAt = 1000)
    private val show = Show("s", "Show", "", "", "", 0, listOf(episode), "https://example.org/rss")
    @Before fun reset() {
        BrinkStorage.closeForTests()
        app.deleteDatabase("brink-library.db")
        app.getSharedPreferences("podcast-alarm", 0).edit().clear().commit()
    }
    @After fun close() { BrinkStorage.closeForTests() }

    @Test fun overlappingAlarmRequiresConfirmationAndPreservesBothExistingTimes() {
        BrinkCatalogStore.save(app, listOf(show))
        val at = (System.currentTimeMillis() / 60000 + 3) * 60000
        val first = BrinkAlarm("", "Latest episode", at)
        val previous = BrinkAlarm("b", "Two", at + 60000)
        val next = previous.copy(at = at)
        assertNull(BrinkAlarm.saveForShow(app, "s", first))
        assertNull(BrinkAlarm.saveForShow(app, "other", previous))
        val clash = checkNotNull(BrinkAlarm.saveForShow(app, "other", next))
        assertEquals("Show", clash.name)
        assertEquals(first, BrinkAlarm.read(app, "s"))
        assertEquals(previous, BrinkAlarm.read(app, "other"))
        assertNull(BrinkAlarm.saveForShow(app, "other", next, clash))
        assertEquals(next, BrinkAlarm.read(app, "other"))
        assertEquals(first, BrinkAlarm.read(app, "s"))
    }
    @Test fun legacyAlarmsWarnOtherShowsButAllowEditingTheSameShow() {
        BrinkCatalogStore.save(app, listOf(show))
        val at = (System.currentTimeMillis() / 60000 + 3) * 60000
        val old = BrinkAlarm("a", "One", at)
        BrinkAlarm.replace(app, old)
        assertNotNull(BrinkAlarm.saveForShow(app, "other", old.copy(at = at + 1000)))
        assertNull(BrinkAlarm.saveForShow(app, "s", old.copy(episode = "")))
        assertNull(BrinkAlarm.saveForShow(app, "s", old))
        assertNull(BrinkAlarm.saveForShow(app, "other", old.copy(at = at + 86400000)))
    }

    @Test fun simultaneousShowAlarmsRestoreAndCancelIndependently() {
        val at = System.currentTimeMillis() + 90000
        val one = BrinkAlarm("a","one",at)
        val two = BrinkAlarm("b","two",at)
        BrinkAlarm.replace(app, one, "s")
        BrinkAlarm.replace(app, two, "other")
        BrinkAlarm.claim(app,null,at-1000)
        BrinkAlarm.replace(app,null,"s")
        assertNull(BrinkAlarm.claim(app, at, at, "s"))
        assertEquals(two,BrinkAlarm.claim(app,at,at,"other"))
        assertNull(BrinkAlarm.claim(app,at,at,"other"))
    }
    @Test fun oldAlarmBelongsToItsShowAndLatestResolvesAtPlayback() {
        BrinkCatalogStore.save(app,listOf(show))
        val at = System.currentTimeMillis()+60000
        val alarm = BrinkAlarm("a","one",at)
        BrinkAlarm.replace(app,alarm)
        assertEquals(alarm,BrinkAlarm.forShow(app,"s"))
        assertNull(BrinkAlarm.forShow(app,"other"))
        val latest = alarm.copy(episode="")
        BrinkAlarm.replace(app, latest, "s")
        assertNull(BrinkAlarm.read(app))
        BrinkCatalogStore.save(app,listOf(show.copy(episodes=listOf(episode.copy(id="b",publishedAt=5000),episode))))
        assertEquals("b", BrinkAlarm.resolve(app,"s",latest,at)?.episode)
        assertEquals("a", BrinkAlarm.resolve(app,"s",alarm,at)?.episode)
        assertNull(BrinkAlarm.resolve(app,"other",alarm,at))
    }
    @Test fun actualStartPublishesAnInvitationAndLiveStateAfterRetry() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val host = BrinkRoomHost(scope)
            host.start(true, { throw BindException() }) { "{}" }
            withTimeout(4000) { while (host.status !is RoomStatus.Failed) delay(10) }
            var count = 0
            host.start(true, { BrinkLocalRoom(InetAddress.getByName("127.0.0.1") as Inet4Address,"join".toByteArray()) }) {
                """{"audioTime":${++count},"paused":false}"""
            }
            assertTrue(host.status is RoomStatus.Starting)
            withTimeout(4000) { while (host.status !is RoomStatus.Ready) delay(10) }
            val link = URI((host.status as RoomStatus.Ready).link)
            fun get(route: String) = Socket(link.host,link.port).use {
                it.soTimeout = 3000
                it.getOutputStream().write("GET ${link.path}$route HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                it.getInputStream().bufferedReader().readText()
            }
            assertTrue(get("").endsWith("join"))
            assertTrue(get("state").contains("\"audioTime\":1"))
            withTimeout(4000) { while (count < 2) delay(20) }
            assertTrue(get("state").contains("\"audioTime\":2"))
            host.stop()
            assertEquals(RoomStatus.Idle,host.status)
        } finally { scope.cancel() }
        Unit
    }
    @Test fun mixFitsBudgetAvoidsDuplicatesAndHonoursPreference() {
        fun pick(id:String, min:Int, score:Int=0) = CommutePick(episode.copy(id=id,showId=id),min*60000L,score)
        val list = listOf(pick("a",20),pick("b",17),pick("c",13),pick("c",13),pick("d",30,8),pick("e",31,100))
        assertEquals(listOf("d"),BrinkCommute.fit(list,30).map { it.episode.id })
        assertEquals(1800000L,BrinkCommute.fit(list.take(4),30).sumOf { it.ms })
        assertTrue(BrinkCommute.fit(list,10).isEmpty())
    }
    @Test fun flipMustBeDeliberateAndSustained() {
        val detector = FaceDownGesture()
        assertFalse(detector.accept(-9.8f,5))
        assertFalse(detector.accept(-9.8f,900))
        detector.accept(9.8f,1000)
        assertFalse(detector.accept(-9.8f,1050))
        detector.accept(0f,1250)
        assertFalse(detector.accept(-9.8f,1700))
        assertTrue(detector.accept(-9.8f,2400))
        assertFalse(detector.accept(-9.8f,3300))
    }
    @Test fun momentsBoundedAndAdsExcluded() {
        val text = "My advice is to start small and keep the first step simple."
        val cues = listOf(TranscriptCue(0,2000,text+" Our sponsor is a test.")) +
            (1..100).map { TranscriptCue(it*60000L,it*60000L+2000,text) }
        val moments = BrinkAutoMoments.select("a", cues)
        assertEquals(6,moments.size)
        assertEquals(60000L,moments.first().positionMs)
        assertTrue(moments.zipWithNext().all { it.second.positionMs - it.first.positionMs >= 180000 })
    }
    @Test fun liveStreamsAreIsolatedFromOrdinaryEpisodes() {
        val xml = """<rss xmlns:podcast="https://podcastindex.org/namespace/1.0"><channel><title>Show</title>
        <podcast:liveItem status="ended"><title>Old</title><enclosure url="https://example.org/old"/></podcast:liveItem>
        <podcast:liveItem status="live" start="2026-01-01T00:00:00+0000" end="2026-01-01T02:00:00Z"><title>Event</title>
        <podcast:alternateEnclosure type="audio/mpeg"><podcast:source uri="https://example.org/live"/></podcast:alternateEnclosure></podcast:liveItem>
        <item><title>Episode</title><enclosure url="https://example.org/ordinary"/></item></channel></rss>"""
        val parsed = BrinkFeedParser.parse(xml,show)
        assertEquals("Episode",parsed.episodes.single().title)
        val stream = parsed.liveBroadcasts.single()
        assertEquals("Event",stream.title)
        assertEquals(7200000L, stream.end - stream.start)
        assertTrue(stream.active(stream.start))
        assertFalse(stream.active(stream.end))
        assertFalse(stream.active(stream.start-1))
    }
    @Test fun directoryRejectsUnsafeAndBrokenStreams() {
        val rows = BrinkStreams.decode("""[{"name":"A","url_resolved":"https://audio.example.org/a"},
            {"name":"Copy","url":"https://audio.example.org/a"},{"name":"B","url":"http://example.org/"},
            {"name":"C","url":"https://example.org/b","lastcheckok":0},{"name":"D","url":"https://127.0.0.1/a"}]""")
        assertEquals(listOf("A"),rows.map { it.name })
    }
    @Test fun settingsRoundTrip() {
        val store = BrinkPlaybackSettingsStore(app)
        val original = store.snapshot()
        val updated = original.copy(flipToPause=true,autoBookmarks=true,liveAlerts=true)
        store.save(updated)
        assertEquals(updated,store.snapshot())
    }

    @Test fun ordinaryLanguageSearchLeadsToWorkingDestinations() {
        val queries = mapOf("wake up" to BrinkTool.Alarm, "commute" to BrinkTool.Mix, "live radio" to BrinkTool.Radio,
            "skip intro" to BrinkTool.Boundaries, "listen together" to BrinkTool.Together, "spaced repetition" to BrinkTool.Review)
        for ((term, tool) in queries) {
            assertEquals(term,tool,BrinkTool.matching(term) { id -> when (id) {
                R.string.brink_radio -> "Live radio"
                R.string.brink_together -> "Listen together"
                else -> ""
            } }.firstOrNull())
        }
        val pages = BrinkSettingsIndex.entries.associate { it.title to it.category }
        assertEquals(BrinkSettingsCategory.Bookmarks,pages[R.string.brink_autobookmarks])
        assertEquals(BrinkSettingsCategory.AdSkipping,pages[R.string.brink_repeat_ads])
        assertEquals(BrinkSettingsCategory.Notifications,pages[R.string.brink_livealerts])
        assertEquals(BrinkSettingsCategory.General,pages[R.string.brink_ui_playback_speed_afec2b])
    }
}

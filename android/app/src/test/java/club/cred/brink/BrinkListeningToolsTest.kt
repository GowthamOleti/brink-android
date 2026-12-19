package club.cred.brink

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkListeningToolsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val day = 86_400_000L
    private val episode = Episode("a","show","Science: Bees","Show","","https://audio.example.org/bees.mp3",120,"",0)
    @Test fun scoresExcludeBacklogAndNewReleases() {
        val facts = (1..15).map { BrinkNeverSkip.Fact(day * it, it == 6, it in 7..9, "science") }
        assertFalse(BrinkNeverSkip.score(facts, 16 * day).show)
        assertTrue(BrinkNeverSkip.score(facts, 17 * day).show)
        assertFalse(BrinkNeverSkip.score(facts, 18 * day).show)
        assertFalse(BrinkNeverSkip.score(facts.map { it.copy(finished = false) }, 17 * day).show)
        assertEquals("science", BrinkNeverSkip.topic(episode))
        assertEquals("space", BrinkNeverSkip.topic(episode.copy(link = "https://example.org/podcast/12-space/today")))
        val mixed = facts.map { if (it.published > 10 * day) it.copy(topic = "other") else it }
        val score = BrinkNeverSkip.score(mixed, 30 * day)
        assertFalse(score.show)
        assertEquals(setOf("science"), score.topics)
    }

    @Test fun reviewsAreDueAndResetWithoutLosingNotes() {
        val b = Bookmark("audio", 1200)
        val now = 100 * day
        val old = BrinkReviewRecord(now - 9 * day, applicationNote = "note")
        fun due(r: BrinkReviewRecord, t: Long) = BrinkWeeklyReviewPolicy.weekly(listOf(b), mapOf("audio@1200" to r), t)
        assertEquals(listOf(b), due(old, now))
        val first = old.graded(now,true)
        assertTrue(due(first, now + day).isEmpty())
        assertEquals(listOf(b), due(first, now + day * 3))
        val second = first.graded(now + day * 3,true)
        assertEquals(now + day * 10, second.dueAt)
        val reset = second.graded(now + day * 10,false)
        assertEquals(now + day * 11, reset.dueAt)
        assertEquals("note",reset.applicationNote)
        assertEquals(0,reset.step)
    }

    @Test fun reviewGradesPersistAcrossReopening() {
        BrinkStorage.closeForTests()
        try {
            val old = BrinkReviewRecord(day, true, "ideas")
            val store = BrinkWeeklyReviewStore(app)
            assertTrue(store.save("a@0", old))
            val grade = old.graded(2 * day, true)
            assertTrue(store.save("a@0", grade))
            BrinkStorage.closeForTests()
            assertEquals(grade, BrinkWeeklyReviewStore(app).records()["a@0"])
        } finally { BrinkStorage.closeForTests() }
    }

    @Test fun manuallyCompletedEpisodesAloneDoNotCount() {
        val state = BrinkState(completed = setOf(episode.id))
        assertFalse(BrinkNeverSkip.fact(episode, state).finished)
        val played = state.copy(resumes = mapOf(episode.id to ListeningEntry(episode.id, 110000, 105000, day)))
        assertTrue(BrinkNeverSkip.fact(episode, played).finished)
    }

    @Test fun rolloverReplacementCancellationAndStaleAlarm() {
        val now = ZonedDateTime.parse("2026-03-07T20:00:00-05:00[America/New_York]")
        assertEquals(now.plusDays(1).withHour(8).toInstant().toEpochMilli(),BrinkAlarm.next(now,8,0))
        val at = System.currentTimeMillis() + 60_000
        val a = BrinkAlarm("a","Show",at)
        BrinkAlarm.replace(app,a)
        BrinkAlarm.replace(app,a.copy(at=at+500))
        assertNull(BrinkAlarm.claim(app,at,at))
        assertEquals("a",BrinkAlarm.claim(app,at+500,at+500)?.episode)
        assertNull(BrinkAlarm.claim(app,at+500,at+501))
        BrinkAlarm.replace(app,a)
        BrinkAlarm.replace(app,null)
        assertNull(BrinkAlarm.claim(app,at,at))
        BrinkAlarm.replace(app,a)
        assertNull(BrinkAlarm.claim(app,at,at+600_000))
        assertNull(BrinkAlarm.read(app))
    }

    @Test fun booksSpanCuesAndCountDistinctEpisodes() {
        val cues = "book called Atomic Habits by James Clear".split(" ").mapIndexed { i, word ->
            TranscriptCue(500L+i*200,700L+i*200,word)
        }
        val books = BrinkBookMentions.find("Book: Atomic Habits by James Clear",cues)
        assertEquals(listOf(BrinkBook("Atomic Habits",500L,"James Clear")),books)
        assertTrue(BrinkBookMentions.find("The book is good.",emptyList()).isEmpty())
        val adjacent = listOf(TranscriptCue(1000,2000,"The book is good."), TranscriptCue(2200,3500,"Book: Dune by Frank Herbert"))
        assertEquals(listOf(BrinkBook("Dune",2200,"Frank Herbert")),BrinkBookMentions.find("",adjacent))
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            fun votes(id: String, transcript: Boolean) = BrinkBookMentions.index(dir,"show",id,books,transcript)
            assertTrue(votes("1",false).isEmpty())
            assertTrue(votes("1",true).isEmpty())
            assertEquals(listOf("Atomic Habits" to 2), votes("2",true))
        } finally { dir.deleteRecursively() }
    }

    @Test fun roomsRejectCredentialsAndLocalFiles() {
        val feed = "https://example.org/rss"
        assertTrue(brinkRoomEligible(feed,episode))
        assertFalse(brinkRoomEligible("$feed?token=abc",episode))
        assertFalse(brinkRoomEligible(feed,episode.copy(feedUrl="$feed?secret=abc")))
        for (url in listOf("file:///tmp/show","http://example.org/song","https://192.168.1.1/show",
            "https://user:secret@example.org/show",episode.audio+"?signature=abc","https://media.local/file"))
            assertFalse(url,brinkRoomEligible(feed,episode.copy(audio=url)))
    }

    @Test fun onlyInvitedGuestsCanReadLocalState() {
        BrinkLocalRoom(InetAddress.getByName("127.0.0.1") as Inet4Address,"join".toByteArray()).use { room ->
            val link = URI(room.invitation)
            fun get(path: String, method: String = "GET") = Socket(link.host,link.port).use {
                it.soTimeout = 3000
                it.getOutputStream().write("$method $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                it.getInputStream().bufferedReader().readText()
            }
            assertTrue(get(link.path).contains("404"))
            room.update("""{"paused":true}""")
            assertTrue(get(link.path).endsWith("join"))
            assertTrue(get(link.path+"state").contains("\"paused\":true"))
            assertTrue(get("/state").contains("404"))
            assertTrue(get(link.path+"state","PUT").contains("404"))
        }
    }
}

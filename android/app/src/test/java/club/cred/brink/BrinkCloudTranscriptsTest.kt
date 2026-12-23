package club.cred.brink

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkCloudTranscriptsTest {
    private val scope = "a".repeat(64)

    private fun catalog(json: String, maxWords: Int = BrinkCloudTranscripts.MAX_WORDS) =
        BrinkCloudTranscripts.parseCatalog(ByteArrayInputStream(json.toByteArray()), maxWords = maxWords)

    private fun ready(segments: String, seconds: Double = 10.0, key: String = scope, status: String = "ready") =
        """{"status":"$status","key":"$key","audioSeconds":$seconds,"locators":["x","y"],"suggestedAds":[{"start":1,"end":2}],
           "transcript":{"detectedLanguage":"en","segments":[$segments]}}"""

    @Test fun scopeMatchesTheWorkersTranscriptKey() {
        val inner = BrinkCloudTranscripts.sha256("https://cdn.example.com/a.mp3")
        val expected = BrinkCloudTranscripts.sha256("playback.v1:$inner:guid-1")
        assertEquals(expected, BrinkCloudTranscripts.scope("  https://cdn.example.com/a.mp3\n", "﻿guid-1 "))
        assertEquals("a b c", BrinkCloudTranscripts.clean(" a\t\tb﻿c "))
        // Known SHA-256 vector, so the hex encoding is the worker's.
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", BrinkCloudTranscripts.sha256("abc"))
    }

    @Test fun policyValidationFollowsTheIphone() {
        val live = """{"schema":1,"mode":"active","smartSkip":true,"liveOpening":false,"firstTextSeconds":12,"revision":0,"adRevision":0,"episodes":{}}"""
        val policy = BrinkCloudTranscripts.parsePolicy(live)!!
        assertTrue(policy.permitsPreparedRead(scope))
        assertEquals("brink-reader-verified-v2", policy.version(scope))
        assertNull(BrinkCloudTranscripts.parsePolicy(live.replace("\"active\"", "\"other\"")))
        assertNull(BrinkCloudTranscripts.parsePolicy(live.replace("\"firstTextSeconds\":12", "\"firstTextSeconds\":2")))
        assertNull(BrinkCloudTranscripts.parsePolicy(live.replace("{}", "{\"NOTHEX\":1}")))
        val revised = BrinkCloudTranscripts.parsePolicy(live.replace("{}", "{\"$scope\":3}"))!!
        assertFalse(revised.permitsPreparedRead(scope))
        assertEquals("brink-reader-verified-v2-r3", revised.version(scope))
        assertFalse(BrinkCloudTranscripts.parsePolicy(live.replace("\"active\"", "\"local\""))!!.permitsPreparedRead(scope))
        assertNull(BrinkCloudTranscripts.parsePolicy(" ".repeat(BrinkCloudTranscripts.MAX_POLICY_BYTES) + live))
    }

    @Test fun preparedUrlCarriesOnlyTheDigest() {
        val url = BrinkCloudTranscripts.preparedUrl(scope, BrinkCloudTranscripts.Policy.standard.copy(adRevision = 4))
        assertEquals("${BrinkCloudTranscripts.ENDPOINT}/api/transcript/prepared?key=$scope&locate=1&ads=4", url)
    }

    @Test fun readyCatalogParsesWordsAndJoinsWhisperSuffixes() {
        val parsed = catalog(ready("""{"start":0,"duration":0.4,"text":" Hello"},{"start":0.4,"duration":0.1,"text":","},
            {"start":0.6,"duration":0.3,"text":" it"},{"start":0.9,"duration":0,"text":"'s"},{"start":1.2,"duration":0.5,"text":" me","speaker":1}"""))!!
        assertTrue(parsed.valid(scope))
        assertEquals(listOf("Hello,", "it's", "me"), parsed.words.map { it.text })
        assertEquals(TranscriptCue(0, 500, "Hello,"), parsed.words[0])
        assertEquals(1150, parsed.words[1].endMs) // a zero-length suffix gets the iPhone's 0.25 s
        assertFalse(BrinkTranscriptSources.untimed(parsed.words))
    }

    @Test fun catalogValidationRejectsWhatTheIphoneRejects() {
        val word = """{"start":0,"duration":1,"text":"hi"}"""
        assertFalse(catalog(ready(word, key = "b".repeat(64)))!!.valid(scope))
        assertFalse(catalog(ready(word, status = "pending"))!!.valid(scope))
        assertFalse(catalog(ready(word, seconds = 0.0))!!.valid(scope))
        assertFalse(catalog(ready(""))!!.valid(scope))
        // Past the audio by more than 2 s, out of order, or negative.
        assertFalse(catalog(ready("""{"start":9,"duration":3.5,"text":"late"}"""))!!.valid(scope))
        assertFalse(catalog(ready("""{"start":2,"duration":1,"text":"b"},{"start":1,"duration":1,"text":"a"}"""))!!.valid(scope))
        assertFalse(catalog(ready("""{"start":-1,"duration":1,"text":"a"}"""))!!.valid(scope))
        assertTrue(catalog(ready("""{"start":9,"duration":2.5,"text":"edge"}"""))!!.valid(scope))
    }

    @Test fun catalogCapsWordsAndBytes() {
        val words = (0 until 20).joinToString(",") { """{"start":$it,"duration":0.5,"text":"w$it"}""" }
        assertNull(catalog(ready(words, seconds = 30.0), maxWords = 10))
        assertNotNull(catalog(ready(words, seconds = 30.0), maxWords = 20))
        val big = ready(words, seconds = 30.0).toByteArray()
        assertTrue(runCatching { BrinkCloudTranscripts.parseCatalog(ByteArrayInputStream(big), maxBytes = 64) }.isFailure)
    }

    @Test fun preparedProofAndHintsSurviveAtomicCacheRoundTrip() {
        val digest = "c".repeat(64)
        val hint = "f".repeat(24)
        val json = ready("""{"start":1,"duration":0.3,"text":"hello"}""").replace(
            """"locators":["x","y"]""", """"locators":["$hint"],"audioProof":{"bytes":256,"parts":[
                {"offset":0,"length":256,"end":10,"digest":"$digest"}]}""")
        val parsed = catalog(json)!!
        assertEquals(hint, parsed.proof!!.parts.single().locator)
        val file = java.io.File.createTempFile("studio", ".cache")
        try {
            val entry = BrinkStudioCache.Entry(parsed.words, parsed.proof)
            BrinkStudioCache.write(file, scope, "v1", entry)
            assertEquals(entry, BrinkStudioCache.read(file, scope, "v1"))
            assertNull(BrinkStudioCache.read(file, scope, "v2"))
            assertNull(BrinkStudioCache.read(file, "wrong", "v1"))
        } finally { file.delete() }
        assertNull(catalog(json.replace(digest, "bad"))!!.proof)
        assertNull(catalog(json.replace(hint, "invalid"))!!.proof)
    }

    @Test fun onlyVerifiedSpansDriveTiming() {
        val words = listOf(TranscriptCue(0, 400, "Hello"), TranscriptCue(500, 900, "there"))
        val reading = BrinkCloudTranscripts.present(words, emptyList())
        assertFalse(reading.timed)
        assertEquals(listOf(TranscriptCue(0, 0, "Hello there")), reading.cues)
        val shifted = BrinkCloudTranscripts.present(words, listOf(BrinkVerifiedSpan(.45, 1.0, 5.0)))
        assertTrue(shifted.timed)
        assertEquals(listOf(TranscriptCue(0, 0, "Hello"), TranscriptCue(5500, 5900, "there")), shifted.cues)
    }

    @Test fun readingCopyBreaksAtPausesLengthAndCharacters() {
        val words = listOf(TranscriptCue(0, 300, "One"), TranscriptCue(400, 700, "two."), TranscriptCue(2_000, 2_300, "Three"))
        assertEquals(listOf("One two.", "Three"), BrinkCloudTranscripts.readingCopy(words).map { it.text })
        val long = List(30) { TranscriptCue(it * 300L, it * 300L + 250, "word") }
        assertTrue(BrinkCloudTranscripts.readingCopy(long).size >= 2) // 7 s utterance cap
        val phrases = listOf(TranscriptCue(0, 4_000, "Already a whole sentence here."), TranscriptCue(4_000, 8_000, "And another one."))
        assertEquals(phrases.map { it.text }, BrinkCloudTranscripts.readingCopy(phrases).map { it.text })
    }

    @Test fun sourceOrderMatchesTheIphone() {
        val timedPublisher = listOf(TranscriptCue(0, 1000, "publisher"))
        val untimedPublisher = listOf(TranscriptCue(0, 0, "publisher text"))
        val timedCloud = BrinkCloudTranscript(listOf(TranscriptCue(0, 500, "cloud")), timed = true)
        val readingCloud = BrinkCloudTranscript(listOf(TranscriptCue(0, 0, "cloud text")), timed = false)
        assertEquals(BrinkLoadedTranscript(timedPublisher, BrinkTranscriptSource.Publisher),
            BrinkCloudTranscripts.choose(timedPublisher, timedCloud))
        assertEquals(BrinkLoadedTranscript(timedCloud.cues, BrinkTranscriptSource.Cloud),
            BrinkCloudTranscripts.choose(untimedPublisher, timedCloud))
        assertEquals(BrinkLoadedTranscript(untimedPublisher, BrinkTranscriptSource.Publisher),
            BrinkCloudTranscripts.choose(untimedPublisher, readingCloud))
        assertEquals(BrinkLoadedTranscript(readingCloud.cues, BrinkTranscriptSource.Cloud),
            BrinkCloudTranscripts.choose(emptyList(), readingCloud))
        assertEquals(BrinkLoadedTranscript(timedCloud.cues, BrinkTranscriptSource.Cloud),
            BrinkCloudTranscripts.choose(null, timedCloud))
        assertNull(BrinkCloudTranscripts.choose(null, null))
    }

    @Test fun privateAndLocalEpisodesNeverAsk() {
        val episode = Episode(id = "e", showId = "s", title = "t", showTitle = "s", description = "", audio = "https://cdn.example.com/a.mp3",
            durationSeconds = 60, date = "", artwork = 0, guid = "guid-1")
        assertTrue(BrinkCloudTranscripts.requestable(episode, privateFeed = false))
        assertFalse(BrinkCloudTranscripts.requestable(episode, privateFeed = true))
        assertFalse(BrinkCloudTranscripts.requestable(episode.copy(guid = " "), privateFeed = false))
        assertFalse(BrinkCloudTranscripts.requestable(episode.copy(audio = "content://media/1"), privateFeed = false))
        assertFalse(BrinkCloudTranscripts.requestable(episode.copy(audio = "https://cdn.example.com/a.mp3?auth_token=x"), privateFeed = false))
        assertFalse(BrinkCloudTranscripts.requestable(episode.copy(audio = "https://c10.patreonusercontent.com/a.mp3"), privateFeed = false))
    }

    @Test fun cachedPreparedTranscriptIsReadableOfflineWithoutRequestingPolicy() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val episode = readEpisode("offline")
        val key = BrinkCloudTranscripts.scope(episode.audio, episode.guid)
        val calls = mutableListOf<String>()
        var network = true
        fun reader() = BrinkCloudTranscripts.Reader(connect = { url, _ ->
            calls += URL(url).path
            if (url.endsWith("/policy")) connection(url, policy())
            else connection(url, ready("""{"start":0,"duration":1,"text":"Cached"}""", key = key))
        }, canUseNetwork = { network })
        val fetched = reader().transcript(app, episode)
        assertEquals("Cached", fetched!!.words.single().text)
        assertEquals(listOf("/api/transcript/policy", "/api/transcript/prepared"), calls)
        calls.clear()
        network = false
        val offline = checkNotNull(reader().transcript(app, episode))
        assertEquals(fetched, offline)
        val reading = checkNotNull(BrinkCloudTranscripts.choose(null, BrinkCloudTranscripts.present(offline.words, emptyList())))
        assertEquals(BrinkTranscriptSource.Cloud, reading.source)
        assertTrue(BrinkTranscriptSources.untimed(reading.cues))
        assertNull(reader().transcript(app, readEpisode("uncached")))
        assertTrue(calls.isEmpty())
    }

    @Test fun aDroppedReadRetriesOnlyOnceAndReturnsThePreparedWords() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val episode = readEpisode("timeout")
        val key = BrinkCloudTranscripts.scope(episode.audio, episode.guid)
        var reads = 0
        val reader = BrinkCloudTranscripts.Reader(connect = { url, _ ->
            if (url.endsWith("/policy")) connection(url, policy())
            else {
                reads++
                if (reads == 1) connection(url, "", failure = SocketTimeoutException())
                else connection(url, ready("""{"start":0,"duration":1,"text":"Recovered"}""", key = key))
            }
        }, canUseNetwork = { true })
        assertEquals("Recovered", reader.transcript(app, episode)!!.words.single().text)
        assertEquals(2, reads)
    }

    @Test fun denialsAndCatalogMissesDontRetryAndLaterLookupsCanSucceed() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val episode = readEpisode("retry")
        val key = BrinkCloudTranscripts.scope(episode.audio, episode.guid)
        var reads = 0
        val reader = BrinkCloudTranscripts.Reader(connect = { url, _ ->
            if (url.endsWith("/policy")) connection(url, policy())
            else when (++reads) {
                1 -> connection(url, "", status = 403)
                2 -> connection(url, "", status = 204)
                else -> connection(url, ready("""{"start":0,"duration":1,"text":"Now ready"}""", key = key))
            }
        }, canUseNetwork = { true })
        assertTrue(runCatching { reader.transcript(app, episode) }.exceptionOrNull() is IOException)
        assertEquals(1, reads)
        assertNull(reader.transcript(app, episode))
        assertEquals(2, reads)
        assertEquals("Now ready", reader.transcript(app, episode)!!.words.single().text)
        assertEquals(3, reads)
    }

    private fun policy() =
        """{"schema":1,"mode":"active","smartSkip":true,"liveOpening":false,"firstTextSeconds":12,"revision":0,"adRevision":0,"episodes":{}}"""

    private fun readEpisode(id: String) = Episode(id = "test-$id", showId = "s", title = "t", showTitle = "s",
        description = "", audio = "https://cdn.example.com/$id.mp3", durationSeconds = 60, date = "", artwork = 0, guid = id)

    private fun connection(url: String, body: String, status: Int = 200, failure: IOException? = null) =
        object : HttpURLConnection(URL(url)) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode(): Int { failure?.let { throw it }; return status }
            override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
        }

    @Test fun explicitWordsAreMaskedWithoutChangingLength() {
        val text = "What the fuck, this is shitty. Classic pass."
        val masked = BrinkTranscriptExplicitWords.mask(text)
        assertEquals("What the f•••, this is s•••••. Classic pass.", masked)
        assertEquals(text.length, masked.length)
        assertEquals("M•••••••••••", BrinkTranscriptExplicitWords.mask("Motherfucker"))
    }
}

package club.cred.brink

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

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
        assertSame(timedPublisher, BrinkCloudTranscripts.choose(timedPublisher, timedCloud))
        assertSame(timedCloud.cues, BrinkCloudTranscripts.choose(untimedPublisher, timedCloud))
        assertSame(untimedPublisher, BrinkCloudTranscripts.choose(untimedPublisher, readingCloud))
        assertSame(readingCloud.cues, BrinkCloudTranscripts.choose(emptyList(), readingCloud))
        assertSame(timedCloud.cues, BrinkCloudTranscripts.choose(null, timedCloud))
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

    @Test fun explicitWordsAreMaskedWithoutChangingLength() {
        val text = "What the fuck, this is shitty. Classic pass."
        val masked = BrinkTranscriptExplicitWords.mask(text)
        assertEquals("What the f•••, this is s•••••. Classic pass.", masked)
        assertEquals(text.length, masked.length)
        assertEquals("M•••••••••••", BrinkTranscriptExplicitWords.mask("Motherfucker"))
    }

    @Test fun studioPlaybackKeyMatchesPublishedVergecastRecording() {
        val audio = "https://www.podtrac.com/pts/redirect.mp3/pdst.fm/e/pscrb.fm/rss/p/mgln.ai/e/257/traffic.megaphone.fm/VMP4811902886.mp3"
        assertEquals("c7c990d4df23327cec7d6b6646b210c56e5e4eb218267df4dc676e9e8e0cb4ac",
            BrinkCloudTranscripts.scope(audio, "693e31d0-fb26-11f1-a8b9-2331ca311f74"))
    }

    @Test fun pausedTodayExplainedCanOpenStudioBeforePlaybackWithoutAnRssTranscript() {
        val e = Episode("today", "vox", "How to make a Christmas classic", "Today, Explained", "",
            "https://www.podtrac.com/pts/redirect.mp3/pdst.fm/e/pscrb.fm/rss/p/mgln.ai/e/257/traffic.megaphone.fm/VMP3310061239.mp3",
            1783, "", 0, feedUrl = "https://feeds.megaphone.fm/VMP5705694065", guid = "7dcd9938-d05c-11f0-a63b-ab7e3e8a442a")
        val preview = BrinkCatalogCodec.episode(BrinkCatalogCodec.preview(BrinkCatalogCodec.episode(e)), false)
        assertEquals("ff83d92ccc48661dcaad642a5df7f5c04b916390f130c6f3c0d559d10dc099ed",
            BrinkCloudTranscripts.scope(preview.audio, preview.guid))
        assertFalse(BrinkPlayerFeatureAvailability.transcript(preview, BrinkState(current = preview)))
        assertTrue(BrinkPlayerFeatureAvailability.canRequestStudio(preview, true, true))
        assertFalse(BrinkPlayerFeatureAvailability.canRequestStudio(preview, false, true))
        assertFalse(BrinkPlayerFeatureAvailability.canRequestStudio(preview, true, false))
        assertFalse(BrinkPlayerFeatureAvailability.canRequestStudio(preview.copy(feedUrl = "https://example.org/rss?token=x"), true, true))
    }
}

package club.cred.brink

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkSharingTest {
    private val episode = Episode("e1", "s1", "The Episode", "The Show", "", "https://cdn.example.com/e1.mp3", 3600, "", 0,
        feedUrl = "https://example.com/feed.xml", guid = "guid-1", link = "")

    @org.junit.Before fun offline() { BrinkWebShareLinks.networkEnabled = false }

    @Test fun linksRoundTripAndCarryTheRange() {
        val uri = requireNotNull(BrinkShareLinks.link(episode, 754_000, 784_000))
        assertEquals("brink", uri.scheme)
        val parsed = requireNotNull(BrinkShareLinks.parse(uri))
        assertEquals(BrinkShareLinks.Request("https://example.com/feed.xml", "guid-1", "https://cdn.example.com/e1.mp3", 754_000, 784_000), parsed)
        assertEquals(parsed, BrinkShareLinks.parse(BrinkShareLinks.uri(parsed)))
        assertNull(BrinkShareLinks.link(episode.copy(feedUrl = ""), 0))
    }

    @Test fun inboundParserRejectsUnsafeOrUnknownInput() {
        fun parse(raw: String) = BrinkShareLinks.parse(Uri.parse(raw))
        assertNull(parse("brink://episode?feed=http://example.com/f&guid=g"))
        assertNull(parse("brink://episode?feed=https://example.com/f"))
        assertNull(parse("brink://episode?feed=https://example.com/f&guid=g&play=1"))
        assertNull(parse("brink://show?feed=https://example.com/f&guid=g"))
        assertNull(parse("https://episode?feed=https://example.com/f&guid=g"))
        assertNull(parse("brink://episode?feed=https://example.com/f&guid=g&t=-4"))
        assertNull(parse("brink://episode?feed=https://example.com/f&guid=g&t=999999999"))
        assertEquals(null, parse("brink://episode?feed=https://example.com/f&guid=g&t=30&end=10")?.endMs)
    }

    @Test fun shareTextIncludesQuoteTimeAndTheBrinkWebLink() {
        val text = BrinkShareLinks.shareText(RuntimeEnvironment.getApplication(), episode, 90_000, quote = "  A   memorable\nline ")
        assertTrue(text.startsWith("“A memorable line”"))
        assertTrue(text.contains("From 1:30"))
        val link = text.lines().last()
        assertTrue(link, link.startsWith("https://trybrink.app/p/") && link.endsWith("?time=90"))
        assertFalse(text.contains("brink://"))
        assertEquals("1:02:03", BrinkShareLinks.clock(3_723_000))
    }

    @Test fun episodeSharePrefersBrinkEvenWithAPublisherPage() = kotlinx.coroutines.runBlocking {
        val item = episode.copy(link = "https://example.com/episode")
        val text = BrinkShareLinks.shortShareText(RuntimeEnvironment.getApplication(), item)
        val url = Uri.parse(text.lines().last())
        assertEquals("trybrink.app", url.host)
        assertFalse(text.contains(item.link))
        val opened = BrinkShareLinks.parse(Uri.parse("brink://podcast?d=${url.lastPathSegment}"))
        assertEquals(BrinkShareLinks.Request(item.feedUrl, item.guid, item.audio, 0), opened)
    }

    @Test fun webLinksMatchTheIphoneTokenFormat() {
        val art = episode.copy(artworkUrl = "https://is1-ssl.mzstatic.com/image/thumb/Podcasts/v4/aa/bb/cc/600x600bb.jpg")
        val expected = BrinkWebShareLinks.Payload("https://example.com/feed.xml", "The Show", "",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts/v4/aa/bb/cc/600x600bb.jpg", "The Episode", "guid-1", "https://cdn.example.com/e1.mp3")
        // Made outside Brink (Python base64 + raw zlib), the way iOS and the share page encode v1 and v2 tokens.
        val v1 = "MR9odHRwczovL2V4YW1wbGUuY29tL2ZlZWQueG1sH1RoZSBTaG93Hx9-YTovdjQvYWEvYmIvY2MfVGhlIEVwaXNvZGUfZ3VpZC0xH2h0dHBzOi8vY2RuLmV4YW1wbGUuY29tL2UxLm1wMw"
        val v2 = "M5LPKCkpKLbS10-tSMwtyEnVS87P1U9LTU3Rq8jNkQ_JSFUIzsgvl5evS7TSLzPRT0zUT0rST04Gy7gWZBbnp6TKp5dmpugawk1KTsnTQzYt1VAvt8AYAA"
        assertEquals(expected, BrinkWebShareLinks.decode(v1))
        assertEquals(expected, BrinkWebShareLinks.decode(v2))
        val url = requireNotNull(BrinkWebShareLinks.episodeUrl(art, 754_000))
        val token = url.removePrefix("https://trybrink.app/p/").substringBefore('?')
        assertTrue(token.length < v1.length)
        assertEquals(expected, BrinkWebShareLinks.decode(token))
        assertEquals(BrinkShareLinks.Request("https://example.com/feed.xml", "guid-1", "https://cdn.example.com/e1.mp3", 754_000),
            BrinkShareLinks.parse(Uri.parse(url)))
        // Long GUIDs become iOS's 12-byte SHA-256 prefix; resolution matches either form.
        val long = "x".repeat(65)
        assertEquals(16, BrinkWebShareLinks.episodeId(long, "").length)
        assertEquals("https://cdn.example.com/e1.mp3", BrinkWebShareLinks.episodeId(" ", "https://cdn.example.com/e1.mp3"))
        assertNull(BrinkWebShareLinks.episodeUrl(episode.copy(feedUrl = "https://www.patreon.com/rss/show?auth=secret"), 0))
        assertNull(BrinkWebShareLinks.episodeUrl(episode.copy(showId = "local-files"), 0))
    }

    @Test fun inboundWebLinksCoverThePageButtonShortLinksAndShows() {
        fun parse(raw: String) = BrinkShareLinks.parse(Uri.parse(raw))
        val token = BrinkWebShareLinks.token(BrinkWebShareLinks.Payload("https://example.com/feed.xml", "The Show", episodeId = "guid-1"))
        assertEquals(30_000L, parse("brink://podcast?d=$token&time=30")?.startMs)
        assertEquals("guid-1", parse("https://www.trybrink.app/brink/p/$token")?.guid)
        assertEquals(BrinkShareLinks.Request("", "", "", 5_000, shortId = "AbCdEf1234"), parse("https://trybrink.app/p/s_AbCdEf1234?time=5"))
        val show = requireNotNull(parse("https://trybrink.app/p/" + BrinkWebShareLinks.token(BrinkWebShareLinks.Payload("https://example.com/feed.xml", "The Show"))))
        assertTrue(show.isShow)
        assertEquals(show, BrinkShareLinks.parse(BrinkShareLinks.uri(show)))
        val short = requireNotNull(parse("https://trybrink.app/p/s_AbCdEf1234?time=5"))
        assertEquals(short, BrinkShareLinks.parse(BrinkShareLinks.uri(short)))
        assertNull(parse("https://trybrink.app/p/s_short"))
        assertNull(parse("https://trybrink.app/p/$token?time=-1"))
        assertNull(parse("https://evil.example/p/$token"))
        assertNull(parse("https://trybrink.app/p/" + BrinkWebShareLinks.token(BrinkWebShareLinks.Payload("http://example.com/feed.xml"))))
        assertNull(parse("https://trybrink.app/p/!!"))
        assertEquals(BrinkWebShareLinks.Payload("https://example.com/feed.xml", artwork = "https://content.megaphone.fm/podcast/a.jpg"),
            BrinkWebShareLinks.decode(BrinkWebShareLinks.token(BrinkWebShareLinks.Payload("https://example.com/feed.xml", artwork = "https://content.megaphone.fm/podcast/a.jpg"))))
    }

    @Test fun bookmarkSharingIncludesItsSavedTimestampAndPassageButNeverItsPrivateNote() = kotlinx.coroutines.runBlocking {
        val bookmark = Bookmark(episode.id, 95_000, "Private personal note", "A memorable line")
        // Offline, shortening fails open to the long link.
        val text = requireNotNull(BrinkBookmarkSharing.text(RuntimeEnvironment.getApplication(), episode, bookmark))
        assertTrue(text.contains("From 1:35"))
        assertTrue(text.contains("A memorable line"))
        assertFalse(text.contains("Private personal note"))
        assertEquals(95_000L, BrinkShareLinks.parse(Uri.parse(text.lines().last()))?.startMs)
        assertNull(BrinkBookmarkSharing.text(RuntimeEnvironment.getApplication(), episode, bookmark.copy(episodeId = "other")))
        assertFalse(BrinkBookmarkSharing.canShare(null))
        assertFalse(BrinkBookmarkSharing.canShare(episode.copy(showId = "local-files")))
        assertFalse(BrinkBookmarkSharing.canShare(episode.copy(audio = "content://private/audio")))
        assertFalse(BrinkBookmarkSharing.canShare(episode.copy(feedUrl = "https://user:secret@example.com/feed")))
    }

    @Test fun linkTargetsSurviveSavedStateAndExternalParsing() {
        val context = RuntimeEnvironment.getApplication()
        val link = requireNotNull(BrinkShareLinks.link(episode, 60_000))
        val view = Intent(Intent.ACTION_VIEW, link)
        val request = requireNotNull(BrinkExternalLaunchIntents.parse(view))
        assertEquals(BrinkShortcutTarget.Link(requireNotNull(BrinkShareLinks.parse(link))), request.target)
        val bundle = Bundle(); BrinkLaunchRequestState.save(context, bundle, request)
        assertEquals(request, BrinkLaunchRequestState.restore(bundle))
        val bookmarks = BrinkShortcutRequest("t", BrinkShortcutTarget.Bookmarks)
        Bundle().also { BrinkLaunchRequestState.save(context, it, bookmarks); assertEquals(bookmarks, BrinkLaunchRequestState.restore(it)) }
    }

    @Test fun qrCodesDecodeBackToTheShareLink() {
        val text = requireNotNull(BrinkShareLinks.link(episode, 60_000)).toString()
        val bitmap = BrinkQrCodes.bitmap(text, 400)
        val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        val source = com.google.zxing.RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        val decoded = com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source)))
        assertEquals(text, decoded.text)
    }

    @Test fun clipRangesStayWithinBoundsAndFiveMinutes() {
        assertEquals(10_000L to 40_000L, BrinkClipPolicy.initial(10_000, 3_600_000))
        assertEquals(3_570_000L to 3_600_000L, BrinkClipPolicy.initial(3_600_000, 3_600_000))
        assertEquals(0L to 1_000L, BrinkClipPolicy.normalize(-5_000, 0, 60_000))
        assertEquals(1_000L to 301_000L, BrinkClipPolicy.normalize(1_000, 900_000, 3_600_000))
        assertEquals(59_000L to 60_000L, BrinkClipPolicy.normalize(70_000, 90_000, 60_000))
    }

    @Test fun searchHistoryKeepsTwentyDistinctTerms() {
        assertNull(BrinkSearchHistory.normalize(" a "))
        assertEquals("hard fork", BrinkSearchHistory.normalize("  hard   fork "))
        var history = emptyList<String>()
        (1..25).forEach { history = BrinkSearchHistory.add(history, "term $it") }
        assertEquals(BrinkSearchHistory.MAX, history.size)
        assertEquals("term 25", history.first())
        assertEquals(listOf("Term 24", "term 25"), BrinkSearchHistory.add(history, "Term 24").take(2))
    }

    @Test fun bookmarkExcerptsPersistAndValidate() {
        val context = RuntimeEnvironment.getApplication()
        val store = BrinkBookmarksStore(context)
        assertTrue(store.add(Bookmark("e1", 5_000, excerpt = "A line")))
        assertEquals("A line", store.snapshot().single().excerpt)
        store.edit(store.snapshot().single(), "note", "Edited line")
        assertEquals(Bookmark("e1", 5_000, "note", "Edited line"), store.snapshot().single().copy(createdAt = 0))
        val settings = BrinkLibrarySettings(bookmarkSortLibrary = BrinkBookmarkSort.Oldest, bookmarkSortEpisode = BrinkBookmarkSort.Newest)
        assertEquals(settings, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(settings)))
        val ep = JSONObject().put("id", "ep").put("showId", "show").put("title", "Episode").put("audio", "https://example.com/audio.mp3")
        val doc = JSONObject().put("format", "brink-android").put("version", 1)
            .put("catalog", JSONArray().put(JSONObject().put("id", "show").put("title", "Show").put("episodes", JSONArray().put(ep))))
            .put("liked", JSONArray()).put("followed", JSONArray()).put("queue", JSONArray()).put("playlists", JSONArray())
            .put("progress", JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0))
        fun validate(bookmark: JSONObject) = BrinkBackup.validateDocument(JSONObject(doc.toString()).put("bookmarks", JSONArray().put(bookmark)),
            File(System.getProperty("java.io.tmpdir"), "brink-backup-test-audio"))
        validate(JSONObject().put("episode", "ep").put("position", 1).put("note", "").put("excerpt", "quote"))
        assertTrue(runCatching { validate(JSONObject().put("episode", "ep").put("position", 1).put("excerpt", 5)) }.isFailure)
    }

    @Test fun bookmarkDeleteActionsParseStrictly() {
        val good = Intent("club.cred.brink.BOOKMARK_DELETE").putExtra("id", "e1").putExtra("position", 5_000L)
        assertEquals(Bookmark("e1", 5_000), BrinkBookmarkNotifications.parseDelete(good))
        assertNull(BrinkBookmarkNotifications.parseDelete(Intent("other").putExtra("id", "e1").putExtra("position", 5_000L)))
        assertNull(BrinkBookmarkNotifications.parseDelete(Intent("club.cred.brink.BOOKMARK_DELETE").putExtra("id", "e1")))
    }
}

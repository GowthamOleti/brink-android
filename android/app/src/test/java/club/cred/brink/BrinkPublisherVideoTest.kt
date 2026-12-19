package club.cred.brink

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.hls.HlsMediaSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkPublisherVideoTest {
    private val show = Show("show", "Publisher", "", "", "", 0, emptyList(), "https://example.org/feed")
    private val original = "https://example.org/audio.mp3"
    private val video = "https://stream.example.org/playlist?token=a%2Fb"
    private fun rss(body: String = "", enclosure: String = """<enclosure url="$original" type="audio/mpeg"/>""") = """
        <rss xmlns:p="${BrinkPublisherVideo.NAMESPACE}" xmlns:other="https://example.org/other"><channel>
            <title>Publisher</title><item><title>Episode</title>$enclosure$body</item>
        </channel></rss>
    """.trimIndent()

    @Test fun publisherNamespaceSelectsFirstUsableHlsSourceWithoutChangingEpisodeIdentity() {
        val baseline = BrinkFeedParser.parse(rss(), show).episodes.single()
        val episode = BrinkFeedParser.parse(rss("""
            <other:alternateEnclosure type="application/x-mpegURL"><p:source uri="https://example.org/not-publisher"/></other:alternateEnclosure>
            <p:alternateEnclosure type="application/x-mpegURL">
                <p:source uri="https://example.org/not-hls" contentType="application/x-bittorrent"/>
                <p:source uri="https://user@example.org/credentials"/>
                <p:wrapper><p:source uri="https://example.org/nested"/></p:wrapper>
                <other:source uri="https://example.org/not-publisher"/>
                <p:source uri="$video" contentType="application/vnd.apple.mpegurl; charset=utf-8"/>
                <p:source uri="https://example.org/second.m3u8"/>
            </p:alternateEnclosure>
        """), show).episodes.single()
        assertEquals(baseline.id, episode.id)
        assertEquals(original, episode.audio)
        assertEquals(video, episode.publisherHlsUrl)
        assertTrue(BrinkMediaTypePolicy.isVideo(episode))
        val row = BrinkCatalogCodec.episode(episode)
        assertEquals(video, BrinkCatalogCodec.episode(row).publisherHlsUrl)
        assertEquals(video, BrinkCatalogCodec.episode(BrinkCatalogCodec.preview(row), detailsLoaded = false).publisherHlsUrl)
        assertNull(BrinkCatalogCodec.episode(row.apply { remove("publisherHlsUrl") }).publisherHlsUrl)
    }

    @Test fun sourceMimeCanDeclareHlsIndependentlyOfTheContainer() {
        val episode = BrinkFeedParser.parse(rss("""
            <p:alternateEnclosure type="video/mp4">
                <p:source uri="$video" contentType="audio/x-mpegurl"/>
            </p:alternateEnclosure>
        """), show).episodes.single()
        assertEquals(video, episode.publisherHlsUrl)
    }

    @Test fun declaredAlternateUsesHlsFactoryAndKeepsNativeAudioRouteAvailable() {
        val app = RuntimeEnvironment.getApplication()
        val episode = BrinkFeedParser.parse(rss("""
            <p:alternateEnclosure type="application/x-mpegURL"><p:source uri="$video"/></p:alternateEnclosure>
        """), show).episodes.single()
        val online = episodeMediaItem(app, episode)
        assertEquals(episode.id, online.mediaId)
        assertEquals(video, online.localConfiguration?.uri.toString())
        assertEquals(MimeTypes.APPLICATION_M3U8, online.localConfiguration?.mimeType)
        assertNull(online.localConfiguration?.customCacheKey)
        assertTrue(online.mediaMetadata.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) == true)
        val factory = BrinkMediaSourceResolver.factory(app, lazy { error("Download ownership must not be read to create a media source") })
        assertTrue(factory.createMediaSource(online) is HlsMediaSource)
        for (audio in listOf(episodeMediaItem(app, episode, "content://downloads/local"),
            episodeMediaItem(app, episode, preferPublisherVideo = false))) {
            assertEquals(episode.id, audio.mediaId)
            assertEquals(original, audio.localConfiguration?.uri.toString())
            assertEquals(episode.id, audio.localConfiguration?.customCacheKey)
            assertFalse(audio.mediaMetadata.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) == true)
        }
        assertTrue(BrinkPublisherVideo.canDownload(episode))
        assertTrue(BrinkPublisherVideo.canFallBack(episode, video))
        assertFalse(BrinkPublisherVideo.canFallBack(episode, original))
        val imported = episode.copy(audio = "file:///data/local.audio")
        assertEquals(imported.audio, episodeMediaItem(app, imported).localConfiguration?.uri.toString())
    }

    @Test fun primaryHlsHasNoProgressiveOfflineRoute() {
        val app = RuntimeEnvironment.getApplication()
        for (enclosure in listOf(
            """<enclosure url="$video" type="application/vnd.apple.mpegurl"/>""",
            """<enclosure url="https://stream.example.org/playlist.M3U8?token=a"/>""",
        )) {
            val direct = BrinkFeedParser.parse(rss(enclosure = enclosure), show).episodes.single()
            val item = episodeMediaItem(app, direct, "content://downloads/old-manifest", preferPublisherVideo = false)
            assertEquals(direct.audio, item.localConfiguration?.uri.toString())
            assertEquals(MimeTypes.APPLICATION_M3U8, item.localConfiguration?.mimeType)
            assertNull(item.localConfiguration?.customCacheKey)
            assertFalse(item.mediaMetadata.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) == true)
            assertTrue(BrinkMediaTypePolicy.isVideo(direct))
            assertFalse(BrinkPublisherVideo.canDownload(direct))
            assertFalse(BrinkPublisherVideo.canFallBack(direct, direct.audio))
            val actions = listOf(BrinkNewEpisodeAction.Play, BrinkNewEpisodeAction.Download)
            assertEquals(listOf(BrinkNewEpisodeAction.Play), BrinkEpisodeNotificationActions.available(actions, direct))
            assertEquals(actions, BrinkEpisodeNotificationActions.available(actions, direct.copy(audio = original, mimeType = "audio/mpeg")))
        }
    }

    @Test fun audioOnlySwitchSurvivesAnAlternateFailingBeforeItReportsTracks() {
        val episode = BrinkFeedParser.parse(rss("""
            <p:alternateEnclosure type="application/x-mpegURL"><p:source uri="$video"/></p:alternateEnclosure>
        """), show).episodes.single()
        assertTrue(BrinkPublisherVideo.canSwitchAudioOnly(episode, Tracks.EMPTY, playingAlternate = true, audioOnly = false))
        assertTrue(BrinkPublisherVideo.canSwitchAudioOnly(episode, Tracks.EMPTY, playingAlternate = false, audioOnly = true))
        assertFalse(BrinkPublisherVideo.canSwitchAudioOnly(episode, Tracks.EMPTY, playingAlternate = false, audioOnly = false))
        assertFalse(BrinkPublisherVideo.canSwitchAudioOnly(episode.copy(publisherHlsUrl = null), Tracks.EMPTY,
            playingAlternate = false, audioOnly = true))
    }

    @Test fun audioOnlySwitchRequiresBothSupportedTracksEvenWhenVideoIsUnselected() {
        fun group(id: String, mime: String, selected: Boolean, support: Int = C.FORMAT_HANDLED) = Tracks.Group(
            TrackGroup(id, Format.Builder().setSampleMimeType(mime).build()),
            false, intArrayOf(support), booleanArrayOf(selected),
        )
        val audio = group("audio", MimeTypes.AUDIO_AAC, true)
        val video = group("video", MimeTypes.VIDEO_H264, true)
        val disabledVideo = group("video", MimeTypes.VIDEO_H264, false)
        assertTrue(BrinkPublisherVideo.supportsAudioOnlySwitch(Tracks(listOf(audio, video))))
        assertTrue(BrinkPublisherVideo.supportsAudioOnlySwitch(Tracks(listOf(audio, disabledVideo))))
        assertFalse(BrinkPublisherVideo.supportsAudioOnlySwitch(Tracks(listOf(audio))))
        assertFalse(BrinkPublisherVideo.supportsAudioOnlySwitch(Tracks(listOf(video))))
        assertFalse(BrinkPublisherVideo.supportsAudioOnlySwitch(Tracks(listOf(
            audio, group("video", MimeTypes.VIDEO_H264, false, C.FORMAT_UNSUPPORTED_SUBTYPE),
        ))))
    }

    @Test fun selectedVideoTrackCanAttachTheSurfaceBeforeAnyFrameRenders() {
        fun tracks(format: Format, selected: Boolean = true) = Tracks(listOf(
            Tracks.Group(TrackGroup("video", format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected))
        ))
        val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264)
        val video = tracks(format.setWidth(1920).setHeight(1080).setRotationDegrees(90).build())
        assertEquals(VideoSize(1080, 1920), BrinkPublisherVideo.surfaceSize(video, VideoSize.UNKNOWN))
        assertEquals(VideoSize(720, 1280), BrinkPublisherVideo.surfaceSize(video, VideoSize(720, 1280)))
        val unknownSize = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        assertEquals(VideoSize(16, 9), BrinkPublisherVideo.surfaceSize(tracks(unknownSize), VideoSize.UNKNOWN))
        assertEquals(VideoSize.UNKNOWN, BrinkPublisherVideo.surfaceSize(tracks(unknownSize, selected = false), VideoSize(720, 1280)))
    }
}

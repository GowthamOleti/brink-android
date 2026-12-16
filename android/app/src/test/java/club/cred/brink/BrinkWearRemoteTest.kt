package club.cred.brink

import club.cred.brink.wear.protocol.BrinkRemoteCommand
import club.cred.brink.wear.protocol.BrinkRemotePhase
import club.cred.brink.wear.protocol.BrinkWearCodec
import club.cred.brink.wear.protocol.BrinkWearProtocol
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkWearRemoteTest {
    private fun episode(id: String, audio: String = "https://cdn.example.com/$id.mp3", seconds: Long = 600) =
        Episode(id, "show", "Title $id", "Show", "", audio, seconds, "", 0)

    private val widget = BrinkWidgetState("now", "Live title", "Live show", positionMs = 5_000, durationMs = 600_000,
        phase = BrinkWidgetPhase.Playing)

    @Test fun mapsLiveStateWithBoundedUpNext() {
        val queued = (1..14).map { episode("q$it") } + episode("now")
        val state = BrinkWearRemoteMapping.state(widget, 1.25f, episode("now"), queued, pendingTotal = 37)
        assertEquals(BrinkRemotePhase.Playing, state.phase)
        assertEquals("Live title", state.current!!.title)
        assertEquals("https://cdn.example.com/now.mp3", state.current!!.audioUrl)
        assertEquals(BrinkWearProtocol.MAX_UP_NEXT, state.upNext.size)
        assertTrue(state.upNext.none { it.id == "now" })
        assertEquals(37, state.upNextTotal)
        assertEquals(600_000L, state.upNext.first().durationMs)
        assertEquals(state, BrinkWearCodec.decodeState(BrinkWearCodec.encodeState(state)))
    }

    @Test fun localAndPlainHttpAudioIsNeverOfferedToTheWatch() {
        val state = BrinkWearRemoteMapping.state(widget, 1f, episode("now", "content://club.cred.brink/local"),
            listOf(episode("a", "http://insecure.example.com/a.mp3"), episode("b", "file:///sdcard/b.mp3")), 2)
        assertEquals("", state.current!!.audioUrl)
        assertTrue(state.upNext.none { it.downloadable })
    }
    @Test fun publisherPlaylistsStayPlayableOnPhoneButCannotBeSavedOnWatch() {
        val hls = episode("now", "https://cdn.example.com/show.m3u8?token=1")
        val hlsByType = episode("typed", "https://cdn.example.com/manifest").copy(mimeType = "application/vnd.apple.mpegurl")
        val progressive = episode("mp3").copy(publisherHlsUrl = "https://cdn.example.com/video.m3u8")
        val state = BrinkWearRemoteMapping.state(widget, 1f, hls, listOf(hlsByType, progressive), 2)
        assertEquals("now", state.current!!.id)
        assertEquals("", state.current!!.audioUrl)
        assertEquals(listOf(false, true), state.upNext.map { it.downloadable })
    }
    @Test fun longCanonicalIdsCannotTurnIntoDownloadableOrPlayablePrefixCollisions() {
        val long = "e".repeat(BrinkWearProtocol.MAX_ID + 1)
        val state = BrinkWearRemoteMapping.state(widget.copy(episodeId = long), 1f, episode(long), listOf(episode(long + "q")), 1)
        assertTrue(state.upNext.isEmpty())
        assertEquals("", state.current!!.audioUrl)
    }

    @Test fun missingPreviewFallsBackToLiveMetadataAndBadSpeedIsClamped() {
        val state = BrinkWearRemoteMapping.state(widget, Float.NaN, null, emptyList(), -4)
        assertEquals("now", state.current!!.id)
        assertEquals("Live show", state.current!!.showTitle)
        assertEquals(1f, state.speed)
        assertEquals(0, state.upNextTotal)
        assertEquals(5f, BrinkWearRemoteMapping.state(widget, 40f, null, emptyList(), 0).speed)
    }

    @Test fun emptyAndRestoringNeverCarryAnEpisode() {
        val detached = BrinkWearRemoteMapping.state(BrinkWidgetState(), 1f, null, listOf(episode("x")), 12)
        assertEquals(BrinkRemotePhase.Empty, detached.phase)
        assertNull(detached.current)
        assertEquals(listOf("x"), detached.upNext.map { it.id })
        assertEquals(12, detached.upNextTotal)
        val restoring = BrinkWearRemoteMapping.state(widget.copy(phase = BrinkWidgetPhase.Restoring), 1f, episode("now"), emptyList(), 0)
        assertEquals(BrinkRemotePhase.Restoring, restoring.phase)
        assertNull(restoring.current)
    }

    @Test fun explicitPlayPauseOnlyTogglesWhenItChangesThePhone() {
        assertEquals(BrinkWidgetAction.PlayPause, BrinkWearRemoteMapping.widgetAction(BrinkRemoteCommand.Play, BrinkRemotePhase.Paused))
        assertEquals(BrinkWidgetAction.PlayPause, BrinkWearRemoteMapping.widgetAction(BrinkRemoteCommand.Play, BrinkRemotePhase.Error))
        assertNull(BrinkWearRemoteMapping.widgetAction(BrinkRemoteCommand.Play, BrinkRemotePhase.Playing))
        assertNull(BrinkWearRemoteMapping.widgetAction(BrinkRemoteCommand.Play, BrinkRemotePhase.Buffering))
        assertEquals(BrinkWidgetAction.PlayPause, BrinkWearRemoteMapping.widgetAction(BrinkRemoteCommand.Pause, BrinkRemotePhase.Buffering))
        assertNull(BrinkWearRemoteMapping.widgetAction(BrinkRemoteCommand.Pause, BrinkRemotePhase.Paused))
        assertEquals(BrinkWidgetAction.Back, BrinkWearRemoteMapping.widgetAction(BrinkRemoteCommand.SkipBack, BrinkRemotePhase.Paused))
        assertEquals(BrinkWidgetAction.Forward, BrinkWearRemoteMapping.widgetAction(BrinkRemoteCommand.SkipForward, BrinkRemotePhase.Playing))
        BrinkRemoteCommand.entries.forEach {
            assertNull(BrinkWearRemoteMapping.widgetAction(it, BrinkRemotePhase.Empty))
            assertNull(BrinkWearRemoteMapping.widgetAction(it, BrinkRemotePhase.Restoring))
        }
    }

    @Test fun pendingIdsComeFromTheSavedSnapshotAndToleratesCorruption() {
        val saved = PlaybackSnapshot("now", listOf("a", "b"), 10).json().toString()
        assertEquals(listOf("a", "b"), BrinkWearRemoteMapping.pendingIds(saved, "now"))
        assertEquals(emptyList<String>(), BrinkWearRemoteMapping.pendingIds("{not json", "now"))
        assertEquals(emptyList<String>(), BrinkWearRemoteMapping.pendingIds(null, null))
    }

    @Test fun manifestRegistersSeparateVersionedMessageAndRequestPaths() {
        val manifest = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .flatMap { root -> sequenceOf(File(root, "src/main/AndroidManifest.xml"), File(root, "app/src/main/AndroidManifest.xml")) }
            .first { it.isFile }
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(manifest)
        val ns = "http://schemas.android.com/apk/res/android"
        val services = document.getElementsByTagName("service")
        val service = (0 until services.length).map { services.item(it) as org.w3c.dom.Element }
            .single { it.getAttributeNS(ns, "name") == ".BrinkWearRemoteService" }
        val filters = service.getElementsByTagName("intent-filter")
        assertEquals(2, filters.length)
        val routes = (0 until filters.length).associate { index ->
            val filter = filters.item(index) as org.w3c.dom.Element
            assertEquals(1, filter.getElementsByTagName("action").length)
            assertEquals(1, filter.getElementsByTagName("data").length)
            val action = filter.getElementsByTagName("action").item(0) as org.w3c.dom.Element
            val data = filter.getElementsByTagName("data").item(0) as org.w3c.dom.Element
            assertEquals("wear", data.getAttributeNS(ns, "scheme"))
            assertEquals("*", data.getAttributeNS(ns, "host"))
            action.getAttributeNS(ns, "name") to data.getAttributeNS(ns, "pathPrefix")
        }
        assertEquals(mapOf("com.google.android.gms.wearable.MESSAGE_RECEIVED" to "/brink/wear/v1/",
            "com.google.android.gms.wearable.REQUEST_RECEIVED" to "/brink/wear/v2/"), routes)
        assertTrue(BrinkWearProtocol.STATE_REQUEST_PATH.startsWith("/brink/wear/v1/") && BrinkWearProtocol.COMMAND_PATH.startsWith("/brink/wear/v1/"))
    }
}

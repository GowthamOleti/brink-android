package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class BrinkDownloadRedirectsTest {
    @Test fun resolvesPublisherChainsLongerThanDownloadManagerAllows() {
        val first = "https://publisher.example/episode.mp3"
        val requests = mutableListOf<URI>()
        val result = BrinkDownloadRedirects.follow(first) { uri ->
            requests += uri
            if (requests.size <= 7) BrinkDownloadRedirects.Response(302, "/hop-${requests.size}")
            else BrinkDownloadRedirects.Response(200, contentType = "audio/mpeg")
        }
        assertEquals(8, requests.size)
        assertEquals(URI("https://publisher.example/hop-7"), result)
    }

    @Test fun automaticDownloadSizeComesFromTheEndOfALongTrackingChain() {
        // The Daily: Podtrac → pdst.fm → vpixl → pscrb.fm → prefix-v4.pscrb.fm → swap.fm → Simplecast → file.
        val first = "https://dts.podtrac.com/redirect.mp3/pdst.fm/e/episode.mp3"
        var hops = 0
        val size = BrinkDownloadRedirects.contentLength(first) { uri ->
            hops++
            if (hops <= 7) BrinkDownloadRedirects.Response(302, "https://hop$hops.example${uri.path}") to 0L
            else BrinkDownloadRedirects.Response(200, contentType = "audio/mpeg") to 48_723_191L
        }
        assertEquals(8, hops)
        assertEquals(48_723_191L, size)
    }

    @Test fun automaticDownloadSizeIsUnknownWhenTheChainIsRefused() {
        val first = "https://publisher.example/episode.mp3"
        assertEquals(-1L, BrinkDownloadRedirects.contentLength(first) { BrinkDownloadRedirects.Response(302, first) to 0L })
        assertEquals(-1L, BrinkDownloadRedirects.contentLength(first) {
            BrinkDownloadRedirects.Response(302, "http://publisher.example/audio") to 0L
        })
        assertEquals(-1L, BrinkDownloadRedirects.contentLength(first) {
            BrinkDownloadRedirects.Response(404, contentType = "audio/mpeg") to 335L
        })
        assertEquals(-1L, BrinkDownloadRedirects.contentLength(first) {
            BrinkDownloadRedirects.Response(200, contentType = "text/html") to 5_000L
        })
        // A server that sends no Content-Length stays unknown, so the 1–150 MB check still refuses it.
        assertEquals(-1L, BrinkDownloadRedirects.contentLength(first) {
            BrinkDownloadRedirects.Response(200, contentType = "audio/mpeg") to -1L
        })
        assertEquals(-1L, BrinkDownloadRedirects.contentLength("http://publisher.example/episode.mp3") {
            BrinkDownloadRedirects.Response(200, contentType = "audio/mpeg") to 1_000L
        })
    }

    @Test fun rejectsLoopsInsecureLocationsAndErrorPages() {
        val first = "https://publisher.example/episode.mp3"
        var requests = 0
        assertNull(BrinkDownloadRedirects.follow(first) {
            requests++
            BrinkDownloadRedirects.Response(302, first)
        })
        assertEquals(1, requests)
        assertNull(BrinkDownloadRedirects.follow(first) { BrinkDownloadRedirects.Response(308, "http://publisher.example/audio") })
        assertNull(BrinkDownloadRedirects.follow(first) { BrinkDownloadRedirects.Response(200, contentType = "Text/Html; charset=utf-8") })
        assertEquals(URI(first), BrinkDownloadRedirects.follow(first) {
            BrinkDownloadRedirects.Response(200, contentType = "application/octet-stream")
        })
    }
}

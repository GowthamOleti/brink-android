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

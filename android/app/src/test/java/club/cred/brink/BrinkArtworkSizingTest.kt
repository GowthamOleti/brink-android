package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkArtworkSizingTest {
    @Test fun requestsSnapToTheSmallestCoveringBucket() {
        assertEquals(256, BrinkArtworkSizing.bucket(1))
        assertEquals(256, BrinkArtworkSizing.bucket(147))
        assertEquals(256, BrinkArtworkSizing.bucket(281))
        assertEquals(512, BrinkArtworkSizing.bucket(282))
        assertEquals(1024, BrinkArtworkSizing.bucket(945))
        // Full-width covers on 1080 px phones share the 1024 copy.
        assertEquals(1024, BrinkArtworkSizing.bucket(1080))
        assertEquals(2048, BrinkArtworkSizing.bucket(1440))
        assertEquals(2048, BrinkArtworkSizing.bucket(2252))
        assertNull(BrinkArtworkSizing.bucket(2253))
        assertNull(BrinkArtworkSizing.bucket(0))
    }

    @Test fun cacheReadersTryLargerBucketsBeforeSmallerOnes() {
        assertEquals(listOf(512, 1024, 2048), BrinkArtworkSizing.lookupOrder(512, anySize = false))
        assertEquals(listOf(512, 1024, 2048, 256), BrinkArtworkSizing.lookupOrder(512, anySize = true))
        assertEquals("brink-artwork/v1/256/https://a.test/x.jpg", BrinkArtworkSizing.cacheKey("https://a.test/x.jpg", 256))
    }

    @Test fun omnyUsesItsNamedSizes() {
        val large = "https://www.omnycontent.com/d/clips/a/b/c/image.jpg?t=1643081384&size=Large"
        assertEquals(large.replace("size=Large", "size=Small"), BrinkArtworkSizing.sizedUrl(large, 256))
        assertEquals(large.replace("size=Large", "size=Medium"), BrinkArtworkSizing.sizedUrl(large, 512))
        assertEquals(large, BrinkArtworkSizing.sizedUrl(large, 1024))
        val small = large.replace("size=Large", "size=Small")
        assertEquals(small, BrinkArtworkSizing.sizedUrl(small, 512))
    }

    @Test fun nprAndBrightspotTakeAPixelWidth() {
        val npr = "https://media.npr.org/assets/img/2024/09/26/ep_sq-97.jpg?s=3000&c=66&f=jpg"
        assertEquals("https://media.npr.org/assets/img/2024/09/26/ep_sq-97.jpg?s=256&c=66&f=jpg", BrinkArtworkSizing.sizedUrl(npr, 256))
        val bright = "https://npr.brightspotcdn.com/dims3/default/strip/false/crop/3001x3001+0+0/resize/3000/quality/66/format/jpg/?url=http%3A%2F%2Fnpr-brightspot.s3.amazonaws.com%2Ff7%2Fa.jpg"
        assertEquals(bright.replace("/resize/3000/", "/resize/512/"), BrinkArtworkSizing.sizedUrl(bright, 512))
        val alreadySmall = npr.replace("s=3000", "s=200")
        assertEquals(alreadySmall, BrinkArtworkSizing.sizedUrl(alreadySmall, 256))
    }

    @Test fun simplecastAndBbcOnlyUseSizesTheyServe() {
        val simplecast = "https://image.simplecastcdn.com/images/22508f6d-d843/b1a11c7e-281f/3000x3000/tile.jpg?aid=rss_feed"
        assertEquals(simplecast.replace("3000x3000", "300x300"), BrinkArtworkSizing.sizedUrl(simplecast, 256))
        assertEquals(simplecast.replace("3000x3000", "640x640"), BrinkArtworkSizing.sizedUrl(simplecast, 512))
        assertEquals(simplecast.replace("3000x3000", "1400x1400"), BrinkArtworkSizing.sizedUrl(simplecast, 1024))
        assertEquals(simplecast, BrinkArtworkSizing.sizedUrl(simplecast, 2048))
        val bbc = "http://ichef.bbci.co.uk/images/ic/3000x3000/p0pk9z8h.jpg"
        assertEquals("http://ichef.bbci.co.uk/images/ic/256x256/p0pk9z8h.jpg", BrinkArtworkSizing.sizedUrl(bbc, 256))
        assertEquals(bbc, BrinkArtworkSizing.sizedUrl(bbc, 2048))
        val wide = "http://ichef.bbci.co.uk/images/ic/1200x675/p0pk9z8h.jpg"
        assertEquals(wide, BrinkArtworkSizing.sizedUrl(wide, 256))
    }

    @Test fun appleArtworkKeepsItsSuffixAndExtension() {
        val apple = "https://is1-ssl.mzstatic.com/image/thumb/Podcasts211/v4/27/a0/mza_1.jpg/600x600bb.jpg"
        assertEquals(apple.replace("600x600bb.jpg", "256x256bb.jpg"), BrinkArtworkSizing.sizedUrl(apple, 256))
        val suffixed = apple.replace("600x600bb.jpg", "1400x1400bb-60.png")
        assertEquals(apple.replace("600x600bb.jpg", "512x512bb-60.png"), BrinkArtworkSizing.sizedUrl(suffixed, 512))
        assertEquals(apple, BrinkArtworkSizing.sizedUrl(apple, 1024))
    }

    @Test fun otherHostsAndMalformedUrlsAreLeftAlone() {
        for (url in listOf(
            // Spotify's Megaphone CDN ignores these parameters, so rewriting them only splits the cache.
            "https://megaphone-images.spotifycdn.com/podcasts/a/image/b.jpg?ixlib=rails-4.3.1&max-w=3000&max-h=3000&fit=crop&auto=format,compress",
            "https://f.prxu.org/3492/images/a/RGOS_EPISODE_TILE_3000X3000.png",
            "https://image.simplecastcdn.com.evil.test/images/a/b/3000x3000/tile.jpg",
            "https://notmedia.npr.org.test/a.jpg?s=3000",
            "content://club.cred.brink/art/3000x3000/a.jpg",
            "https://media.npr.org/a b.jpg?s=3000",
            "",
        )) assertEquals(url, BrinkArtworkSizing.sizedUrl(url, 256))
    }
}

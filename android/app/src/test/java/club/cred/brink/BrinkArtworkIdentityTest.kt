package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkArtworkIdentityTest {
    private val show = Show("s", "Show", "", "", "", 1, emptyList(), artworkUrl = "https://art.test/a/600x600bb.jpg")
    private val episode = Episode("e", "s", "Episode", "Show", "", "", 60, "", 1)
    @Test fun sharedCoverAndSizeVariantsDoNotDuplicateTheHeaderImage() {
        assertTrue(BrinkArtworkIdentity.same(episode, show))
        assertTrue(BrinkArtworkIdentity.same(episode.copy(artworkUrl = "https://art.test/a/300x300bb.jpg"), show))
    }
    @Test fun distinctEpisodeArtworkKeepsItsShowIdentityVisible() {
        assertFalse(BrinkArtworkIdentity.same(episode.copy(artworkUrl = "https://art.test/episode.jpg"), show))
    }
}

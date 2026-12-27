package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkSimpleModeHeaderTest {

    private fun ep(
        id: String,
        showId: String = "s1",
        showTitle: String = "Show $showId",
        artworkUrl: String = "https://cdn.example.com/$id.jpg",
    ) = Episode(
        id = id,
        showId = showId,
        title = "Episode $id",
        showTitle = showTitle,
        description = "",
        audio = "https://cdn.example.com/$id.mp3",
        durationSeconds = 900L,
        date = "2026-12-26",
        artwork = 0,
        artworkUrl = artworkUrl,
    )

    @Test
    fun firstNameFiltersBlankEmailsAndGuest() {
        assertEquals("Gowtham", BrinkSimpleModeHeaderPolicy.firstName("  Gowtham Oleti  "))
        assertEquals("Alex", BrinkSimpleModeHeaderPolicy.firstName("Alex"))
        assertNull(BrinkSimpleModeHeaderPolicy.firstName(""))
        assertNull(BrinkSimpleModeHeaderPolicy.firstName("   "))
        assertNull(BrinkSimpleModeHeaderPolicy.firstName(null))
        assertNull(BrinkSimpleModeHeaderPolicy.firstName("user@example.com"))
        assertNull(BrinkSimpleModeHeaderPolicy.firstName("Guest"))
        assertNull(BrinkSimpleModeHeaderPolicy.firstName("guest user"))
    }

    @Test
    fun greetingResMatchesTimeOfDayBuckets() {
        assertEquals(R.string.brink_simple_mode_greeting_morning, BrinkSimpleModeHeaderPolicy.greetingRes(0))
        assertEquals(R.string.brink_simple_mode_greeting_morning, BrinkSimpleModeHeaderPolicy.greetingRes(11))
        assertEquals(R.string.brink_simple_mode_greeting_afternoon, BrinkSimpleModeHeaderPolicy.greetingRes(12))
        assertEquals(R.string.brink_simple_mode_greeting_afternoon, BrinkSimpleModeHeaderPolicy.greetingRes(16))
        assertEquals(R.string.brink_simple_mode_greeting_evening, BrinkSimpleModeHeaderPolicy.greetingRes(17))
        assertEquals(R.string.brink_simple_mode_greeting_evening, BrinkSimpleModeHeaderPolicy.greetingRes(23))
    }

    @Test
    fun computeExcludesStartedAndCurrentAndCapsCoversAtThree() {
        val episodes = listOf(
            ep("cur", showId = "s0"),
            ep("wip", showId = "s1"),
            ep("e1", showId = "s1"),
            ep("e2", showId = "s2"),
            ep("e3", showId = "s3"),
            ep("e4", showId = "s4"),
            ep("e5", showId = "s1"),
        )
        val summary = BrinkSimpleModeHeaderPolicy.compute(
            windowEpisodes = episodes,
            days = 7,
            inProgressIds = setOf("wip"),
            currentId = "cur",
            showArtworkById = mapOf(
                "s1" to "https://cdn.example.com/s1.jpg",
                "s2" to "https://cdn.example.com/s2.jpg",
                "s3" to "https://cdn.example.com/s3.jpg",
                "s4" to "https://cdn.example.com/s4.jpg",
            ),
        )!!
        assertEquals(5, summary.episodes)
        assertEquals(4, summary.shows)
        assertEquals(7, summary.days)
        assertEquals(3, summary.episodeCovers.size)
        assertEquals(3, summary.showCovers.size)
    }

    @Test
    fun computeReturnsNullWhenEmptyOrOnlyStartedAndHidesUnknownShowCount() {
        assertNull(BrinkSimpleModeHeaderPolicy.compute(emptyList(), 14, emptySet(), null, emptyMap()))
        assertNull(
            BrinkSimpleModeHeaderPolicy.compute(
                listOf(ep("cur"), ep("wip")),
                days = 14,
                inProgressIds = setOf("wip"),
                currentId = "cur",
                showArtworkById = emptyMap(),
            ),
        )

        val unknownShowSummary = BrinkSimpleModeHeaderPolicy.compute(
            listOf(ep("e1", showId = "", showTitle = "")),
            days = 3,
            inProgressIds = emptySet(),
            currentId = null,
            showArtworkById = emptyMap(),
        )!!
        assertEquals(1, unknownShowSummary.episodes)
        assertNull(unknownShowSummary.shows)
    }
}

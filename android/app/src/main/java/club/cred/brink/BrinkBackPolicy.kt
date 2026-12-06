package club.cred.brink

/**
 * The episode page a show page was opened from. Back from that show reopens the episode over [underShowId], the show
 * page that was open beneath the episode (null when it sat over a tab or collection).
 */
internal data class BrinkEpisodeReturn(val episodeId: String, val showId: String, val underShowId: String? = null)

/**
 * The first decision of Back in [BrinkApp], made before it pops the page stack (backup, settings, profile, show,
 * collection, then the tab). The episode page is its own window above that stack, so the app records where it came
 * from instead of keeping it open under the show.
 */
internal object BrinkBackPolicy {
    sealed interface Step {
        /** An episode tapped in Search (or a link) is still loading: Back drops it and stays on this page. */
        data object CancelEpisodeOpen : Step
        /** The open show was reached from an episode page: Back closes the show and reopens that episode. */
        data class ReturnToEpisode(val episodeId: String, val underShowId: String?) : Step
        /** Anything else: the usual page stack. */
        data object PopPage : Step
    }

    /**
     * [pageAboveShow] is true while backup, settings or profile is drawn over the open show; Back closes that page
     * first. [episodeReturn] only applies while the show it led to is still the one open.
     */
    fun step(openingEpisode: Boolean, pageAboveShow: Boolean, showId: String?, episodeReturn: BrinkEpisodeReturn?): Step = when {
        openingEpisode -> Step.CancelEpisodeOpen
        !pageAboveShow && showId != null && episodeReturn?.showId == showId -> Step.ReturnToEpisode(episodeReturn.episodeId, episodeReturn.underShowId)
        else -> Step.PopPage
    }

    /**
     * What to record when the episode page [episodeId] opens a show: [before] was the open show under the episode and
     * [after] the one open now. Going to the show already under the episode just uncovers it, so nothing is recorded.
     */
    fun opened(episodeId: String, before: String?, after: String?): BrinkEpisodeReturn? =
        if (after == null || after == before) null else BrinkEpisodeReturn(episodeId, after, before)

    /** The recorded return survives only while its show stays open; any other navigation drops it. */
    fun keep(episodeReturn: BrinkEpisodeReturn?, showId: String?): BrinkEpisodeReturn? =
        episodeReturn?.takeIf { it.showId == showId }
}

package club.cred.brink

import coil3.request.Options

/**
 * Android blocks cleartext, so an `http://` cover never loads and the show sits on the placeholder with
 * "Retry artwork". Feeds that still list http artwork (Cortex, Hardcore History) serve the same image over
 * https, as the audio and feed links already assume. Upgrading cannot lose a cover: http could not load.
 */
internal object BrinkArtworkLinks {
    /** Prefix check only: this runs for every saved row decoded. Unchanged input is returned as is. */
    fun secure(raw: String): String =
        if (raw.regionMatches(0, "http://", 0, 7, ignoreCase = true)) "https://" + raw.substring(7) else raw

    /** Every cover Coil loads, including links saved by builds that kept http and rows not yet rewritten. */
    object Mapper : coil3.map.Mapper<String, String> {
        override fun map(data: String, options: Options): String = secure(data)
    }
}

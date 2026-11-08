package club.cred.brink

/** Persisted resource integers are not proof of artwork ownership, and can change between builds. */
internal object BrinkArtworkFallback {
    fun forShow(showId: String): Int = when (showId) {
        "vergecast" -> R.drawable.vergecast
        "masters" -> R.drawable.masters
        "dailybreak" -> R.drawable.dailybreak
        else -> R.drawable.brink_podcast_placeholder
    }
}

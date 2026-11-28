package club.cred.brink

import android.app.HandoffActivityData
import android.content.ComponentName
import android.content.Intent
import android.os.PersistableBundle
import androidx.annotation.RequiresApi
import java.util.UUID

/** Handoff carries a local catalog key and a position. The receiving user still chooses to play. */
internal object BrinkEpisodeHandoff {
    private const val EPISODE = "brink.handoff.episode"
    private const val POSITION = "brink.handoff.position"
    private const val MAX_POSITION_MS = 360_000_000L

    fun eligible(state: BrinkState): Boolean = state.loaded && state.connected && !state.restoring && !state.loadFailed &&
        state.current?.let { it.showId != "local-files" && BrinkEpisodeLaunchIntents.validId(it.id) } == true

    fun validPosition(position: Long) = position in 0..MAX_POSITION_MS

    @RequiresApi(37)
    fun data(component: ComponentName, episodeId: String, position: Long): HandoffActivityData =
        HandoffActivityData.Builder(component).setExtras(PersistableBundle().apply {
            putString(EPISODE, episodeId)
            putLong(POSITION, position.coerceIn(0, MAX_POSITION_MS))
        }).build()

    fun parse(intent: Intent): BrinkShortcutRequest? = runCatching {
        if (intent.data != null || intent.clipData != null || intent.selector != null) return null
        val extras = intent.extras ?: return null
        @Suppress("DEPRECATION")
        val episode = (extras.get(EPISODE) as? String)?.takeIf(BrinkEpisodeLaunchIntents::validId) ?: return null
        @Suppress("DEPRECATION")
        val position = (extras.get(POSITION) as? Long)?.takeIf(::validPosition) ?: return null
        BrinkShortcutRequest(UUID.randomUUID().toString(), BrinkShortcutTarget.Episode(episode), handoffPositionMs = position)
    }.getOrNull()
}

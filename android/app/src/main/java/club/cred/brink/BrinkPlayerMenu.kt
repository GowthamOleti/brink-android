package club.cred.brink

import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.SessionCommand
import java.util.UUID

internal enum class BrinkPlayerMenuAction { MarkPlayed, NextEpisode }
internal data class BrinkPlayerMenuSource(val epoch: Long, val id: String, val nextId: String?, val timeline: Long,
    val intent: Long, val seek: Long, val transition: Long, val request: Long?, val library: Long)
internal data class BrinkPlayerMenuTicket(val token: String, val source: BrinkPlayerMenuSource)

/** One ephemeral service-owned capability; never persisted, backed up or shared across sessions. */
internal class BrinkPlayerMenuAuthority {
    private var latest: BrinkPlayerMenuTicket? = null
    fun open(source: BrinkPlayerMenuSource): BrinkPlayerMenuTicket = BrinkPlayerMenuTicket(UUID.randomUUID().toString(), source).also { latest = it }
    fun consume(token: String, action: BrinkPlayerMenuAction, source: BrinkPlayerMenuSource): BrinkPlayerMenuTicket? {
        val ticket = latest?.takeIf { it.token == token } ?: return null
        latest = null
        return ticket.takeIf { it.source == source && (action != BrinkPlayerMenuAction.NextEpisode || source.nextId != null) }
    }
}
internal object BrinkPlayerMenuCommands {
    const val OPEN = "club.cred.brink.player.MENU"
    const val EXECUTE = "club.cred.brink.player.MENU_ACTION"
    val open = SessionCommand(OPEN, Bundle.EMPTY)
    val execute = SessionCommand(EXECUTE, Bundle.EMPTY)
    fun opening(id: String, epoch: Long) = Bundle().apply { putString("id", id); putLong("epoch", epoch) }
    fun opening(args: Bundle): Pair<String, Long>? = runCatching {
        if (args.keySet() != setOf("id", "epoch")) return null
        val id = args.get("id") as? String ?: return null
        val epoch = args.get("epoch") as? Long ?: return null
        if (id.isBlank() || id.length > 4096 || epoch < 0) return null
        id to epoch
    }.getOrNull()
    fun execution(token: String, action: BrinkPlayerMenuAction) = Bundle().apply { putString("ticket", token); putString("action", action.name) }
    fun execution(args: Bundle): Pair<String, BrinkPlayerMenuAction>? = runCatching {
        if (args.keySet() != setOf("ticket", "action")) return null
        val token = args.get("ticket") as? String ?: return null
        val name = args.get("action") as? String ?: return null
        if (token.length !in 1..100) return null
        token to BrinkPlayerMenuAction.valueOf(name)
    }.getOrNull()
}
internal object BrinkPlayerMenuResumePolicy {
    // Queue edits/seek invalidate the action, but should not turn an internal IO pause into a user pause.
    fun allowed(before: BrinkPlayerMenuSource, current: BrinkPlayerMenuSource?): Boolean = current != null &&
        before.epoch == current.epoch && before.id == current.id && before.intent == current.intent && before.transition == current.transition
}
internal object BrinkPlayerMenuEngine {
    /** Drop past windows and current together, so finishing the last item cannot select history. */
    fun apply(player: Player, expectedCurrent: String, expectedPending: List<String>, position: Long) {
        require(player.currentMediaItem?.mediaId == expectedCurrent)
        val index = player.currentMediaItemIndex
        require((index + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId } == expectedPending)
        player.removeMediaItems(0, index + 1)
        if (expectedPending.isNotEmpty()) player.seekTo(position.coerceAtLeast(0))
    }
}

internal data class BrinkPlayerMenuView(val token: String, val id: String, val epoch: Long, val hasNext: Boolean) {
    companion object {
        fun decode(bundle: Bundle): BrinkPlayerMenuView? = runCatching {
            if (bundle.keySet() != setOf("ticket", "id", "epoch", "hasNext")) return null
            val token = bundle.get("ticket") as? String ?: return null
            val id = bundle.get("id") as? String ?: return null
            val epoch = bundle.get("epoch") as? Long ?: return null
            val hasNext = bundle.get("hasNext") as? Boolean ?: return null
            if (token.length !in 1..100 || id.isBlank() || id.length > 4096 || epoch < 0) return null
            BrinkPlayerMenuView(token, id, epoch, hasNext)
        }.getOrNull()
    }
}

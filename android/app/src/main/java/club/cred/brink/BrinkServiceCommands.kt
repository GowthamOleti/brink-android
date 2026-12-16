package club.cred.brink

import android.os.Bundle
import androidx.media3.session.SessionCommand

/**
 * Media notification / Android Auto custom actions. Offered to every accepted controller (own UID,
 * system media controls and verified car hosts). They act only on the current episode and never carry
 * queue-history, sort or player-menu authority.
 */
internal object BrinkMediaActionCommands {
    private const val PREFIX = "club.cred.brink.media."
    fun command(action: BrinkMediaAction) = SessionCommand(PREFIX + action.name, Bundle.EMPTY)
    val all: List<SessionCommand> = BrinkMediaAction.entries.map(::command)
    fun parse(customAction: String): BrinkMediaAction? = customAction.takeIf { it.startsWith(PREFIX) }
        ?.removePrefix(PREFIX)?.let { name -> BrinkMediaAction.entries.firstOrNull { it.name == name } }
}

/** Own-UID episode commands used by new-episode notifications and the mini-player menu. */
internal enum class BrinkEpisodeCommand { PlayQueued, Play, PlayNext, PlayLast, Archive, EndPlayback, Bookmark, PlayFrom, Seek, RemoveQueued }

internal object BrinkEpisodeCommands {
    const val ACTION = "club.cred.brink.episode.COMMAND"
    const val MAX_POSITION_MS = 360_000_000L
    val command = SessionCommand(ACTION, Bundle.EMPTY)
    data class Request(val command: BrinkEpisodeCommand, val episodeId: String?, val epoch: Long, val positionMs: Long? = null)
    private val positioned = setOf(BrinkEpisodeCommand.PlayFrom, BrinkEpisodeCommand.Seek)
    fun args(command: BrinkEpisodeCommand, episodeId: String?, epoch: Long, positionMs: Long? = null) = Bundle().apply {
        require((command in positioned) == (positionMs != null))
        positionMs?.let { require(it in 0..MAX_POSITION_MS); putLong("position", it) }
        putString("command", command.name); putLong("epoch", epoch); if (episodeId != null) putString("id", episodeId)
    }
    fun parse(args: Bundle): Request? = runCatching {
        val keys = args.keySet()
        if (!keys.containsAll(setOf("command", "epoch")) || !(keys - setOf("command", "epoch", "id", "position")).isEmpty()) return null
        val command = BrinkEpisodeCommand.valueOf(args.get("command") as? String ?: return null)
        val epoch = args.get("epoch") as? Long ?: return null
        val id = args.get("id") as String?
        if (epoch < 0) return null
        if (command == BrinkEpisodeCommand.EndPlayback) { if (id != null) return null }
        else if (id == null || id.isBlank() || id.length > 4096) return null
        val position = if (command in positioned) (args.get("position") as? Long)?.takeIf { it in 0..MAX_POSITION_MS } ?: return null
            else { if (args.containsKey("position")) return null; null }
        Request(command, id, epoch, position)
    }.getOrNull()
}

/** Cross-process note that the service changed likes or show speed, so the app reloads them. */
internal object BrinkExternalEdits {
    const val KEY = "externalEditRevision"
    fun bump(context: android.content.Context) {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.commitChanges { putLong(KEY, prefs.getLong(KEY, 0) + 1) }
    }
}

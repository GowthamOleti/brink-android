package club.cred.brink

import androidx.core.net.toUri

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionCommand

/** Hosts that support browse actions may queue or save an episode without starting playback. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal enum class BrinkCarBrowseAction(
    val commandId: String, val episodeCommand: BrinkEpisodeCommand?, val icon: Int, val label: Int,
) {
    Next("club.cred.brink.car.queue_next", BrinkEpisodeCommand.PlayNext, CommandButton.ICON_QUEUE_NEXT, R.string.brink_car_queue_next),
    Last("club.cred.brink.car.queue_last", BrinkEpisodeCommand.PlayLast, CommandButton.ICON_QUEUE_ADD, R.string.brink_car_queue_last),
    Remove("club.cred.brink.car.queue_remove", BrinkEpisodeCommand.RemoveQueued, CommandButton.ICON_QUEUE_REMOVE,
        R.string.brink_ui_remove_from_up_next_357fcf),
    Control("club.cred.brink.car.device", null, CommandButton.ICON_PLAY, R.string.brink_devices_control),
    Download(MediaConstants.CUSTOM_COMMAND_DOWNLOAD, null, CommandButton.ICON_UNDEFINED, R.string.brink_car_download_episode);

    fun command(): SessionCommand = SessionCommand(commandId, Bundle.EMPTY)

    fun button(context: Context): CommandButton {
        val resource = if (this == Download) R.drawable.brink_shortcut_downloads
            else CommandButton.getIconResIdForIconConstant(icon)
        val iconName = context.resources.getResourceEntryName(resource)
        return CommandButton.Builder(icon)
            .apply { if (this@BrinkCarBrowseAction == Download) setCustomIconResId(resource) }
            // Legacy car browsers load these by drawable name when opening an item's action menu.
            .setIconUri("android.resource://${context.packageName}/drawable/$iconName".toUri())
            .setDisplayName(context.getString(label))
            .setSessionCommand(command())
            .build()
    }

    companion object {
        private val queueIds = listOf(Next.commandId, Last.commandId)
        private val allIds = queueIds + Download.commandId

        fun supportsDownload(episode: Episode): Boolean = BrinkPublisherVideo.canDownload(episode) &&
            episode.audio.toUri().let { it.scheme.equals("https", true) && !it.host.isNullOrBlank() && it.userInfo == null }

        fun commands(episode: Episode, queued: Boolean = false): List<String> {
            if (!queued) return if (supportsDownload(episode)) allIds else queueIds
            return buildList {
                add(Remove.commandId)
                add(Next.commandId)
                if (supportsDownload(episode)) add(Download.commandId)
            }
        }

        fun episodeId(args: Bundle): String? {
            val mediaId = args.getString(MediaConstants.EXTRA_KEY_MEDIA_ID) ?: return null
            return BrinkAutoBrowseRepository.parse(mediaId)?.takeIf { it.kind == "episode" && it.offset == 0 && it.part == 0 }
                ?.id?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) }
        }
    }
}

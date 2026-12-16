package club.cred.brink

import androidx.core.net.toUri

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.security.MessageDigest
import java.util.UUID

/** An opaque library ID is the sole destination payload. This contract cannot request playback. */
internal object BrinkEpisodeLaunchIntents {
    const val ACTION = "club.cred.brink.action.OPEN_EPISODE"
    const val EPISODE = "brink.episode.id"
    private const val PACKAGE = BuildConfig.APPLICATION_ID
    fun validId(id: String): Boolean {
        if (id.isBlank() || id.length > 4096 || id.any(Char::isISOControl)) return false
        var index = 0
        while (index < id.length) {
            val char = id[index++]
            if (char.isHighSurrogate()) { if (index >= id.length || !id[index++].isLowSurrogate()) return false }
            else if (char.isLowSurrogate()) return false
        }
        return true
    }
    private fun digest(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun identity(id: String) = "brink-internal://episode/${digest(id)}".toUri()

    fun intent(context: Context, id: String): Intent {
        require(validId(id))
        return Intent(ACTION).setComponent(ComponentName(context, MainActivity::class.java)).setPackage(context.packageName)
            .setData(identity(id)).putExtra(EPISODE, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
    fun parse(intent: Intent): BrinkShortcutRequest? = runCatching {
        if (intent.action != ACTION || intent.component != ComponentName(PACKAGE, MainActivity::class.java.name) ||
            intent.`package` != PACKAGE || intent.selector != null || intent.clipData != null) return null
        // Reject additional caller payloads rather than accepting URLs, playback flags or rich bodies.
        val extras = intent.extras ?: return null
        if (extras.keySet() != setOf(EPISODE)) return null
        val id = (extras.get(EPISODE) as? String)?.takeIf(::validId) ?: return null
        if (intent.data != identity(id)) return null
        BrinkShortcutRequest(UUID.randomUUID().toString(), BrinkShortcutTarget.Episode(id))
    }.getOrNull()

    fun pendingIntent(context: Context, id: String): PendingIntent = PendingIntent.getActivity(context, 0, intent(context, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Notification tags are strings, so distinct show IDs cannot collide through String.hashCode(). */
    fun notificationTag(showId: String): String { require(validId(showId)); return "brink-show-release:${digest(showId)}" }
}

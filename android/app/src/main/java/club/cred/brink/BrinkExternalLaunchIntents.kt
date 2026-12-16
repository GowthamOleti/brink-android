package club.cred.brink

import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.provider.MediaStore
import java.util.UUID

/** Android voice search supplies text only. Caller URLs, media IDs and playback extras are ignored. */
internal object BrinkExternalLaunchIntents {
    fun parse(intent: Intent): BrinkShortcutRequest? {
        BrinkHomeWidgetPlayActivity.consume(intent)?.let { return it }
        BrinkEpisodeLaunchIntents.parse(intent)?.let { return it }
        BrinkLauncherShortcuts.parse(intent)?.let { return it }
        if (intent.action == Intent.ACTION_VIEW) BrinkShareLinks.parse(intent.data)?.let {
            return BrinkShortcutRequest(UUID.randomUUID().toString(), BrinkShortcutTarget.Link(it))
        }
        return runCatching {
            if (intent.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH || intent.data != null) return null
            val component = ComponentName(BuildConfig.APPLICATION_ID, MainActivity::class.java.name)
            if (intent.component != null && intent.component != component) return null
            if (intent.`package` != null && intent.`package` != component.packageName) return null
            val raw = intent.extras?.get(SearchManager.QUERY) ?: intent.extras?.get(MediaStore.EXTRA_MEDIA_TITLE)
            if (raw != null && raw !is String) return null
            val query = (raw as? String)?.trim()?.takeIf { it.isNotBlank() }
            if (query != null && (query.length > 200 || query.any(Char::isISOControl))) return null
            BrinkShortcutRequest(UUID.randomUUID().toString(), BrinkShortcutTarget.Resume, query)
        }.getOrNull()
    }
}

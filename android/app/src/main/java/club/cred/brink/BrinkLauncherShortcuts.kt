package club.cred.brink

import androidx.core.graphics.createBitmap

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import coil3.request.allowHardware
import coil3.toBitmap
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface BrinkShortcutTarget {
    data object Resume : BrinkShortcutTarget
    data object Player : BrinkShortcutTarget
    data object Inbox : BrinkShortcutTarget
    data class WidgetPlay(val id: String, val recent: Boolean = false) : BrinkShortcutTarget
    data object UpNext : BrinkShortcutTarget
    data object Search : BrinkShortcutTarget
    data object Downloads : BrinkShortcutTarget
    data class Show(val showId: String) : BrinkShortcutTarget
    data class Episode(val episodeId: String) : BrinkShortcutTarget
    /** Inbound brink:// episode link: resolved against the library, opened without playback. */
    data class Link(val request: BrinkShareLinks.Request) : BrinkShortcutTarget
    data object Bookmarks : BrinkShortcutTarget
}
internal data class BrinkShortcutRequest(val token: String, val target: BrinkShortcutTarget, val voiceQuery: String? = null,
    val handoffPositionMs: Long? = null)

/** Launcher metadata contains no URLs, notes, episode bodies or private listening positions. */
internal object BrinkLauncherShortcuts {
    const val ACTION = "club.cred.brink.action.SHORTCUT"
    const val TARGET = "brink.shortcut.target"
    const val SHOW = "brink.shortcut.show"
    const val RESUME_ID = "brink-resume"
    private const val PACKAGE = BuildConfig.APPLICATION_ID
    private val queued = AtomicBoolean()
    private val dirty = AtomicBoolean()
    private var lastSignature: String? = null
    private var pinnedCursor = 0

    internal fun validShowId(id: String): Boolean = id.isNotBlank() && id.length <= 4096 && id.none { it.isISOControl() }
    internal fun dynamicCapacity(maximum: Int, staticCount: Int): Int = (maximum - staticCount).coerceIn(0, 1)
    internal fun availabilityChange(enabled: Boolean, available: Boolean): Int = if (enabled == available) 0 else if (available) 1 else -1
    internal fun shouldPublish(previous: String?, next: String): Boolean = previous != next
    internal fun showId(id: String): String {
        require(validShowId(id))
        val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        return "brink-show-" + digest.joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun intent(context: Context, target: BrinkShortcutTarget): Intent =
        if (target is BrinkShortcutTarget.Episode) BrinkEpisodeLaunchIntents.intent(context, target.episodeId)
        else if (target is BrinkShortcutTarget.Link) Intent(Intent.ACTION_VIEW, BrinkShareLinks.uri(target.request))
            .setComponent(ComponentName(context, MainActivity::class.java)).setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        else Intent(ACTION)
        .setComponent(ComponentName(context, MainActivity::class.java)).setPackage(context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(TARGET, when (target) {
            is BrinkShortcutTarget.Episode -> error("Episode destinations use their own intent contract")
            is BrinkShortcutTarget.Link -> error("Links use their own intent contract")
            BrinkShortcutTarget.Bookmarks -> "bookmarks"
            BrinkShortcutTarget.Resume -> "resume"
            BrinkShortcutTarget.Player -> "player"
            BrinkShortcutTarget.Inbox -> "inbox"
            is BrinkShortcutTarget.WidgetPlay -> error("Widget playback requires a private activity")
            BrinkShortcutTarget.UpNext -> "up-next"
            BrinkShortcutTarget.Search -> "search"
            BrinkShortcutTarget.Downloads -> "downloads"
            is BrinkShortcutTarget.Show -> { require(validShowId(target.showId)); "show" }
        }).apply { if (target is BrinkShortcutTarget.Show) putExtra(SHOW, target.showId) }

    fun parse(intent: Intent): BrinkShortcutRequest? = try {
        if (intent.action != ACTION || intent.data != null || intent.component != ComponentName(PACKAGE, MainActivity::class.java.name) ||
            (intent.`package` != null && intent.`package` != PACKAGE)) null
        else {
            val show = intent.extras?.get(SHOW)
            val target = when (intent.extras?.get(TARGET)) {
                "resume" -> BrinkShortcutTarget.Resume
                "player" -> BrinkShortcutTarget.Player
                "inbox" -> BrinkShortcutTarget.Inbox
                "up-next" -> BrinkShortcutTarget.UpNext
                "search" -> BrinkShortcutTarget.Search
                "downloads" -> BrinkShortcutTarget.Downloads
                "bookmarks" -> BrinkShortcutTarget.Bookmarks
                "show" -> (show as? String)?.takeIf(::validShowId)?.let { BrinkShortcutTarget.Show(it) }
                else -> null
            }
            if (target == null || (target !is BrinkShortcutTarget.Show && show != null)) null
            else BrinkShortcutRequest(UUID.randomUUID().toString(), target)
        }
    } catch (_: RuntimeException) { null }

    internal fun canResume(context: Context, id: String?): Boolean = id != null && BrinkCatalogStore.containsEpisode(context, id, excludeLocalFiles = false)
    fun reportResume(context: Context) {
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            runCatching { app.getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(RESUME_ID) }
        }
    }

    fun install(context: Context) = refresh(context)
    fun refresh(context: Context) {
        dirty.set(true)
        if (!queued.compareAndSet(false, true)) return
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            try {
                dirty.set(false)
                if (!BrinkStorage.restoring) publish(app)
            } catch (_: RuntimeException) { /* Unsupported/restricted launcher must not affect playback. */ }
            finally { queued.set(false); if (dirty.getAndSet(false)) refresh(app) }
        }
    }
    private fun publish(context: Context) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        if (manager.isRateLimitingActive) return
        // Read only the durable current ID; snapshot() may perform a legacy full-library migration.
        val saved = BrinkStorage.read(context, "playback")?.let(::JSONObject)
        val current = saved?.optString("current")?.takeIf { id -> id.isNotBlank() && id != "null" }
        // With playback ended and Up Next waiting, Resume starts Up Next (as the widget offers); the shortcut used to
        // disappear, or a pinned one said "Play an episode in Brink first".
        val firstQueued = saved?.optJSONArray("queue")?.let { queue -> (0 until minOf(queue.length(), 8)).map(queue::optString).firstOrNull { canResume(context, it) } }
        val valid = canResume(context, current) || (current == null && firstQueued != null)
        val capacity = dynamicCapacity(manager.maxShortcutCountPerActivity, manager.manifestShortcuts.size)
        val signature = "$valid:$capacity"
        val existing = manager.dynamicShortcuts.any { it.id == RESUME_ID }
        if (shouldPublish(lastSignature, signature) || existing != (valid && capacity > 0)) {
            if (valid && capacity > 0) manager.addDynamicShortcuts(listOf(shortcut(context, BrinkShortcutTarget.Resume, null)))
            else manager.removeDynamicShortcuts(listOf(RESUME_ID))
            lastSignature = signature
        }
        val pinned = manager.pinnedShortcuts.filter { it.id.startsWith("brink-show-") }.sortedBy { it.id }
        if (pinned.isNotEmpty()) {
            repeat(minOf(16, pinned.size)) { offset ->
                val entry = pinned[(pinnedCursor + offset) % pinned.size]
                val target = entry.intent?.let(::parse)?.target as? BrinkShortcutTarget.Show
                val available = target != null && BrinkCatalogStore.containsShow(context, target.showId)
                when (availabilityChange(entry.isEnabled, available)) {
                    -1 -> manager.disableShortcuts(listOf(entry.id), context.getString(R.string.brink_ui2_shortcut_show_gone))
                    1 -> manager.enableShortcuts(listOf(entry.id))
                }
            }
            pinnedCursor = (pinnedCursor + minOf(16, pinned.size)) % pinned.size
        }
        val resumePins = manager.pinnedShortcuts.filter { it.id == RESUME_ID }
        if (resumePins.any { it.isEnabled != valid }) {
            if (valid) manager.enableShortcuts(listOf(RESUME_ID))
            else manager.disableShortcuts(listOf(RESUME_ID), context.getString(R.string.brink_ui2_shortcut_play_first))
        }
    }
    fun requestPin(context: Context, target: BrinkShortcutTarget, title: String? = null, icon: Icon? = null): Boolean = try {
        val manager = context.getSystemService(ShortcutManager::class.java)
        manager != null && manager.isRequestPinShortcutSupported && manager.requestPinShortcut(shortcut(context, target, title, icon), null)
    } catch (_: RuntimeException) { false }

    /** Pins a show with its own artwork as the launcher icon; the generic show glyph remains the fallback. */
    suspend fun requestShowPin(context: Context, show: Show): Boolean =
        requestPin(context, BrinkShortcutTarget.Show(show.id), show.title, showIcon(context, show.artworkUrl.ifBlank { null } ?: show.artwork))

    /**
     * Adaptive icon from artwork: the cover fills the 72dp visible mask region exactly, over a full-bleed
     * copy that only shows during launcher parallax. One small bitmap, decoded off the main thread.
     */
    internal suspend fun showIcon(context: Context, artwork: Any?): Icon? = runCatching {
        val size = ADAPTIVE_ICON_PX
        val inset = size / 6
        val art = (coil3.SingletonImageLoader.get(context).execute(coil3.request.ImageRequest.Builder(context)
            .data(artwork).size(size - 2 * inset).allowHardware(false)
            .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build()) as? coil3.request.SuccessResult)
            ?.image?.toBitmap() ?: return@runCatching null
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val bitmap = createBitmap(size, size)
            val canvas = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(art, null, android.graphics.Rect(0, 0, size, size), paint)
            canvas.drawBitmap(art, null, android.graphics.Rect(inset, inset, size - inset, size - inset), paint)
            Icon.createWithAdaptiveBitmap(bitmap)
        }
    }.getOrNull()
    /** 108dp adaptive canvas at xxxhdpi. */
    private const val ADAPTIVE_ICON_PX = 432

    private fun shortcut(context: Context, target: BrinkShortcutTarget, title: String?, customIcon: Icon? = null): ShortcutInfo {
        val (id, label, icon) = when (target) {
            BrinkShortcutTarget.Inbox, is BrinkShortcutTarget.WidgetPlay -> error("Not a launcher shortcut")
            is BrinkShortcutTarget.Episode -> error("Episode destinations are not launcher shortcuts")
            is BrinkShortcutTarget.Link -> error("Links are not launcher shortcuts")
            BrinkShortcutTarget.Bookmarks -> Triple("brink-bookmarks", R.string.brink_shortcut_player, R.drawable.brink_shortcut_play)
            BrinkShortcutTarget.Resume -> Triple(RESUME_ID, R.string.brink_shortcut_resume, R.drawable.brink_shortcut_play)
            BrinkShortcutTarget.Player -> Triple("brink-player", R.string.brink_shortcut_player, R.drawable.brink_shortcut_play)
            BrinkShortcutTarget.UpNext -> Triple("brink-up-next", R.string.brink_shortcut_up_next, R.drawable.brink_shortcut_up_next)
            BrinkShortcutTarget.Search -> Triple("brink-search", R.string.brink_shortcut_search, R.drawable.brink_shortcut_search)
            BrinkShortcutTarget.Downloads -> Triple("brink-downloads", R.string.brink_shortcut_downloads, R.drawable.brink_shortcut_downloads)
            is BrinkShortcutTarget.Show -> Triple(showId(target.showId), R.string.brink_shortcut_show, R.drawable.brink_shortcut_show)
        }
        val text = title?.trim()?.takeIf { it.isNotEmpty() }?.take(80) ?: context.getString(label)
        return ShortcutInfo.Builder(context, id).setShortLabel(text).setLongLabel(text)
            .setIcon(customIcon ?: Icon.createWithResource(context, icon)).setIntent(intent(context, target)).build()
    }
}

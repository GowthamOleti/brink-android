package club.cred.brink

import androidx.core.net.toUri

import androidx.compose.ui.res.stringResource

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken

/**
 * Google Engage "Continue listening": publishes up to five in-progress episodes to Android surfaces.
 * Entries open with brink:// links, which show the episode page and never autoplay. Google must
 * enrol the app before these clusters appear anywhere; publishing is a no-op otherwise.
 */
internal object BrinkEngage {
    const val MAX = 5
    data class Candidate(val episode: Episode, val positionMs: Long, val lastPlayedAt: Long)
    fun candidates(history: List<ListeningEntry>, completed: Set<String>, archived: Set<String>, lookup: (String) -> Episode?): List<Candidate> =
        history.asSequence().filter { it.positionMs > 0 && it.episodeId !in completed && it.episodeId !in archived }
            .sortedByDescending { it.lastPlayedAt }.mapNotNull { entry -> lookup(entry.episodeId)?.let { Candidate(it, entry.positionMs, entry.lastPlayedAt) } }
            .filter { BrinkShareLinks.link(it.episode, it.positionMs) != null }.take(MAX).toList()

    @Volatile private var lastSignature: String? = null
    @Volatile private var unavailableUntil = 0L
    /** Same entries, same minute-rounded progress: nothing to republish. */
    fun signature(items: List<Candidate>): String = items.joinToString("|") { "${it.episode.id}:${it.positionMs / 60_000}" }
    /** Call from an IO thread (never the persistence writer); skips unchanged clusters and caches "unavailable" for a day. */
    fun publish(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (!force && System.currentTimeMillis() < unavailableUntil) return
        val items = runCatching {
            BrinkStorage.transaction(app) {
                val progress = BrinkProgress(app).snapshot()
                candidates(progress.history, progress.completed, BrinkArchiveStore(app).snapshot()) { BrinkCatalogStore.preview(app, it) }
            }
        }.getOrElse { return }
        val signature = signature(items)
        if (!force && signature == lastSignature) return
        val client = runCatching { com.google.android.engage.service.AppEngagePublishClient(app) }.getOrElse { return }
        client.isServiceAvailable.addOnSuccessListener { available ->
            if (available != true) { unavailableUntil = System.currentTimeMillis() + 86_400_000; return@addOnSuccessListener }
            lastSignature = signature
            if (items.isEmpty()) { client.deleteContinuationCluster(); return@addOnSuccessListener }
            val cluster = com.google.android.engage.common.datamodel.ContinuationCluster.Builder().apply {
                items.forEach { item -> addEntity(entity(item)) }
            }.build()
            client.publishContinuationCluster(com.google.android.engage.service.PublishContinuationClusterRequest.Builder()
                .setContinuationCluster(cluster).build())
        }
    }
    private fun entity(item: Candidate): com.google.android.engage.audio.datamodel.PodcastEpisodeEntity {
        val episode = item.episode
        val durationMs = episode.durationSeconds.coerceAtLeast(0) * 1000
        return com.google.android.engage.audio.datamodel.PodcastEpisodeEntity.Builder()
            .setEntityId(episode.id.take(200)).setName(episode.title.take(200)).setPodcastSeriesTitle(episode.showTitle.take(200))
            .setPlayBackUri(requireNotNull(BrinkShareLinks.link(episode, item.positionMs)))
            .apply { if (durationMs > 0) { setDurationMillis(durationMs); setProgressPercentComplete(((item.positionMs * 100) / durationMs).toInt().coerceIn(1, 99)) } }
            .apply { if (episode.publishedAt > 0) setPublishDateEpochMillis(episode.publishedAt) }
            .setLastEngagementTimeMillis(item.lastPlayedAt)
            .apply { episode.artworkUrl.takeIf { it.startsWith("https://") }?.let { art ->
                addPosterImage(com.google.android.engage.common.datamodel.Image.Builder().setImageUri(art.toUri())
                    .setImageWidthInPixel(600).setImageHeightInPixel(600).build())
            } }
            .build()
    }
}

/** Engage asks apps to republish on these broadcasts. Republishing is the only effect. */
class BrinkEngageReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(
                "com.google.android.engage.action.PUBLISH_RECOMMENDATION",
                "com.google.android.engage.action.PUBLISH_FEATURED",
                "com.google.android.engage.action.PUBLISH_CONTINUATION"
            )) return
        val pending = goAsync()
        Thread { try { BrinkEngage.publish(context, force = true) } finally { pending.finish() } }.start()
    }
}

/** Google Play in-app review: ask only after real use, at most every 120 days. Play decides whether it shows. */
internal object BrinkReviewPrompt {
    private const val KEY = "reviewAskedAt"
    @Volatile private var checked = false
    fun shouldAsk(completedEpisodes: Int, installedAt: Long, askedAt: Long, now: Long): Boolean =
        completedEpisodes >= 5 && now - installedAt >= 7L * 86_400_000 && (askedAt == 0L || now - askedAt >= 120L * 86_400_000)
    fun maybeAsk(activity: Activity) {
        if (checked) return
        checked = true // At most one eligibility check per process.
        val app = activity.applicationContext
        BrinkPersistenceExecutor.submit {
            val prefs = BrinkStorage.preferences(app, "brink-native")
            val installed = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).firstInstallTime }.getOrDefault(System.currentTimeMillis())
            val ok = shouldAsk(BrinkProgress(app).snapshot().completed.size, installed, prefs.getLong(KEY, 0), System.currentTimeMillis())
            if (ok) prefs.commitChanges { putLong(KEY, System.currentTimeMillis()) }
            ok
        }.whenComplete { ok, _ ->
            if (ok != true) return@whenComplete
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                val manager = com.google.android.play.core.review.ReviewManagerFactory.create(activity)
                manager.requestReviewFlow().addOnSuccessListener { info -> if (!activity.isFinishing) manager.launchReviewFlow(activity, info) }
            }
        }
    }
    fun storeIntent(context: Context): Intent = Intent(Intent.ACTION_VIEW, "market://details?id=${context.packageName}".toUri())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Tasker / Locale plugin actions. Playback controls only: nothing that deletes, archives or edits the library. */
internal enum class BrinkTaskerAction(val label: String) {
    Play("Play"), Pause("Pause"), Toggle("Play or pause"), SkipForward("Skip forward"), SkipBack("Skip back"),
    NextEpisode("Next episode"), MarkPlayed("Mark current episode as played"), Like("Like or unlike current episode"),
    Speed("Cycle playback speed"), Bookmark("Bookmark current position"), EndPlayback("End current playback"),
    Sleep15("Sleep timer: 15 minutes"), Sleep30("Sleep timer: 30 minutes"), Sleep60("Sleep timer: 60 minutes"), CancelSleep("Cancel sleep timer");
    companion object {
        const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
        const val EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"
        const val FIRE = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
        const val KEY = "club.cred.brink.tasker.action"
        fun bundle(action: BrinkTaskerAction) = Bundle().apply { putString(KEY, action.name) }
        fun parse(bundle: Bundle?): BrinkTaskerAction? = runCatching {
            val raw = bundle?.getString(KEY) ?: return null
            if (bundle.keySet() != setOf(KEY)) return null
            BrinkTaskerAction.valueOf(raw)
        }.getOrNull()
    }
}

/** Tasker opens this to choose an action; it returns the plugin bundle and a readable blurb. */
class BrinkTaskerEditActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = monochromeColors(BRINK_DARK_MODE_AVAILABLE && androidx.compose.foundation.isSystemInDarkTheme())) {
                Surface(Modifier.fillMaxSize()) {
                    LazyColumn(contentPadding = PaddingValues(BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        item { Text(stringResource(R.string.brink_label_brink_action), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = BrinkSpacing.space200)) }
                        items(BrinkTaskerAction.entries) { action ->
                            ListItem(onClick = {
                                setResult(RESULT_OK, Intent().putExtra(BrinkTaskerAction.EXTRA_BUNDLE, BrinkTaskerAction.bundle(action))
                                    .putExtra(BrinkTaskerAction.EXTRA_BLURB, action.label))
                                finish()
                            }, content = { Text(brinkUiLabel(action.label)) })
                        }
                    }
                }
            }
        }
    }
}

/** Tasker fires this; playback commands go through the shared media session like widget buttons. */
class BrinkTaskerFireReceiver : BroadcastReceiver() {
    companion object { private val connections = BrinkWidgetCommandGate(2) }
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BrinkTaskerAction.FIRE) return
        val action = BrinkTaskerAction.parse(intent.getBundleExtra(BrinkTaskerAction.EXTRA_BUNDLE)) ?: return
        val app = context.applicationContext
        if (BrinkStorage.restoring) return
        val epoch = BrinkStorage.restoreEpoch()
        val lease = connections.acquire() ?: return
        val pending = try { goAsync() } catch (_: Exception) { lease.close(); return }
        when (action) {
            BrinkTaskerAction.Sleep15, BrinkTaskerAction.Sleep30, BrinkTaskerAction.Sleep60, BrinkTaskerAction.CancelSleep -> {
                BrinkPersistenceExecutor.mutate(app, epoch) {
                    when (action) {
                        BrinkTaskerAction.Sleep15 -> BrinkSleepStore.startMinutes(app, 15)
                        BrinkTaskerAction.Sleep30 -> BrinkSleepStore.startMinutes(app, 30)
                        BrinkTaskerAction.Sleep60 -> BrinkSleepStore.startMinutes(app, 60)
                        else -> BrinkSleepStore.cancel(app)
                    }
                }.whenComplete { _, _ -> lease.close(); pending.finish() }
                return
            }
            else -> Unit
        }
        val future = runCatching { MediaController.Builder(app, SessionToken(app, ComponentName(app, BrinkPlaybackService::class.java))).buildAsync() }
            .getOrElse { lease.close(); pending.finish(); return }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var closed = false
        var timeout: Runnable? = null
        fun finish() {
            if (closed) return
            closed = true; timeout?.let(main::removeCallbacks)
            MediaController.releaseFuture(future); lease.close(); pending.finish()
        }
        timeout = Runnable { finish() }.also { main.postDelayed(it, 8_000) }
        future.addListener({
            if (closed) return@addListener
            try {
                val player = future.get()
                if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) { finish(); return@addListener }
                val media = when (action) {
                    BrinkTaskerAction.NextEpisode -> BrinkMediaAction.NextEpisode
                    BrinkTaskerAction.MarkPlayed -> BrinkMediaAction.MarkPlayed
                    BrinkTaskerAction.Like -> BrinkMediaAction.Like
                    BrinkTaskerAction.Speed -> BrinkMediaAction.Speed
                    else -> null
                }
                val sent = when {
                    media != null -> player.sendCustomCommand(BrinkMediaActionCommands.command(media), Bundle.EMPTY)
                    action == BrinkTaskerAction.Bookmark -> player.currentMediaItem?.mediaId?.let { id ->
                        player.sendCustomCommand(BrinkEpisodeCommands.command, BrinkEpisodeCommands.args(BrinkEpisodeCommand.Bookmark, id, epoch))
                    }
                    action == BrinkTaskerAction.EndPlayback -> player.sendCustomCommand(BrinkEpisodeCommands.command,
                        BrinkEpisodeCommands.args(BrinkEpisodeCommand.EndPlayback, null, epoch))
                    else -> null
                }
                if (sent != null) { sent.addListener({ finish() }, ContextCompat.getMainExecutor(app)); return@addListener }
                when (action) {
                    BrinkTaskerAction.Play -> { if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() }
                    BrinkTaskerAction.Pause -> player.pause()
                    BrinkTaskerAction.Toggle -> if (player.playWhenReady) player.pause() else { if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() }
                    BrinkTaskerAction.SkipForward -> player.seekForward()
                    BrinkTaskerAction.SkipBack -> player.seekBack()
                    else -> Unit
                }
                main.postDelayed({ finish() }, 1_500)
            } catch (_: Exception) { finish() }
        }, ContextCompat.getMainExecutor(app))
    }
}

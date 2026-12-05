package club.cred.brink.tv

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import club.cred.brink.BrinkArchiveStore
import club.cred.brink.BrinkCatalogStore
import club.cred.brink.BrinkEngage
import club.cred.brink.BrinkProgress
import club.cred.brink.BrinkStorage

/**
 * Publishes in-progress episodes to the home screen's Watch Next ("Play next" / Continue) row.
 * Rows open the episode page with Resume focused; they never start playback. Only Brink's own rows
 * are read or changed, and a row the viewer removed stays removed until they listen to it again.
 */
internal object BrinkTvWatchNext {
    data class Entry(val episodeId: String, val title: String, val show: String, val artworkUrl: String,
        val durationMs: Long, val positionMs: Long, val lastPlayedAt: Long)

    /** An existing Watch Next row owned by Brink. */
    data class Row(val id: Long, val episodeId: String, val browsable: Boolean, val lastEngagement: Long)

    sealed interface Change {
        data class Insert(val entry: Entry) : Change
        data class Update(val rowId: Long, val entry: Entry) : Change
        data class Delete(val rowId: Long) : Change
    }

    /**
     * Pure reconciliation: delete rows for finished or dropped episodes, refresh visible ones, and re-add a row the
     * viewer removed only after they listened to that episode again.
     */
    fun plan(entries: List<Entry>, rows: List<Row>): List<Change> {
        val wanted = entries.associateBy(Entry::episodeId)
        val changes = mutableListOf<Change>()
        val kept = mutableSetOf<String>()
        rows.forEach { row ->
            val entry = wanted[row.episodeId]
            when {
                entry == null || row.episodeId in kept -> changes += Change.Delete(row.id)
                row.browsable -> { kept += row.episodeId; changes += Change.Update(row.id, entry) }
                entry.lastPlayedAt > row.lastEngagement -> { kept += row.episodeId; changes += Change.Delete(row.id); changes += Change.Insert(entry) }
                else -> kept += row.episodeId
            }
        }
        entries.filter { it.episodeId !in kept }.forEach { changes += Change.Insert(it) }
        return changes
    }

    @Volatile private var lastSignature: String? = null

    /** Call off the main thread. Devices without a TV provider are skipped silently. */
    fun publish(context: Context) {
        val app = context.applicationContext
        val entries = runCatching {
            BrinkStorage.transaction(app) {
                val progress = BrinkProgress(app).snapshot()
                BrinkEngage.candidates(progress.history, progress.completed, BrinkArchiveStore(app).snapshot()) { BrinkCatalogStore.preview(app, it) }
            }.map { item ->
                val episode = item.episode
                Entry(episode.id, episode.title.take(200), episode.showTitle.take(200), episode.artworkUrl,
                    episode.durationSeconds.coerceAtLeast(0) * 1000, item.positionMs, item.lastPlayedAt)
            }
        }.getOrElse { return }
        val signature = entries.joinToString("|") { "${it.episodeId}:${it.positionMs / 60_000}:${it.lastPlayedAt}" }
        if (signature == lastSignature) return
        runCatching {
            val resolver = app.contentResolver
            plan(entries, rows(app)).forEach { change ->
                when (change) {
                    is Change.Delete -> resolver.delete(TvContractCompat.buildWatchNextProgramUri(change.rowId), null, null)
                    is Change.Update -> resolver.update(TvContractCompat.buildWatchNextProgramUri(change.rowId),
                        program(app, change.entry).toContentValues(), null, null)
                    is Change.Insert -> resolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, program(app, change.entry).toContentValues())
                }
            }
            lastSignature = signature
        }
    }

    @SuppressLint("RestrictedApi")
    private fun rows(context: Context): List<Row> {
        val cursor = context.contentResolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI,
            WatchNextProgram.PROJECTION, null, null, null) ?: return emptyList()
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val program = WatchNextProgram.fromCursor(it)
                    val episodeId = program.internalProviderId ?: continue
                    add(Row(program.id, episodeId, program.isBrowsable, program.lastEngagementTimeUtcMillis))
                }
            }
        }
    }

    @SuppressLint("RestrictedApi")
    private fun program(context: Context, entry: Entry): WatchNextProgram {
        val intent = BrinkTvLaunch.continueIntent(context, entry.episodeId)
        return WatchNextProgram.Builder()
            .setType(TvContractCompat.WatchNextPrograms.TYPE_CLIP)
            .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
            .setLastEngagementTimeUtcMillis(entry.lastPlayedAt)
            .setTitle(entry.title)
            .setDescription(entry.show)
            .apply {
                if (entry.durationMs > 0) {
                    setDurationMillis(entry.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    setLastPlaybackPositionMillis(entry.positionMs.coerceIn(0, entry.durationMs).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                }
                entry.artworkUrl.takeIf { it.startsWith("https://") }?.let {
                    setPosterArtUri(it.toUri()).setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_1_1)
                }
            }
            .setInternalProviderId(entry.episodeId)
            .setIntentUri(intent.toUri(Intent.URI_INTENT_SCHEME).toUri())
            .build()
    }
}

package club.cred.brink.wear

import android.app.PendingIntent
import android.content.Intent
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.*

/** No network, phone polling, bitmaps or per-second updates on these always-available surfaces. */
class BrinkWatchTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val result = SettableFuture.create<TileBuilders.Tile>()
        val task = scope.launch {
            try { result.set(buildTile()) }
            catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (error: Exception) { result.setException(error) }
        }
        result.addListener({ if (result.isCancelled) task.cancel() }, com.google.common.util.concurrent.MoreExecutors.directExecutor())
        return result
    }
    private fun buildTile(): TileBuilders.Tile {
        val entries = BrinkWatchApplication.library(this).entries.value
        val ready = entries.filter { it.state == BrinkWatchDownloadState.Ready }
        val action = ActionBuilders.LaunchAction.Builder().setAndroidActivity(ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName).setClassName(BrinkWatchActivity::class.java.name)
            .addKeyToExtraMapping("brink.watch.route", ActionBuilders.AndroidStringExtra.Builder().setValue("watch").build()).build()).build()
        val clickable = ModifiersBuilders.Clickable.Builder().setId("brink-saved").setOnClick(action).build()
        fun text(value: String, size: Float) = LayoutElementBuilders.Text.Builder().setText(value)
            .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(DimensionBuilders.sp(size))
                .setColor(ColorBuilders.argb(0xFFFFFFFF.toInt())).build())
            .setMaxLines(2).setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER).build()
        val column = LayoutElementBuilders.Column.Builder().setWidth(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text("Brink", 20f))
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(12f)).build())
            .addContent(text("${ready.size} saved on watch", 16f))
        ready.firstOrNull { !it.completed }?.let { episode ->
            column.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(8f)).build())
                .addContent(text(episode.title.take(80), 14f))
        }
        column.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(12f)).build())
            .addContent(text(if (ready.isEmpty()) "Open Brink to save episodes" else "Open saved episodes", 14f))
        val root = LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(clickable)
                .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription("Brink. ${ready.size} saved episodes. Open watch library.").build())
                .setBackground(ModifiersBuilders.Background.Builder().setColor(ColorBuilders.argb(0xFF000000.toInt())).build())
                .setPadding(ModifiersBuilders.Padding.Builder().setAll(DimensionBuilders.dp(20f)).build()).build())
            .addContent(column.build()).build()
        val layout = LayoutElementBuilders.Layout.Builder().setRoot(root).build()
        val timeline = TimelineBuilders.Timeline.Builder().addTimelineEntry(TimelineBuilders.TimelineEntry.Builder().setLayout(layout).build()).build()
        return TileBuilders.Tile.Builder().setResourcesVersion("1").setTileTimeline(timeline)
            .setFreshnessIntervalMillis(5 * 60_000L).build()
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion("1").build())
}

class BrinkWatchComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? =
        withContext(Dispatchers.IO) {
            data(request.complicationType, BrinkWatchApplication.library(this@BrinkWatchComplicationService).entries.value.count { it.state == BrinkWatchDownloadState.Ready })
        }

    override fun getPreviewData(type: ComplicationType): ComplicationData? = data(type, 3)

    private fun data(type: ComplicationType, count: Int): ComplicationData? {
        val description = PlainComplicationText.Builder("$count saved podcasts. Open Brink.").build()
        val tap = PendingIntent.getActivity(this, 3001, Intent(this, BrinkWatchActivity::class.java).putExtra("brink.watch.route", "watch"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(PlainComplicationText.Builder("$count").build(), description)
                .setTitle(PlainComplicationText.Builder("saved").build()).setTapAction(tap).build()
            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(PlainComplicationText.Builder("$count episodes saved on watch").build(), description)
                .setTitle(PlainComplicationText.Builder("Brink").build()).setTapAction(tap).build()
            else -> null
        }
    }
}

package club.cred.brink.wear

import android.app.PendingIntent
import android.content.Intent
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material3.CardColors
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textEdgeButton
import androidx.wear.protolayout.material3.titleCard
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.protolayout.types.layoutString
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

private fun mono(argb: Long) = LayoutColor(argb.toInt())

/** Same monochrome roles as [BrinkWatchTheme]; the tile never takes wallpaper colour. */
private val BrinkTileColors = ColorScheme(
    primary = mono(0xFFFFFFFF), primaryDim = mono(0xFFE6E6E6), primaryContainer = mono(0xFF3A3A3A),
    onPrimary = mono(0xFF000000), onPrimaryContainer = mono(0xFFFFFFFF),
    secondary = mono(0xFFDADADA), secondaryDim = mono(0xFFC4C4C4), secondaryContainer = mono(0xFF2B2B2B),
    onSecondary = mono(0xFF000000), onSecondaryContainer = mono(0xFFF2F2F2),
    tertiary = mono(0xFFBDBDBD), tertiaryDim = mono(0xFFA8A8A8), tertiaryContainer = mono(0xFF333333),
    onTertiary = mono(0xFF000000), onTertiaryContainer = mono(0xFFF2F2F2),
    surfaceContainerLow = mono(0xFF121212), surfaceContainer = mono(0xFF1E1E1E), surfaceContainerHigh = mono(0xFF292929),
    onSurface = mono(0xFFFFFFFF), onSurfaceVariant = mono(0xFFBDBDBD), outline = mono(0xFF8C8C8C), outlineVariant = mono(0xFF404040),
    background = mono(0xFF000000), onBackground = mono(0xFFFFFFFF),
)

/** No network, phone polling, bitmaps or per-second updates on these always-available surfaces. */
class BrinkWatchTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val result = SettableFuture.create<TileBuilders.Tile>()
        val task = scope.launch {
            try { result.set(buildTile(requestParams.deviceConfiguration)) }
            catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (error: Exception) { result.setException(error) }
        }
        result.addListener({ if (result.isCancelled) task.cancel() }, com.google.common.util.concurrent.MoreExecutors.directExecutor())
        return result
    }
    /** M3 Expressive tile: title, one title card for the next saved episode, and an edge button to open the library. */
    private fun buildTile(device: DeviceParametersBuilders.DeviceParameters): TileBuilders.Tile {
        val entries = BrinkWatchApplication.library(this).entries.value
        val ready = entries.filter { it.state == BrinkWatchDownloadState.Ready }
        fun open(id: String) = ModifiersBuilders.Clickable.Builder().setId(id).setOnClick(ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(ActionBuilders.AndroidActivity.Builder()
                .setPackageName(packageName).setClassName(BrinkWatchActivity::class.java.name)
                .addKeyToExtraMapping("brink.watch.route", ActionBuilders.AndroidStringExtra.Builder().setValue("watch").build()).build())
            .build()).build()
        val savedLine = "${ready.size} saved on watch"
        val next = ready.firstOrNull { !it.completed }
        val root = materialScope(this, device, allowDynamicTheme = false, defaultColorScheme = BrinkTileColors) {
            primaryLayout(
                titleSlot = { text("Brink".layoutString) },
                mainSlot = {
                    if (next != null) titleCard(
                        onClick = open("brink-next"),
                        title = { text(next.title.take(80).layoutString, maxLines = 2) },
                        content = { text(savedLine.layoutString) },
                        // Tonal card so the edge button stays the one high-emphasis action.
                        colors = CardColors(backgroundColor = mono(0xFF292929), titleColor = mono(0xFFFFFFFF),
                            contentColor = mono(0xFFBDBDBD)),
                    ) else text((if (ready.isEmpty()) "Open Brink to save episodes" else savedLine).layoutString,
                        maxLines = 3, typography = Typography.BODY_MEDIUM, color = mono(0xFFBDBDBD))
                },
                bottomSlot = {
                    textEdgeButton(onClick = open("brink-saved"),
                        modifier = LayoutModifier.contentDescription("Open ${ready.size} saved episodes on watch")) { text("Open".layoutString) }
                },
            )
        }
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

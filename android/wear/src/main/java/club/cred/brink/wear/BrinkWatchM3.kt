package club.cred.brink.wear

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import club.cred.brink.BrinkSpacing
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.ScrollIndicator
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight

/*
 * Shared Material 3 Expressive building blocks for the watch, following the M3 watches guidance:
 * scrolling screens show time text (AppScaffold), a page title, a scroll indicator and an edge-hugging
 * button for the main action; list rows morph with the round screen through scroll transformations;
 * margins scale with the screen instead of fixed pixel padding.
 */

/** Small round screens start at 192 dp. Above 225 dp the guidance asks for more content, such as extra lines. */
internal object BrinkWatchScreen {
    const val LARGE_DP = 225

    @Composable
    fun large(): Boolean = LocalConfiguration.current.screenWidthDp >= LARGE_DP

    /** Percentage side margin for free text, so round edges never clip it on any size. */
    @Composable
    fun textMargin(): Dp = (LocalConfiguration.current.screenWidthDp * 0.08f).dp
}

/** Scrolling layout: transforming list, scroll indicator and an optional edge button for the screen's main action. */
@Composable
internal fun ListScreen(edgeButton: (@Composable BoxScope.() -> Unit)? = null, content: TransformingLazyColumnScope.() -> Unit) {
    val state = rememberTransformingLazyColumnState()
    val capturingScroll = LocalScrollCaptureInProgress.current
    val indicator: @Composable BoxScope.() -> Unit = { if (!capturingScroll) ScrollIndicator(state) }
    if (edgeButton != null) {
        ScreenScaffold(scrollState = state, edgeButton = edgeButton, scrollIndicator = indicator) { padding ->
            TransformingLazyColumn(state = state, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                modifier = Modifier.fillMaxWidth(), content = content)
        }
    } else {
        ScreenScaffold(scrollState = state, scrollIndicator = indicator) { padding ->
            TransformingLazyColumn(state = state, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                modifier = Modifier.fillMaxWidth(), content = content)
        }
    }
}

/**
 * Edge-hugging primary action. The small edge button holds a short label or an icon, not both,
 * so [icon] is only drawn when there is no room for words (an empty label).
 */
@Composable
internal fun WatchEdgeButton(label: String, icon: Int? = null, enabled: Boolean = true, tonal: Boolean = false, onClick: () -> Unit) {
    // A tonal edge button for secondary surfaces (the player's More) keeps the saturated accent for play/pause.
    EdgeButton(onClick = onClick, enabled = enabled,
        colors = if (tonal) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors()) {
        if (label.isBlank() && icon != null) WatchIcon(icon, Modifier.size(EdgeButtonDefaults.SmallIconSize))
        else Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Brink's fixed pastels (lavender, peach, sky, blush, butter) at the lifted tone the phone uses on dark pages, with
 * black ink. Settings surfaces use them; no wallpaper colour.
 */
internal object BrinkWatchPastels {
    private val lifted = listOf(0xFFCDC2FF, 0xFFFFC4A6, 0xFFADCBFF, 0xFFFFB8CB, 0xFFF0D98C).map { Color(it) }
    const val LAVENDER = 0
    const val PEACH = 1
    const val SKY = 2
    const val BLUSH = 3
    const val BUTTER = 4
    fun of(index: Int): Color = lifted[Math.floorMod(index, lifted.size)]
}

/** List row that morphs with scrolling. [primary] uses the filled white container for the one key action on a screen. */
@Composable
internal fun WatchCatalogRow(title: String, detail: String? = null, icon: Int? = null,
    scope: TransformingLazyColumnItemScope, enabled: Boolean = true, primary: Boolean = false,
    detailLines: Int = 1, pastel: Int? = null, onClick: () -> Unit) {
    val motion = rememberTransformationSpec()
    val transformation = with(scope) { SurfaceTransformation(motion) }
    val modifier = Modifier.fillMaxWidth().transformedHeight(scope, motion)
    val iconSlot: (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit)? = icon?.let { { WatchIcon(it) } }
    val label: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit =
        { Text(title, maxLines = if (BrinkWatchScreen.large()) 3 else 2, overflow = TextOverflow.Ellipsis) }
    val secondary: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = detail?.takeIf(String::isNotBlank)?.let {
        {
            val lines = if (BrinkWatchScreen.large()) maxOf(2, detailLines) else detailLines
            Text(it, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
    }
    if (primary) Button(onClick = onClick, enabled = enabled, transformation = transformation, modifier = modifier,
        icon = iconSlot, label = label, secondaryLabel = secondary)
    else if (pastel != null) FilledTonalButton(onClick = onClick, enabled = enabled, transformation = transformation, modifier = modifier,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = BrinkWatchPastels.of(pastel), contentColor = Color.Black,
            secondaryContentColor = Color(0xFF2B2B2B), iconColor = Color.Black),
        icon = iconSlot, label = label, secondaryLabel = secondary)
    else FilledTonalButton(onClick = onClick, enabled = enabled, transformation = transformation, modifier = modifier,
        icon = iconSlot, label = label, secondaryLabel = secondary)
}

/** Page title at the top of a scrolling screen. */
internal fun TransformingLazyColumnScope.WatchHeader(title: String, maxLines: Int = 2) {
    item {
        val motion = rememberTransformationSpec()
        ListHeader(modifier = Modifier.transformedHeight(this, motion), transformation = SurfaceTransformation(motion)) {
            Text(title, maxLines = maxLines, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

internal fun TransformingLazyColumnScope.WatchHeader(@StringRes title: Int) {
    item {
        val motion = rememberTransformationSpec()
        ListHeader(modifier = Modifier.transformedHeight(this, motion), transformation = SurfaceTransformation(motion)) {
            Text(stringResource(title), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

/** Supporting text inside a list, centred with percentage margins. */
internal fun TransformingLazyColumnScope.watchNote(text: String, key: Any? = null, emphasis: Boolean = false) {
    item(key = key) { WatchNoteText(text, emphasis) }
}

internal fun TransformingLazyColumnScope.watchNote(@StringRes text: Int, key: Any? = null) {
    item(key = key) { WatchNoteText(stringResource(text), false) }
}

/** Text rows shrink and fade into the round edge like the buttons around them, so they never sit under the time. */
@Composable
internal fun TransformingLazyColumnItemScope.WatchNoteText(text: String, emphasis: Boolean = false) {
    val motion = rememberTransformationSpec()
    Text(text, textAlign = TextAlign.Center,
        style = if (emphasis) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodySmall,
        color = if (emphasis) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (emphasis) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().transformedHeight(this, motion)
            .graphicsLayer { with(motion) { applyContentTransformation(scrollProgress) } }
            .padding(horizontal = BrinkWatchScreen.textMargin()))
}

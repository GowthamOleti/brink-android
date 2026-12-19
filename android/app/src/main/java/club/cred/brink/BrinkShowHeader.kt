@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkShowHeader(show: Show, artworkMotion: Modifier, onShowDetails: () -> Unit, followed: Boolean = false,
    extension: ArtworkExtension? = null, actions: @Composable (sideBySide: Boolean) -> Unit) {
    BrinkArtworkDetailHeader(show.artwork, show.artworkUrl, artworkDescription = show.title,
        showPlaceholder = true, sharedShowId = show.id, artworkMotion = artworkMotion, extensionImage = extension) { modifier, sideBySide ->
        BrinkShowIdentity(show, modifier, sideBySide, followed, onShowDetails, actions)
    }
}

@Composable
internal fun BrinkArtworkDetailToolbar(onBack: () -> Unit, topInset: Dp = 0.dp, scrolled: Boolean = false,
    blendTrailing: Boolean = false, transparent: Boolean = false, buttons: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {}) {
    val haptic = LocalBrinkHaptic.current
    // The cover's top colour continues full-bleed artwork up under the bar. Beside an inset cover (wide windows)
    // there is no artwork to continue, and it drew a solid band of that colour over the page.
    val height = brinkWindowSizeDp().height.dp
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val insetCover = brinkArtworkDetailCoverWidth(maxWidth, height, fontScale) != null
    val topColor = LocalBrinkCoverTop.current?.takeUnless { scrolled || insetCover } ?: MaterialTheme.colorScheme.background
    val ink = BrinkArtworkTones.ink(topColor)
    val page = MaterialTheme.colorScheme.background
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    // Beside the episode pane the bar fades with the cover, under its buttons rather than over them.
    // [transparent] floats the buttons across a split page; [buttons] = false leaves only the colour strip beneath them.
    val barBackground = if (transparent) Modifier else if (blendTrailing) Modifier.drawBehind {
        drawRect(topColor); drawRect(brinkTrailingBlendBrush(page, rtl, size.width))
    } else Modifier.background(topColor)
    TopAppBar(modifier = barBackground.padding(top = topInset),
        title = {}, windowInsets = WindowInsets(0, 0, 0, 0),
        navigationIcon = {
            if (buttons) FilledTonalIconButton(onClick = { haptic(false); onBack() }, shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.padding(start = BrinkSpacing.space200).size(48.dp)) {
                Icon(BrinkSymbols.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
            }
        }, actions = { if (buttons) actions() },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = if (blendTrailing || transparent) Color.Transparent else topColor,
            navigationIconContentColor = ink, actionIconContentColor = ink))
    }
}

/**
 * The cover's top colour continued above full-bleed artwork, under the status bar and the floating bar buttons, so
 * the artwork starts below them. It is the page's first row and scrolls away with it; beside an inset cover (wide
 * windows) there is no artwork to continue and it keeps the page colour.
 */
@Composable
internal fun BrinkArtworkTopExtension(height: Dp) {
    val screenHeight = brinkWindowSizeDp().height.dp
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val insetCover = brinkArtworkDetailCoverWidth(maxWidth, screenHeight, fontScale) != null
        val color = LocalBrinkCoverTop.current?.takeUnless { insetCover } ?: MaterialTheme.colorScheme.background
        Spacer(Modifier.fillMaxWidth().height(height).background(color))
    }
}

/** Whether the row keyed [key] (the artwork header) has scrolled out from under a floating bar [barBottomPx] tall. */
internal fun androidx.compose.foundation.lazy.LazyListState.brinkScrolledPast(key: Any, index: Int, barBottomPx: Int): Boolean {
    val row = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
    return if (row == null) firstVisibleItemIndex > index else row.offset + row.size <= barBottomPx
}

/** A long, eased fade of full-bleed artwork into the [page] over the trailing ~45% of a pane [width] px wide. */
internal fun brinkTrailingBlendBrush(page: Color, rtl: Boolean, width: Float): Brush {
    val stops = arrayOf(0f to page.copy(alpha = 0f), .55f to page.copy(alpha = 0f), .68f to page.copy(alpha = .1f),
        .8f to page.copy(alpha = .35f), .9f to page.copy(alpha = .7f), 1f to page)
    return if (rtl) Brush.horizontalGradient(*stops, startX = width, endX = 0f)
        else Brush.horizontalGradient(*stops, startX = 0f, endX = width)
}

internal fun brinkArtworkDetailCoverWidth(width: Dp, height: Dp, fontScale: Float): Dp? {
    if (width < 520.dp || fontScale >= 1.4f || (width < 600.dp && width <= height * 1.2f)) return null
    val cover = (width * .42f).coerceAtMost(if (height < 480.dp) height * .48f else 308.dp)
    // Leave a complete identity column, including the show's four connected actions.
    return cover.takeIf { width - it - BrinkSpacing.space300 * 3 >= 224.dp }
}

@Composable
internal fun BrinkArtworkDetailHeader(artwork: Int, artworkUrl: String, onArtworkClick: (() -> Unit)? = null,
    artworkDescription: String? = null, showPlaceholder: Boolean = false, wideAlignment: Alignment.Vertical = Alignment.CenterVertically,
    sharedShowId: String? = null, loadingArtwork: Boolean = false, artworkMotion: Modifier = Modifier,
    extensionImage: ArtworkExtension? = null,
    identity: @Composable (Modifier, Boolean) -> Unit) {
    val height = brinkWindowSizeDp().height.dp
    val pageColor = MaterialTheme.colorScheme.background
    val topColor = LocalBrinkCoverTop.current ?: pageColor
    val constrained = rememberBrinkDeviceProfile().constrained
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cachedPreviewUrl = if (sharedShowId != null) artworkUrl else ""
        val paneCover = brinkArtworkDetailCoverWidth(maxWidth, height, LocalDensity.current.fontScale)
        val coverWidth = paneCover ?: maxWidth
        val decodeSizePx = with(LocalDensity.current) { coverWidth.roundToPx().coerceIn(1, if (constrained) 640 else 1024) }
        val sharedCover = if (sharedShowId == null) Modifier else Modifier.brinkSharedShowArtwork(sharedShowId,
            restingCorner = if (paneCover != null) 24.dp else 0.dp, flightCorner = 12.dp)
        if (paneCover != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space200),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space300), verticalAlignment = wideAlignment) {
                if (loadingArtwork) BrinkSkeletonBlock(Modifier.size(coverWidth), MaterialTheme.shapes.extraLarge, artwork = true)
                else Cover(artwork, artworkUrl = artworkUrl, cachedPreviewUrl = cachedPreviewUrl, size = coverWidth, onClick = onArtworkClick,
                    modifier = sharedCover.width(coverWidth).aspectRatio(1f).clip(RoundedCornerShape(24.dp)).then(artworkMotion),
                    cornerRadius = 24.dp,
                    contentScale = ContentScale.Fit, decodeSizePx = decodeSizePx, showPlaceholder = showPlaceholder,
                    holdPreviousArtwork = true)
                identity(Modifier.weight(1f), true)
            }
        } else Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clipToBounds()) {
                val coverModifier = sharedCover.fillMaxSize().then(
                    if (artworkDescription == null) Modifier else Modifier.semantics { contentDescription = artworkDescription; heading() })
                if (loadingArtwork) BrinkSkeletonBlock(Modifier.matchParentSize(), RectangleShape, artwork = true)
                else Cover(artwork, artworkUrl = artworkUrl, cachedPreviewUrl = cachedPreviewUrl, modifier = coverModifier.then(artworkMotion), onClick = onArtworkClick,
                    size = coverWidth, cornerRadius = 0.dp, contentScale = ContentScale.Crop, decodeSizePx = decodeSizePx,
                    showPlaceholder = showPlaceholder, holdPreviousArtwork = true,
                    onSampledCover = extensionImage?.onCover)
                val image = extensionImage?.image
                if (image != null) BrinkArtworkStrip(image, coverWidth * .10f, fadeIntoCover = true)
                if (!loadingArtwork) Spacer(Modifier.matchParentSize().drawWithCache {
                    val fade = if (image == null) Brush.verticalGradient(*brinkCoverEdgeStops(topColor, pageColor))
                    else Brush.verticalGradient(.95f to pageColor.copy(alpha = 0f), .975f to pageColor.copy(alpha = .35f), 1f to pageColor)
                    onDrawBehind { drawRect(fade) }
                })
            }
            identity(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space300, end = BrinkSpacing.space300, top = BrinkSpacing.space200), false)
        }
    }
}

@Composable
private fun BrinkShowIdentity(show: Show, modifier: Modifier, sideBySide: Boolean, followed: Boolean, onShowDetails: () -> Unit,
    actions: @Composable (sideBySide: Boolean) -> Unit) {
    val alignment = if (sideBySide) Alignment.Start else Alignment.CenterHorizontally
    val textAlignment = if (sideBySide) TextAlign.Start else TextAlign.Center
    Column(modifier.padding(bottom = if (sideBySide) 0.dp else BrinkSpacing.space200), horizontalAlignment = alignment,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        if (sideBySide && show.publisher.isNotBlank() && !show.publisher.equals(show.title, ignoreCase = true)) {
            Text(show.publisher, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (sideBySide || show.artworkUrl.isBlank()) {
            Text(show.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = textAlignment)
        }
        actions(sideBySide)
        // iPhone: hosts under the actions; creator support once the listener follows the show.
        if (show.persons.isNotEmpty()) BrinkPersonStack(show.persons, textAlign = textAlignment)
        if (followed) BrinkSupportShowButton(show.funding)
        if (show.description.isNotBlank() || show.link.isNotBlank()) {
            Text(show.description.ifBlank { stringResource(R.string.brink_design_about_show) },
                modifier = Modifier.fillMaxWidth().clickable(
                    role = Role.Button, onClickLabel = stringResource(R.string.brink_design_open_show_details), onClick = onShowDetails,
                ).heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlignment, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val cadence = brinkShowCadenceLabel(show)
        val genres = show.genres.ifEmpty { listOfNotNull(BrinkShowGenres.label(show.category)) } + listOfNotNull(cadence)
        if (genres.isNotEmpty()) {
            Text(genres.joinToString(" · "), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = textAlignment)
        }
    }
}

@Composable
internal fun BrinkShowDetailsSheet(show: Show, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    BrinkBottomSheet(title = show.title, onDismiss = onDismiss, headerIcon = BrinkSymbols.Info) { _ ->
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            if (show.description.isNotBlank()) Text(show.description, style = MaterialTheme.typography.bodyLarge)
            BrinkShowDetailFacts(show)
            if (show.link.isNotBlank()) {
                TextButton(onClick = { feedback(BrinkHaptic.Press); openBrinkLink(context, show.link) }, shapes = ButtonDefaults.shapes()) {
                    Icon(BrinkSymbols.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(BrinkSpacing.space100))
                    Text(stringResource(R.string.brink_ui_website_b5a229))
                }
            }
        }
    }
}

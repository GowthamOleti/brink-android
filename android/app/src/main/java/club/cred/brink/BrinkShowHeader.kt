@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Language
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkShowHeader(show: Show, onShowDetails: () -> Unit, actions: @Composable () -> Unit) {
    BrinkArtworkDetailHeader(show.artwork, show.artworkUrl, artworkDescription = show.title,
        showPlaceholder = true, sharedShowId = show.id) { modifier, sideBySide ->
        BrinkShowIdentity(show, modifier, sideBySide, onShowDetails, actions)
    }
}

@Composable
internal fun BrinkArtworkDetailToolbar(onBack: () -> Unit, topInset: Dp = 0.dp, actions: @Composable RowScope.() -> Unit = {}) {
    val topColor = LocalBrinkCoverTop.current ?: MaterialTheme.colorScheme.background
    val ink = BrinkArtworkTones.ink(topColor)
    val haptic = LocalBrinkHaptic.current
    TopAppBar(modifier = Modifier.background(topColor).padding(top = topInset),
        title = {}, windowInsets = WindowInsets(0, 0, 0, 0),
        navigationIcon = {
            FilledTonalIconButton(onClick = { haptic(false); onBack() }, shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.padding(start = BrinkSpacing.large).size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
            }
        }, actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = topColor,
            navigationIconContentColor = ink, actionIconContentColor = ink))
}

internal fun brinkArtworkDetailCoverWidth(width: Dp, height: Dp, fontScale: Float): Dp? {
    if (fontScale >= 1.4f || (width < 600.dp && width <= height * 1.2f)) return null
    val cover = (width * .42f).coerceAtMost(308.dp)
    // Leave a complete identity column, including the show's four connected actions.
    return cover.takeIf { width - it - BrinkSpacing.gutter * 3 >= 224.dp }
}

@Composable
internal fun BrinkArtworkDetailHeader(artwork: Int, artworkUrl: String, onArtworkClick: (() -> Unit)? = null,
    artworkDescription: String? = null, showPlaceholder: Boolean = false, wideAlignment: Alignment.Vertical = Alignment.CenterVertically,
    sharedShowId: String? = null, loadingArtwork: Boolean = false, identity: @Composable (Modifier, Boolean) -> Unit) {
    val height = LocalConfiguration.current.screenHeightDp.dp
    val pageColor = MaterialTheme.colorScheme.background
    val topColor = LocalBrinkCoverTop.current ?: pageColor
    val constrained = rememberBrinkDeviceProfile().constrained
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val paneCover = brinkArtworkDetailCoverWidth(maxWidth, height, LocalDensity.current.fontScale)
        val coverWidth = paneCover ?: maxWidth
        val decodeSizePx = if (constrained) with(LocalDensity.current) { coverWidth.roundToPx().coerceIn(1, 640) } else null
        val sharedCover = if (sharedShowId == null) Modifier else Modifier.brinkSharedShowArtwork(sharedShowId,
            restingCorner = if (paneCover != null) 24.dp else 0.dp, flightCorner = 12.dp)
        if (paneCover != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.gutter, vertical = BrinkSpacing.large),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.gutter), verticalAlignment = wideAlignment) {
                if (loadingArtwork) BrinkSkeletonBlock(Modifier.size(coverWidth), MaterialTheme.shapes.extraLarge, artwork = true)
                else Cover(artwork, artworkUrl = artworkUrl, size = coverWidth, onClick = onArtworkClick,
                    modifier = sharedCover.width(coverWidth).aspectRatio(1f), cornerRadius = 24.dp,
                    contentScale = ContentScale.Fit, decodeSizePx = decodeSizePx, showPlaceholder = showPlaceholder,
                    holdPreviousArtwork = true)
                identity(Modifier.weight(1f), true)
            }
        } else Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                val coverModifier = sharedCover.fillMaxSize().then(
                    if (artworkDescription == null) Modifier else Modifier.semantics { contentDescription = artworkDescription; heading() })
                if (loadingArtwork) BrinkSkeletonBlock(Modifier.matchParentSize(), RectangleShape, artwork = true)
                else Cover(artwork, artworkUrl = artworkUrl, modifier = coverModifier, onClick = onArtworkClick,
                    size = coverWidth, cornerRadius = 0.dp, contentScale = ContentScale.Crop, decodeSizePx = decodeSizePx,
                    showPlaceholder = showPlaceholder, holdPreviousArtwork = true)
                if (!loadingArtwork) Spacer(Modifier.matchParentSize().drawWithCache {
                    val fade = Brush.verticalGradient(
                        0f to topColor, .025f to topColor.copy(alpha = .35f), .05f to topColor.copy(alpha = 0f),
                        .95f to pageColor.copy(alpha = 0f), .975f to pageColor.copy(alpha = .35f), 1f to pageColor,
                    )
                    onDrawBehind { drawRect(fade) }
                })
            }
            identity(Modifier.fillMaxWidth().padding(start = BrinkSpacing.gutter, end = BrinkSpacing.gutter, top = BrinkSpacing.large), false)
        }
    }
}

@Composable
private fun BrinkShowIdentity(show: Show, modifier: Modifier, sideBySide: Boolean, onShowDetails: () -> Unit,
    actions: @Composable () -> Unit) {
    val alignment = if (sideBySide) Alignment.Start else Alignment.CenterHorizontally
    val textAlignment = if (sideBySide) TextAlign.Start else TextAlign.Center
    Column(modifier.padding(bottom = if (sideBySide) 0.dp else BrinkSpacing.large), horizontalAlignment = alignment,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        if (sideBySide && show.publisher.isNotBlank() && !show.publisher.equals(show.title, ignoreCase = true)) {
            Text(show.publisher, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (sideBySide || show.artworkUrl.isBlank()) {
            Text(show.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = textAlignment)
        }
        actions()
        if (show.description.isNotBlank() || show.link.isNotBlank()) {
            Text(show.description.ifBlank { stringResource(R.string.brink_design_about_show) },
                modifier = Modifier.fillMaxWidth().clickable(
                    role = Role.Button, onClickLabel = stringResource(R.string.brink_design_open_show_details), onClick = onShowDetails,
                ).heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlignment, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val genres = show.genres.ifEmpty { listOfNotNull(BrinkShowGenres.label(show.category)) }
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
    BrinkBottomSheet(title = show.title, onDismiss = onDismiss) { _ ->
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
            if (show.description.isNotBlank()) Text(show.description, style = MaterialTheme.typography.bodyLarge)
            if (show.link.isNotBlank()) {
                TextButton(onClick = { feedback(BrinkHaptic.Press); openBrinkLink(context, show.link) }) {
                    Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(BrinkSpacing.medium))
                    Text(stringResource(R.string.brink_ui_website_b5a229))
                }
            }
        }
    }
}

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Enough tint for status-bar ink over a bright cover, little enough to read as edge-to-edge. */
private const val EDGE_TO_EDGE_TINT = .62f

/** A short fade over the scrolling content keeps the status icons readable. */
internal fun Modifier.brinkPageTopFade(inset: Dp, edgeToEdge: Boolean = false, color: () -> Color): Modifier =
    if (inset <= 0.dp) this else drawWithCache {
    // Edge-to-edge pages let the feed show through the status bar: a soft tint behind the clock and
    // icons that clears by the bar's bottom edge, instead of an opaque band reaching below it.
    val fadeStart = if (edgeToEdge) 0f else (inset - BrinkSpacing.small).coerceAtLeast(0.dp).toPx()
    val fadeEnd = if (edgeToEdge) inset.toPx() else inset.toPx() + BrinkSpacing.large.toPx()
    val background = color()
    val tint = lerp(background, BrinkArtworkTones.ink(background), .045f)
    val brush = Brush.verticalGradient(
        listOf(if (edgeToEdge) tint.copy(alpha = EDGE_TO_EDGE_TINT) else tint, tint.copy(alpha = 0f)), startY = fadeStart, endY = fadeEnd,
    )
    val band = Size(size.width, fadeEnd.coerceAtMost(size.height))
    onDrawWithContent {
        drawContent()
        drawRect(brush, size = band)
    }
}

@Composable
internal fun BrinkPageHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onProfile: (() -> Unit)? = null,
    inlineActionsMinWidth: Dp = 0.dp,
    actions: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val hasControls = actions != null || onProfile != null
        val minInlineWidth = maxOf(inlineActionsMinWidth, if (actions != null) 280.dp else 248.dp)
        val stackActions = hasControls && (maxWidth < minInlineWidth || LocalDensity.current.fontScale >= 1.4f)
        val titleContent: @Composable (Modifier) -> Unit = { titleModifier ->
            Text(title, titleModifier.semantics { heading() }, style = MaterialTheme.typography.headlineLargeEmphasized)
        }
        val controls: @Composable () -> Unit = {
            actions?.invoke()
            if (onProfile != null) {
                FilledTonalIconButton(onClick = onProfile, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Person, stringResource(R.string.brink_ui_profile_d696a3))
                }
            }
        }
        if (stackActions) {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
                    onBack?.let { BrinkPageBack(it) }
                    titleContent(Modifier.weight(1f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) { controls() }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
                onBack?.let { BrinkPageBack(it) }
                titleContent(Modifier.weight(1f))
                if (hasControls) Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
                    verticalAlignment = Alignment.CenterVertically) { controls() }
            }
        }
    }
}

@Composable
internal fun BrinkDetailTopBar(title: String, onBack: () -> Unit, edgePadding: Dp = 12.dp,
    actions: @Composable RowScope.() -> Unit = {}) {
    CenterAlignedTopAppBar(
        title = {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        windowInsets = WindowInsets(0, 0, 0, 0),
        navigationIcon = { Row(Modifier.padding(start = edgePadding)) { BrinkPageBack(onBack) } },
        actions = { Row(Modifier.padding(end = edgePadding), content = actions) },
    )
}

@Composable
private fun BrinkPageBack(onBack: () -> Unit) {
    FilledTonalIconButton(onClick = onBack, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
    }
}

@Composable
internal fun BrinkPageSearchField(query: String, placeholder: String, onQuery: (String) -> Unit) {
    TextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        leadingIcon = { Icon(Icons.Default.Search, null) },
        placeholder = { Text(placeholder) },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Clear, stringResource(R.string.brink_ui_clear_search_3b7ea5)) }
        }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

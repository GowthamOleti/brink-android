@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Enough tint for status-bar ink over a bright cover, little enough to read as edge-to-edge. */
private const val EDGE_TO_EDGE_TINT = .62f
/** The page colour behind the status bar on other pages: light enough to show content passing under it. */
private const val TOP_FADE_ALPHA = .8f

/** A short fade over the scrolling content keeps the status icons readable. */
internal fun Modifier.brinkPageTopFade(inset: Dp, edgeToEdge: Boolean = false, color: () -> Color): Modifier =
    if (inset <= 0.dp) this else drawWithCache {
    // Keep the tint behind the status icons and clear it before the page title and actions.
    val fadeEnd = inset.toPx()
    val fadeStart = if (edgeToEdge) 0f else fadeEnd * .5f
    // The page colour only (white on light pages), with no grey cast toward the ink, and translucent at the top.
    val tint = color()
    val brush = Brush.verticalGradient(
        listOf(tint.copy(alpha = if (edgeToEdge) EDGE_TO_EDGE_TINT else TOP_FADE_ALPHA), tint.copy(alpha = 0f)), startY = fadeStart, endY = fadeEnd,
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
    groupActions: List<BrinkIconAction> = emptyList(),
    groupMenu: @Composable () -> Unit = {},
    eyebrow: String? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val hasControls = actions != null || onProfile != null || groupActions.isNotEmpty()
        val minInlineWidth = maxOf(inlineActionsMinWidth, if (actions != null || groupActions.isNotEmpty()) 280.dp else 248.dp)
        val profileLabel = stringResource(R.string.brink_ui_profile_d696a3)
        val stackActions = hasControls && (maxWidth < minInlineWidth || LocalDensity.current.fontScale >= 1.4f)
        val headline = if (LocalDensity.current.fontScale < 1.4f) MaterialTheme.typography.brinkEditorialMasthead
            else MaterialTheme.typography.headlineMediumEmphasized
        val titleStyle = headline.copy(fontWeight = maxOf(FontWeight.SemiBold, headline.fontWeight ?: FontWeight.Normal))
        val locale = LocalConfiguration.current.locales[0]
        val titleContent: @Composable (Modifier) -> Unit = { titleModifier ->
            Column(titleModifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                if (!eyebrow.isNullOrBlank()) {
                    Text(
                        eyebrow.uppercase(locale),
                        style = MaterialTheme.typography.brinkEditorialEyebrow,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(title, Modifier.semantics { heading() }, style = titleStyle)
            }
        }
        val controlColor = brinkHeaderControlColor()
        val controls: @Composable () -> Unit = {
            actions?.invoke()
            if (groupActions.isNotEmpty()) {
                // Page actions and Profile read as one connected Expressive group.
                val grouped = if (onProfile == null) groupActions
                    else groupActions + BrinkIconAction(BrinkSymbols.Person, profileLabel, onClick = onProfile)
                BrinkIconActionGroup(grouped, menuAnchor = groupActions.lastIndex, containerColor = controlColor, lastMenu = groupMenu)
            } else if (onProfile != null) {
                BrinkProfileButton(onProfile)
            }
        }
        if (stackActions) {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
                    onBack?.let { BrinkPageBack(it) }
                    titleContent(Modifier.weight(1f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) { controls() }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
                onBack?.let { BrinkPageBack(it) }
                titleContent(Modifier.weight(1f))
                if (hasControls) Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                    verticalAlignment = Alignment.CenterVertically) { controls() }
            }
        }
    }
}

/** Light pages and pale Inbox backdrops washed out the shared tonal grey; chrome controls take a firmer one there. */
private val LIGHT_CHROME_CONTROL = Color(0xFFD9D9D9)

/** Tonal fill for app chrome controls: header More/Profile and the selected navigation tab. */
internal fun brinkChromeControlColor(colors: ColorScheme): Color =
    if (colors.background.luminance() > .5f) LIGHT_CHROME_CONTROL else colors.secondaryContainer

@Composable
private fun brinkHeaderControlColor(): Color = brinkChromeControlColor(MaterialTheme.colorScheme)

@Composable
internal fun BrinkDetailTopBar(title: String, onBack: () -> Unit, edgePadding: Dp = BrinkSpacing.space150,
    floating: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    CenterAlignedTopAppBar(
        // A floating bar draws no container: the page scrolls beneath it with a progressive blur behind the buttons.
        colors = if (floating) TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent) else TopAppBarDefaults.topAppBarColors(),
        title = {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        windowInsets = WindowInsets(0, 0, 0, 0),
        navigationIcon = { Row(Modifier.padding(start = edgePadding)) { BrinkPageBack(onBack) } },
        actions = { Row(Modifier.padding(end = edgePadding), content = actions) },
    )
}

/**
 * A pushed page with an M3E flexible top bar. The title starts large and collapses into the bar as the list scrolls,
 * so Back and the page actions stay reachable instead of scrolling away with the first list item.
 *
 * The bar owns the status-bar inset: [content] sees a zero [LocalBrinkPageTopInset] and gets a [Modifier] that
 * carries the bar's nested scroll connection, which it must apply to its scrolling container.
 * With [showBar] false (a selection bar replacing the header, say) the content keeps the page's top inset.
 */
@Composable
internal fun BrinkPushedPage(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    showBar: Boolean = true,
    actions: (@Composable () -> Unit)? = null,
    pinTopInset: Boolean = false,
    subtitle: String? = null,
    large: Boolean = false,
    content: @Composable (Modifier) -> Unit,
) {
    if (!showBar) {
        Column(modifier.fillMaxSize()) { content(Modifier.weight(1f)) }
        return
    }
    val topInset = LocalBrinkPageTopInset.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val background = MaterialTheme.colorScheme.background
    val barModifier = if (pinTopInset) Modifier.padding(top = topInset) else Modifier
    val barTitle: @Composable () -> Unit = {
        Text(title, Modifier.semantics { heading() }, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val barSubtitle: (@Composable () -> Unit)? = subtitle?.let {
        { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    val barNav: @Composable () -> Unit = {
        onBack?.let { Row(Modifier.padding(start = BrinkSpacing.space50)) { BrinkPageBack(it) } }
    }
    val barActions: @Composable RowScope.() -> Unit = {
        if (actions != null) Row(Modifier.padding(end = BrinkSpacing.space100),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
            verticalAlignment = Alignment.CenterVertically) { actions() }
    }
    val barInsets = WindowInsets(top = if (pinTopInset) 0.dp else topInset)
    // Monochrome chrome: the bar stays the page colour when collapsed, so the status-bar fade still matches it.
    val barColors = TopAppBarDefaults.topAppBarColors(containerColor = background, scrolledContainerColor = background)
    Column(modifier.fillMaxSize()) {
        if (large) {
            LargeFlexibleTopAppBar(
                modifier = barModifier,
                title = barTitle,
                subtitle = barSubtitle,
                navigationIcon = barNav,
                actions = barActions,
                windowInsets = barInsets,
                colors = barColors,
                scrollBehavior = scroll,
            )
        } else {
            MediumFlexibleTopAppBar(
                // Keep the page controls out of the system bar independently of the collapsing layout.
                modifier = barModifier,
                title = barTitle,
                subtitle = barSubtitle,
                navigationIcon = barNav,
                actions = barActions,
                windowInsets = barInsets,
                colors = barColors,
                scrollBehavior = scroll,
            )
        }
        CompositionLocalProvider(LocalBrinkPageTopInset provides 0.dp) {
            content(Modifier.weight(1f).nestedScroll(scroll.nestedScrollConnection))
        }
    }
}

@Composable
internal fun BrinkPageBack(onBack: () -> Unit) {
    FilledTonalIconButton(onClick = onBack, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
        Icon(BrinkSymbols.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
    }
}

@Composable
internal fun BrinkPageSearchField(query: String, placeholder: String, modifier: Modifier = Modifier, onQuery: (String) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val target = if (focused) 16.dp else 28.dp
    val corner = if (rememberBrinkDeviceProfile().decorativeEffects)
        animateDpAsState(target, MaterialTheme.motionScheme.fastSpatialSpec(), label = "Search focus").value else target
    TextField(
        value = query,
        interactionSource = interaction,
        onValueChange = onQuery,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(corner),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        leadingIcon = { Icon(BrinkSymbols.Search, null) },
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { onQuery("") }, shapes = IconButtonDefaults.shapes()) { Icon(BrinkSymbols.Clear, stringResource(R.string.brink_ui_clear_search_3b7ea5)) }
        }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
internal fun BrinkProfileButton(onProfile: () -> Unit) {
    FilledTonalIconButton(onClick = onProfile, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = brinkHeaderControlColor(),
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
        Icon(BrinkSymbols.Person, stringResource(R.string.brink_ui_profile_d696a3))
    }
}

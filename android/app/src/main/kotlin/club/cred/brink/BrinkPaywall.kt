@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

internal val brinkPlayPaywall: BrinkPaywallContent? = if (BrinkClosedBeta.enabled) {
    { _, onClose, _ -> BrinkClosedBetaPlusScreen(onClose) }
} else {
    { feature, onClose, openAppleAccess -> BrinkPaywall(feature, onClose, openAppleAccess) }
}

/** Brink+ features lock only in builds that can sell it, or when `-Pbrink.previewPlusLocks=true` previews the locks. */
internal val brinkPlusLocksFeatures: Boolean =
    BuildConfig.PLAY_BILLING_PUBLIC_KEY.isNotEmpty() || BuildConfig.PLUS_PREVIEW_LOCKS

/**
 * Keeps app-wide Brink+ access current while the app is open: Play ownership on every resume (it notices expiry,
 * refunds and pauses) and iPhone access once per launch. Both report into [BrinkPlusAccess].
 */
internal val brinkPlusAccessMonitor: (@Composable () -> Unit)? = if (!brinkPlusLocksFeatures) null else { {
    val billing: BrinkPlayBillingViewModel = viewModel()
    val apple: BrinkAppleAccessViewModel = viewModel()
    LaunchedEffect(Unit) { apple.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { billing.refresh() }
} }

/** Optional preview. This screen never creates a billing ViewModel or locks a feature. */
@Composable
private fun BrinkClosedBetaPlusScreen(onClose: () -> Unit) {
    val (hero, ink) = brinkPastelPair(1)
    val rows = listOf(
        Triple(R.string.brink_plus_feature_transcripts, R.string.brink_beta_transcripts, 0),
        Triple(R.string.brink_plus_feature_smart_playlists, R.string.brink_beta_smart_playlists, 2),
        Triple(R.string.brink_plus_feature_effects, R.string.brink_beta_audio, 4)
    )
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Button(onClick = onClose, modifier = Modifier
                    .navigationBarsPadding().padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space200)
                    .heightIn(min = 52.dp).fillMaxWidth()) {
                    Text(stringResource(R.string.brink_beta_continue))
                }
            }
        }
    ) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())
                .padding(horizontal = BrinkSpacing.space300),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, stringResource(android.R.string.cancel)) }
            }
            Surface(shape = RoundedCornerShape(32.dp), color = hero, contentColor = ink, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    Icon(BrinkSymbols.GraphicEq, null, Modifier.size(40.dp))
                    Text(stringResource(R.string.brink_beta_included), style = MaterialTheme.typography.labelLarge)
                    Text(stringResource(R.string.brink_plus), style = MaterialTheme.typography.displayMedium,
                        modifier = Modifier.semantics { heading() })
                    Text(stringResource(R.string.brink_beta_window), style = MaterialTheme.typography.bodyLarge)
                }
            }
            rows.forEach { (title, detail, accent) ->
                val (badge, badgeInk) = brinkPastelPair(accent)
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().padding(BrinkSpacing.space200),
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
                        verticalAlignment = Alignment.CenterVertically) {
                        Surface(Modifier.size(36.dp), shape = RoundedCornerShape(11.dp), color = badge, contentColor = badgeInk) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }
                        }
                        Column {
                            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Text(stringResource(R.string.brink_beta_no_checkout), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = BrinkSpacing.space100))
        }
    }
}

@Composable
private fun BrinkPaywall(feature: BrinkPlusFeature?, onClose: () -> Unit, openAppleAccess: () -> Unit) {
    val billing: BrinkPlayBillingViewModel = viewModel()
    val play by billing.state.collectAsStateWithLifecycle()
    val apple: BrinkAppleAccessViewModel = viewModel()
    val appleAccess by apple.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current as? ComponentActivity
    val context = LocalContext.current
    val insets = WindowInsets(0, 0, 0, 0)
    val active = play.active || appleAccess.active == true
    var preferred by rememberSaveable { mutableStateOf(BrinkPlusPlan.Yearly) }
    val selected = preferred.takeIf { it in play.prices } ?: play.prices.keys.firstOrNull()
    val price = play.prices[selected]
    val feedback = LocalBrinkFeedback.current
    val showPlans = !active && !play.pending && !play.suspended
    var visible by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { visible = false } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        billing.refresh()
        apple.refresh()
    }

    val checkout: @Composable () -> Unit = {
        if (showPlans && selected != null && price != null && activity != null) {
            BrinkPaywallCheckout(
                disclosure = stringResource(selected.disclosure, price),
                busy = play.checkout,
                enabled = play.canPurchase && appleAccess.allowsPlayPurchase,
                onClick = {
                    feedback(BrinkHaptic.Press)
                    billing.purchase(activity, selected) { visible && apple.state.value.allowsPlayPurchase }
                }
            )
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current)) {
        // Leave the entire screen scrollable when the sticky checkout would crowd out the plans.
        val stickyCheckout = maxHeight >= 480.dp && LocalDensity.current.fontScale < 1.6f
        Scaffold(
            contentWindowInsets = insets,
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = { if (stickyCheckout) Surface(color = MaterialTheme.colorScheme.background) { checkout() } },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(bottom = padding.calculateBottomPadding() + BrinkSpacing.space200)
                    .padding(horizontal = BrinkSpacing.space200)
                    .wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
            ) {
                FilledTonalIconButton(
                    onClick = { visible = false; onClose() },
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.align(Alignment.End).size(48.dp),
                ) {
                    Icon(Icons.Default.Close, stringResource(R.string.brink_plus_close))
                }
                BrinkPaywallHero(active, feature)
                if (showPlans) {
                    BrinkPaywallPlans(play.prices, selected, play.refreshing || play.checkout) {
                        feedback(BrinkHaptic.Selection)
                        preferred = it
                    }
                }
                val status = when {
                    active -> (play.message.takeIf { play.active } ?: R.string.brink_plus_active)
                    play.pending -> R.string.brink_plus_pending
                    play.suspended -> R.string.brink_plus_suspended
                    !play.configured -> R.string.brink_plus_not_configured
                    play.refreshing -> R.string.brink_plus_loading
                    appleAccess.signedIn && appleAccess.active == null && !appleAccess.busy ->
                        appleAccess.message ?: R.string.brink_plus_check_failed
                    play.message != null -> play.message
                    play.prices.isEmpty() -> R.string.brink_plus_no_plans
                    else -> null
                }
                if (status != null) {
                    Row(
                        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (play.refreshing && !active) {
                            BrinkControlLoadingIndicator(MaterialTheme.colorScheme.onSurfaceVariant, size = 22.dp)
                        }
                        Text(stringResource(status), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (!stickyCheckout) checkout()
                BrinkPaywallActions(
                    play = play,
                    openAppleAccess = if (BuildConfig.APPLE_SIGN_IN_ENABLED || appleAccess.signedIn) {
                        { visible = false; openAppleAccess() }
                    } else null,
                    restore = { billing.refresh(restore = true); apple.refresh() },
                    manage = {
                        val packageName = context.packageName
                        openBrinkLink(context, "https://play.google.com/store/account/subscriptions?sku=$BRINK_PLUS_SUBSCRIPTION&package=$packageName")
                    },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    TextButton(onClick = { openBrinkLink(context, "https://www.gowthamoleti.com/brink/privacy") }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_ui_privacy_policy_ba445c))
                    }
                    TextButton(onClick = { openBrinkLink(context, "https://play.google.com/about/play-terms/") }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_plus_play_terms))
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkPaywallCheckout(disclosure: String, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)
            .wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 520.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
    ) {
        Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp), enabled = enabled,
            shapes = ButtonDefaults.shapes()) {
            Text(stringResource(if (busy) R.string.brink_plus_opening_checkout else R.string.brink_plus_continue),
                style = MaterialTheme.typography.titleSmallEmphasized)
        }
        Text(disclosure, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
    }
}

@Composable
private fun BrinkPaywallHero(active: Boolean, feature: BrinkPlusFeature?) {
    val (peach, ink) = brinkPastelPair(1)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = peach,
        contentColor = ink,
        shape = RoundedCornerShape(32.dp),
    ) {
        Column(Modifier.padding(BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            BrinkAppMark(72.dp)
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
                Text(stringResource(R.string.brink_plus), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.displayMediumEmphasized)
                Text(stringResource(when {
                        active -> R.string.brink_plus_thanks
                        feature != null -> feature.title
                        else -> R.string.brink_plus_headline
                    }), style = MaterialTheme.typography.headlineSmallEmphasized)
                if (!active) {
                    Text(stringResource(R.string.brink_plus_description), style = MaterialTheme.typography.bodyLarge)
                    BrinkPaywallBenefits()
                }
            }
        }
    }
}

@Composable
private fun BrinkPaywallBenefits() {
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
        for (benefit in listOf(R.string.brink_plus_benefit_stats, R.string.brink_plus_benefit_library,
            R.string.brink_plus_benefit_listening, R.string.brink_plus_benefit_icons)) {
            Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(stringResource(benefit), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun BrinkPaywallPlans(
    prices: Map<BrinkPlusPlan, String>,
    selected: BrinkPlusPlan?,
    busy: Boolean,
    onSelect: (BrinkPlusPlan) -> Unit,
) {
    val neutral = MaterialTheme.colorScheme.surfaceContainerHigh
    val (selectedColor, selectedInk) = brinkPastelPair(0)
    val horizontal = LocalDensity.current.fontScale < 1.35f
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space125)) {
        Text(stringResource(R.string.brink_plus_choose_plan), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMediumEmphasized)
        BrinkSegmentedColumn(neutral, Modifier.fillMaxWidth().selectableGroup()) {
            val plans = if (prices.isEmpty()) BrinkPlusPlan.entries else BrinkPlusPlan.entries.filter { it in prices }
            plans.forEach { plan ->
                val checked = plan == selected
                val price = prices[plan]
                val ink = if (checked) selectedInk else MaterialTheme.colorScheme.onSurface
                Row(
                    Modifier.fillMaxWidth().background(if (checked) selectedColor else neutral)
                        .selectable(checked, enabled = !busy && price != null, role = Role.RadioButton, onClick = { onSelect(plan) })
                        .padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150),
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = checked, onClick = null, enabled = price != null,
                        colors = RadioButtonDefaults.colors(selectedColor = selectedInk, unselectedColor = ink))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                        Text(stringResource(plan.label), style = MaterialTheme.typography.titleMediumEmphasized, color = ink)
                        Text(stringResource(plan.cadence), style = MaterialTheme.typography.bodyMedium, color = ink)
                        if (!horizontal && price != null) {
                            Text(price, style = MaterialTheme.typography.titleSmallEmphasized, color = ink)
                        }
                    }
                    if (horizontal && price != null) {
                        Text(price, style = MaterialTheme.typography.titleSmallEmphasized, color = ink)
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkPaywallActions(
    play: BrinkPlayBillingState,
    openAppleAccess: (() -> Unit)?,
    restore: () -> Unit,
    manage: () -> Unit,
) {
    val largeType = LocalDensity.current.fontScale >= 1.35f
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        val secondary = if (play.hasSubscription) manage else openAppleAccess
        if (play.configured && !largeType && secondary != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                FilledTonalButton(
                    onClick = restore, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    enabled = !play.refreshing && !play.checkout,
                    shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape),
                ) { Text(stringResource(R.string.brink_plus_restore)) }
                FilledTonalButton(
                    onClick = secondary,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                ) { Text(stringResource(if (play.hasSubscription) R.string.brink_plus_manage else R.string.brink_plus_apple_restore)) }
            }
        } else if (play.configured) {
            FilledTonalButton(onClick = restore, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = !play.refreshing && !play.checkout, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_plus_restore))
            }
            if (play.hasSubscription) {
                FilledTonalButton(onClick = manage, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_plus_manage)) }
            }
        }
        if (openAppleAccess != null && (!play.configured || largeType || play.hasSubscription)) {
            TextButton(onClick = openAppleAccess, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_plus_apple_restore))
            }
        }
    }
}

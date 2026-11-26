@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.*
import androidx.compose.animation.core.snap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlin.math.roundToInt

/** Material spatial spring for page movement; system animation scale is honoured by Compose. */
@Composable
internal fun BrinkPageTransition(route: String, modifier: Modifier = Modifier, content: @Composable (String) -> Unit) {
    val savedPages = rememberSaveableStateHolder()
    val navigation = rememberSaveable(saver = listSaver<BrinkNavDirectionPolicy, String>(
        save = { it.snapshot() }, restore = { BrinkNavDirectionPolicy.restore(it) })) { BrinkNavDirectionPolicy(route) }
    // Capture direction with the destination. Interrupted transitions must not reinterpret an
    // outgoing page using a later navigation event or the current depth alone.
    val destination = remember(route) { BrinkNavDestination(route, navigation.navigate(route)) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val recentPages = remember { ArrayDeque<String>() }
    LaunchedEffect(route) {
        recentPages.remove(route); recentPages.addLast(route)
        while (recentPages.size > 16) savedPages.removeState(recentPages.removeFirst())
    }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    AnimatedContent(targetState = destination, modifier = modifier, contentKey = { it.route },
        transitionSpec = {
            val direction = targetState.direction.physicalSign(rtl)
            val showTransition = initialState.route.startsWith("show:") || targetState.route.startsWith("show:")
            val enter = if (showTransition) slideInHorizontally(spatial) { (it * .20f * direction).roundToInt() } + fadeIn(effects)
                else slideInHorizontally(spatial) { it * direction }
            val exit = if (showTransition) slideOutHorizontally(spatial) { (-it * .12f * direction).roundToInt() } + fadeOut(effects)
                else slideOutHorizontally(spatial) { -it * direction }
            (enter togetherWith exit)
                .using(SizeTransform(clip = true, sizeAnimationSpec = { _, _ -> snap() }))
        }, label = "Page navigation") { page ->
        val destination = page.route
        // Search reopens from its query; other pages retain filters and scroll position.
        if (destination == "tab:3") content(destination)
        else savedPages.SaveableStateProvider(destination) { content(destination) }
    }
}

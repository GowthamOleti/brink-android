@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset

/** Material spatial spring for page movement; system animation scale is honoured by Compose. */
@Composable
internal fun BrinkPageTransition(route: String, modifier: Modifier = Modifier, content: @Composable (String) -> Unit) {
    val savedPages = rememberSaveableStateHolder()
    val recentPages = remember { ArrayDeque<String>() }
    LaunchedEffect(route) {
        recentPages.remove(route); recentPages.addLast(route)
        while (recentPages.size > 16) savedPages.removeState(recentPages.removeFirst())
    }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    AnimatedContent(targetState = route, modifier = modifier,
        transitionSpec = {
            val direction = if (destinationDepth(targetState) < destinationDepth(initialState)) -1 else 1
            (slideInHorizontally(animationSpec = spatial) { it * direction } togetherWith
                slideOutHorizontally(animationSpec = spatial) { -it * direction }).using(SizeTransform(clip = true))
        }, label = "Page navigation") { destination ->
        // Search always enters its input directly; other pages retain filters and scroll position.
        if (destination == "tab:3") content(destination)
        else savedPages.SaveableStateProvider(destination) { content(destination) }
    }
}

private fun destinationDepth(route: String): Int = when {
    route.startsWith("tab:") -> 0
    route.startsWith("collection:") || route == "profile" -> 1
    route.startsWith("show:") || route == "settings" -> 2
    else -> 3
}

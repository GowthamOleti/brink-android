@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.absoluteValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private class WelcomeCover(
    @param:DrawableRes val resource: Int,
    val title: String,
    val shape: RoundedPolygon,
    val dominant: Color,
    val inset: Float = 1f,
) {
    val backdrop = lerp(Color.White, dominant, .25f)
}

// Dominant swatches sampled from these bundled covers so sign-in has no palette or network work.
private val welcomeCovers = listOf(
    WelcomeCover(R.drawable.brink_welcome_lenny, "Lenny’s Podcast", MaterialShapes.Arch, Color(0xFFFCD3B6), inset = .82f),
    WelcomeCover(R.drawable.brink_welcome_vergecast, "The Vergecast", MaterialShapes.Cookie4Sided, Color(0xFF5200FD)),
    WelcomeCover(R.drawable.brink_welcome_radiolab, "Radiolab", MaterialShapes.Cookie6Sided, Color(0xFFFE3502)),
)

@Composable
internal fun rememberBrinkWelcomePager(): PagerState = rememberPagerState { welcomeCovers.size }

@Composable
internal fun rememberBrinkWelcomeMotion(enabled: Boolean): Boolean {
    var motionEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        val scale = coroutineContext[MotionDurationScale]
        snapshotFlow { (scale?.scaleFactor ?: 1f) > 0f }.collect { motionEnabled = it }
    }
    return enabled && motionEnabled
}

/** Read during drawing so the swipe blends the canvas without recomposing the sign-in controls. */
internal fun brinkWelcomeBackdrop(pager: PagerState, interpolate: Boolean = false): Color {
    if (!interpolate) return welcomeCovers[pager.settledPage].backdrop
    val page = pager.currentPage
    val offset = pager.currentPageOffsetFraction
    val adjacent = (page + if (offset < 0f) -1 else 1).coerceIn(welcomeCovers.indices)
    return lerp(welcomeCovers[page].backdrop, welcomeCovers[adjacent].backdrop, offset.absoluteValue)
}

@Composable
internal fun BrinkWelcomeCarousel(pager: PagerState, maxCoverSize: Dp, animate: Boolean, autoAdvance: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dragging by pager.interactionSource.collectIsDraggedAsState()
    val motion = MaterialTheme.motionScheme
    val autoAdvanceSpring = motion.slowSpatialSpec<Float>()
    LaunchedEffect(pager, lifecycle, animate, autoAdvance, dragging, autoAdvanceSpring) {
        if (!animate || !autoAdvance || dragging) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var direction = 1
            while (isActive) {
                delay(3_800)
                if (pager.isScrollInProgress) continue
                val page = pager.settledPage
                if (page == 0) direction = 1
                if (page == welcomeCovers.lastIndex) direction = -1
                launch {
                    pager.animateScrollToPage(page + direction, animationSpec = autoAdvanceSpring)
                }.join()
            }
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val tileSize = (maxWidth * .70f).coerceAtMost(maxCoverSize)
            HorizontalPager(
                state = pager,
                flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = motion.defaultSpatialSpec()),
                contentPadding = PaddingValues(horizontal = (maxWidth - tileSize) / 2, vertical = 8.dp),
                pageSize = PageSize.Fixed(tileSize),
                pageSpacing = 12.dp,
                verticalAlignment = Alignment.CenterVertically,
            ) { page ->
                val cover = welcomeCovers[page]
                val outline = cover.shape.toShape()
                Box(
                    Modifier.size(tileSize).graphicsLayer {
                        val offset = if (animate) pager.getOffsetDistanceInPages(page).coerceIn(-1f, 1f) else 0f
                        val distance = offset.absoluteValue
                        scaleX = 1f - distance * .22f
                        scaleY = scaleX
                        rotationZ = offset * 8f
                        shape = outline
                        clip = true
                    }.background(cover.dominant),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(painterResource(cover.resource), contentDescription = cover.title,
                        modifier = Modifier.fillMaxSize(cover.inset), contentScale = ContentScale.Crop)
                }
            }
        }
        val ink = MaterialTheme.colorScheme.onBackground
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            welcomeCovers.indices.forEach { page ->
                val active = pager.currentPage == page
                Box(Modifier.size(width = if (active) 20.dp else 6.dp, height = 6.dp)
                    .background(ink.copy(alpha = if (active) .86f else .23f), CircleShape))
            }
        }
    }
}

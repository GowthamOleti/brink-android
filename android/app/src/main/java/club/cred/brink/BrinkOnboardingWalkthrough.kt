@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import kotlinx.coroutines.launch

/** iPhone onboarding walkthrough pages, in order. */
internal object BrinkWalkthroughPages {
    data class Page(val title: Int, val body: Int, val icon: ImageVector, val shape: RoundedPolygon)
    val pages: List<Page> by lazy { listOf(
        Page(R.string.brink_p15_ex_walk_1_title, R.string.brink_p15_ex_walk_1_body, BrinkSymbols.Inbox, MaterialShapes.Cookie9Sided),
        Page(R.string.brink_p15_ex_walk_2_title, R.string.brink_p15_ex_walk_2_body, BrinkSymbols.Subtitles, MaterialShapes.Sunny),
        Page(R.string.brink_p15_ex_walk_3_title, R.string.brink_p15_ex_walk_3_body, BrinkSymbols.Segment, MaterialShapes.Clover4Leaf),
        Page(R.string.brink_p15_ex_walk_4_title, R.string.brink_p15_ex_walk_4_body, BrinkSymbols.Search, MaterialShapes.Flower),
        Page(R.string.brink_p15_ex_walk_5_title, R.string.brink_p15_ex_walk_5_body, BrinkSymbols.Headphones, MaterialShapes.SoftBurst),
    ) }
}

/**
 * Feature walkthrough (iPhone G4): five pages in an M3 Expressive pager. The hero shape morphs into the next
 * page's shape as you swipe, in the layer only; constrained devices and Reduce animations draw static shapes.
 * Shown from the onboarding intro and Settings › Help; marks itself seen either way.
 */
@Composable
internal fun BrinkOnboardingWalkthrough(onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(Unit) { BrinkExperience.update(context) { it.copy(walkthroughSeen = true) } }
    BrinkFullScreen(onDismiss = onDismiss, showTopFade = false,
        paneTitle = stringResource(R.string.brink_p15_ex_walk_help)) { dismiss ->
        BrinkWalkthroughContent(dismiss)
    }
}

@Composable
private fun BrinkWalkthroughContent(dismiss: () -> Unit) {
    val pages = BrinkWalkthroughPages.pages
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val feedback = LocalBrinkFeedback.current
    val calm = rememberBrinkDeviceProfile().calmMotion
    val morphs = remember(calm) { if (calm) emptyList() else pages.indices.map { Morph(pages[it].shape, pages[(it + 1) % pages.size].shape) } }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { feedback(BrinkHaptic.Selection) } }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(BrinkSpacing.space300),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_ex_walk_skip)) }
            }
            // One shared hero above the pager, so the morph follows the swipe across pages.
            val pageIndex = pager.currentPage
            val (fill, ink) = brinkPastelPair(pageIndex)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.size(200.dp), contentAlignment = Alignment.Center) {
                    if (calm) {
                        Box(Modifier.size(200.dp).background(fill, pages[pageIndex].shape.toShape()))
                    } else {
                        Box(Modifier.size(200.dp).graphicsLayer {
                            val position = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, pages.lastIndex.toFloat())
                            val from = position.toInt().coerceAtMost(pages.lastIndex)
                            val progress = position - from
                            rotationZ = progress * 60f
                            shape = BrinkMorphShape(morphs[from], if (from == pages.lastIndex) 0f else progress)
                            clip = true
                        }.background(fill))
                    }
                    Icon(pages[pageIndex].icon, null, Modifier.size(80.dp), tint = ink)
                }
            }
            HorizontalPager(pager, Modifier.fillMaxWidth().height(160.dp)) { index ->
                Column(Modifier.fillMaxSize().padding(horizontal = BrinkSpacing.space200),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    Text(stringResource(pages[index].title), style = MaterialTheme.typography.headlineMediumEmphasized,
                        textAlign = TextAlign.Center)
                    Text(stringResource(pages[index].body), Modifier.widthIn(max = 420.dp), style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val pageLabel = stringResource(R.string.brink_p15_ex_walk_page, pageIndex + 1, pages.size)
            Row(Modifier.padding(vertical = BrinkSpacing.space200).semantics { contentDescription = pageLabel },
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
                pages.indices.forEach { dot ->
                    val selected = dot == pageIndex
                    Box(Modifier.size(if (selected) 12.dp else 8.dp).background(
                        if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                        (if (selected) MaterialShapes.Cookie4Sided else MaterialShapes.Circle).toShape()))
                }
            }
            val last = pageIndex == pages.lastIndex
            Button(onClick = {
                feedback(if (last) BrinkHaptic.Confirm else BrinkHaptic.Press)
                if (last) dismiss() else scope.launch {
                    if (calm) pager.scrollToPage(pageIndex + 1) else pager.animateScrollToPage(pageIndex + 1)
                }
            }, modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp).height(56.dp), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (last) R.string.brink_p15_ex_walk_done else R.string.brink_p15_ex_walk_next))
            }
            Spacer(Modifier.height(BrinkSpacing.space100))
        }
    }
}

package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop
import kotlin.math.roundToInt

internal object BrinkSpeedScale {
    private const val first = 5
    const val count = 50 - first + 1
    fun index(speed: Float) = ((speed * 10).roundToInt() - first).coerceIn(0, count - 1)
    fun speed(index: Int) = (index + first) / 10f
}

@Composable
internal fun BrinkSpeedRuler(
    ruler: PagerState, label: String, speedLabel: String, enabled: Boolean, change: (Float) -> Unit,
) {
    val feedback by rememberUpdatedState(LocalBrinkFeedback.current)
    val onChange by rememberUpdatedState(change)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val ink = MaterialTheme.colorScheme.onSurface
    val accent = LocalBrinkPlayerSelectedTones.current?.fill ?: MaterialTheme.colorScheme.primary
    val pitch = BrinkSpacing.space300

    // Presets and external changes start a fresh pager. Only user movement should tick or edit the draft.
    if (enabled) {
        LaunchedEffect(ruler) {
            snapshotFlow { ruler.currentPage }.drop(1).collect { page ->
                feedback(if (page % 5 == 0) BrinkHaptic.Selection else BrinkHaptic.SliderTick)
            }
        }
        LaunchedEffect(ruler) {
            snapshotFlow { ruler.settledPage }.drop(1).collect { onChange(BrinkSpeedScale.speed(it)) }
        }
    }

    fun select(page: Int): Boolean {
        if (!enabled || page !in 0 until BrinkSpeedScale.count || page == ruler.currentPage) return false
        feedback(BrinkHaptic.Selection)
        onChange(BrinkSpeedScale.speed(page))
        return true
    }

    BoxWithConstraints(
        Modifier.fillMaxWidth().height(56.dp).alpha(if (enabled) 1f else .38f)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionRight -> select(ruler.currentPage + direction)
                    Key.DirectionLeft -> select(ruler.currentPage - direction)
                    Key.DirectionUp -> select(ruler.currentPage + 1)
                    Key.DirectionDown -> select(ruler.currentPage - 1)
                    else -> false
                }
            }
            .focusable(enabled)
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = speedLabel
                progressBarRangeInfo = ProgressBarRangeInfo(BrinkSpeedScale.speed(ruler.currentPage),
                    .5f..5f, BrinkSpeedScale.count - 2)
                if (!enabled) disabled() else setProgress { select(BrinkSpeedScale.index(it)) }
            },
        contentAlignment = Alignment.Center,
    ) {
        HorizontalPager(
            state = ruler,
            modifier = Modifier.fillMaxSize(),
            pageSize = PageSize.Fixed(pitch),
            contentPadding = PaddingValues(horizontal = ((maxWidth - pitch) / 2).coerceAtLeast(BrinkSpacing.space0)),
            flingBehavior = PagerDefaults.flingBehavior(ruler, pagerSnapDistance = PagerSnapDistance.atMost(10)),
            userScrollEnabled = enabled,
            overscrollEffect = null,
        ) { page ->
            val major = page % 5 == 0
            Box(Modifier.fillMaxSize().pointerInput(page, ruler, enabled) {
                if (enabled) detectTapGestures { select(page) }
            }, contentAlignment = Alignment.Center) {
                Spacer(Modifier.size(2.dp, if (major) 28.dp else 14.dp)
                    .background(ink.copy(alpha = if (major) .75f else .32f), CircleShape))
            }
        }
        Spacer(Modifier.size(4.dp, 40.dp).background(accent, CircleShape))
    }
}

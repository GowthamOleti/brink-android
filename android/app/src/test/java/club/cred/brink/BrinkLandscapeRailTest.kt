package club.cred.brink

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrinkLandscapeRailTest {
    @Test fun cutoutLeavesTheFullRailWidthAndShortWindowCanReachProfile() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            var selected = 0
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    MaterialTheme {
                        Box(Modifier.height(360.dp)) {
                            BrinkSideNavigation(BrinkNavigation.Rail, 0, { selected = it }, 96.dp,
                                modifier = Modifier.fillMaxHeight(),
                                windowInsets = WindowInsets(left = 60, top = 24, bottom = 24))
                        }
                    }
                }
            }
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            fun layout() {
                content.measure(
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY)
                )
                content.layout(0, 0, 800, 360)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            }
            layout()
            val root = (content.getChildAt(0) as ViewGroup).getChildAt(0) as ViewRootForTest
            fun walk(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
                yield(node)
                node.children.forEach { yieldAll(walk(it)) }
            }
            fun nodes() = walk(root.semanticsOwner.unmergedRootSemanticsNode)
            fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
            val inbox = nodes().first { it.label() == "Inbox" }
            assertTrue(inbox.boundsInRoot.left >= 60f)
            assertTrue(inbox.boundsInRoot.right <= 156f)
            assertTrue(inbox.size.width > 0)
            assertEquals("Inbox label should be entirely visible",
                inbox.size.width.toFloat(), inbox.boundsInRoot.width, 1f)

            val viewport = nodes().first { it.config.getOrNull(SemanticsActions.ScrollBy) != null }
            val range = checkNotNull(viewport.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
            val profile = nodes().first { it.label() == "Profile" }
            val profileBottom = profile.positionInRoot.y + profile.size.height
            assertTrue("Safe scroll viewport must end above the system bar: ${viewport.boundsInRoot}",
                viewport.boundsInRoot.bottom <= 336f)
            assertTrue("Scroll range must reach the full Profile label",
                profileBottom - range.maxValue() <= viewport.boundsInRoot.bottom)
            assertTrue("A 360 dp landscape window must have a nonzero scroll range", range.maxValue() > 0f)
            val click = generateSequence(profile) { it.parent }.firstNotNullOf {
                it.config.getOrNull(SemanticsActions.OnClick)?.action
            }
            assertTrue(click())
            assertEquals(BrinkTab.Profile.id, selected)
        }
    }
}

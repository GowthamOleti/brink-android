@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MotionScheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkThemeModeTest {
    @Test fun expressiveSpringsApplyToControlsPagesAndPlayer() {
        val scheme = brinkMotionScheme(decorativeEffects = true)
        assertEquals(MotionScheme.expressive().fastSpatialSpec<Float>(), scheme.fastSpatialSpec<Float>())
        assertEquals(MotionScheme.expressive().defaultSpatialSpec<Float>(), scheme.defaultSpatialSpec<Float>())
        assertEquals(MotionScheme.expressive().slowSpatialSpec<Float>(), scheme.slowSpatialSpec<Float>())
    }

    @Test fun constrainedAndReducedMotionProfilesKeepStandardSprings() {
        val regular = BrinkDeviceProfile.forMemory(false, 256)
        for (profile in listOf(regular.copy(reduceMotion = true), BrinkDeviceProfile.forMemory(true, 256))) {
            val scheme = brinkMotionScheme(profile.decorativeEffects)
            val standard = MotionScheme.standard()
            assertEquals(standard.fastSpatialSpec<Float>(), scheme.fastSpatialSpec<Float>())
            assertEquals(standard.defaultSpatialSpec<Float>(), scheme.defaultSpatialSpec<Float>())
            assertEquals(standard.slowSpatialSpec<Float>(), scheme.slowSpatialSpec<Float>())
        }
    }

    @Test fun calmPagesSkipTravelAndBuildDelayInBothDirectionsAndAcrossTabs() {
        for (offset in listOf(-30, 0, 30)) {
            val calm = brinkPageSlide(null, offset, PAGE_BUILD_HOLD_MS)
            assertEquals(EnterTransition.None, calm.targetContentEnter)
            assertEquals(ExitTransition.None, calm.initialContentExit)
            val animated = brinkPageSlide(brinkMotionScheme(true), offset, PAGE_BUILD_HOLD_MS)
            assertTrue(animated.targetContentEnter != EnterTransition.None)
            assertTrue(animated.initialContentExit != ExitTransition.None)
        }
    }

    @Test fun defaultAppearanceFollowsTheSystem() {
        assertTrue(brinkResolveDarkTheme(BrinkLibrarySettings().theme, systemDark = true))
        assertFalse(brinkResolveDarkTheme(BrinkLibrarySettings().theme, systemDark = false))
    }

    @Test fun explicitAppearanceOverridesTheSystem() {
        assertTrue(brinkResolveDarkTheme(BrinkThemeMode.Dark, systemDark = false))
        assertFalse(brinkResolveDarkTheme(BrinkThemeMode.Light, systemDark = true))
    }

    @Test fun appShapesDefineFullEightStepExpressiveScale() {
        val density = Density(1f)
        val slot = Size(1000f, 1000f)
        val corners = listOf(
            BrinkAppShapes.extraSmall,
            BrinkAppShapes.small,
            BrinkAppShapes.medium,
            BrinkAppShapes.large,
            BrinkAppShapes.largeIncreased,
            BrinkAppShapes.extraLarge,
            BrinkAppShapes.extraLargeIncreased,
            BrinkAppShapes.extraExtraLarge,
        ).map { (it as RoundedCornerShape).topStart.toPx(slot, density) }
        assertEquals(listOf(4f, 8f, 12f, 16f, 20f, 28f, 32f, 48f), corners)
    }

    @Test fun showSpringSpecsHoldBeforeAnimating() {
        val scheme = brinkMotionScheme(decorativeEffects = true)
        val start = AnimationVector1D(0f)
        val end = AnimationVector1D(100f)
        val still = AnimationVector1D(0f)
        for (spec in listOf(
            brinkShowSpatialMotion<Float>(scheme).vectorize(Float.VectorConverter),
            brinkShowEffectsMotion<Float>(scheme).vectorize(Float.VectorConverter),
        )) {
            assertEquals(0f, spec.getValueFromNanos((PAGE_BUILD_HOLD_MS - 1L) * 1_000_000L, start, end, still).value, 0f)
            val duration = spec.getDurationNanos(start, end, still)
            assertTrue(duration > PAGE_BUILD_HOLD_MS * 1_000_000L)
            assertTrue(spec.getValueFromNanos((PAGE_BUILD_HOLD_MS + 50L) * 1_000_000L, start, end, still).value > 0f)
            assertEquals(100f, spec.getValueFromNanos(duration, start, end, still).value, .5f)
        }
    }

    @Test fun editorialTypographyTokensDefineWeightAndTrackingHierarchy() {
        val typography = brinkTypography()
        assertEquals(FontWeight.Bold, typography.brinkEditorialMasthead.fontWeight)
        assertEquals((-0.5).sp, typography.brinkEditorialMasthead.letterSpacing)
        assertEquals(FontWeight.SemiBold, typography.brinkEditorialEyebrow.fontWeight)
        assertEquals(1.2.sp, typography.brinkEditorialEyebrow.letterSpacing)
        assertEquals(FontWeight.SemiBold, typography.brinkEditorialChapter.fontWeight)
        assertEquals((-0.3).sp, typography.brinkEditorialChapter.letterSpacing)
    }
}

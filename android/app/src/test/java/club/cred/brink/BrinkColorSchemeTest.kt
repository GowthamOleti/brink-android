package club.cred.brink

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

/** The monochrome baseline follows the M3 colour-role rules at every theme and contrast level. */
class BrinkColorSchemeTest {
    private val schemes = listOf(false, true).flatMap { dark ->
        BrinkContrastLevel.entries.map { Triple(dark, it, buildMonochromeColors(dark, it)) }
    }

    private fun ratio(a: Color, b: Color) = BrinkArtworkTones.contrast(a, b)

    private fun pairs(c: ColorScheme) = listOf(
        "primary" to (c.primary to c.onPrimary), "primaryContainer" to (c.primaryContainer to c.onPrimaryContainer),
        "secondary" to (c.secondary to c.onSecondary), "secondaryContainer" to (c.secondaryContainer to c.onSecondaryContainer),
        "tertiary" to (c.tertiary to c.onTertiary), "tertiaryContainer" to (c.tertiaryContainer to c.onTertiaryContainer),
        "error" to (c.error to c.onError), "errorContainer" to (c.errorContainer to c.onErrorContainer),
        "inverseSurface" to (c.inverseSurface to c.inverseOnSurface),
        "primaryFixed" to (c.primaryFixed to c.onPrimaryFixed), "primaryFixedVariant" to (c.primaryFixed to c.onPrimaryFixedVariant),
    ) + listOf(c.surface, c.surfaceDim, c.surfaceBright, c.surfaceContainerLowest, c.surfaceContainerLow,
        c.surfaceContainer, c.surfaceContainerHigh, c.surfaceContainerHighest).flatMap { surface ->
        listOf("onSurface" to (surface to c.onSurface), "onSurfaceVariant" to (surface to c.onSurfaceVariant))
    }

    @Test fun everyOnRoleIsLegibleOnItsPair() {
        for ((dark, level, c) in schemes) for ((name, pair) in pairs(c)) {
            val (fill, ink) = pair
            assertTrue("$name dark=$dark $level: ${ratio(fill, ink)}", ratio(fill, ink) >= 4.5f)
        }
    }

    @Test fun higherContrastLevelsMeetTheirMinimums() {
        for ((dark, level, c) in schemes) {
            val minimum = when (level) { BrinkContrastLevel.High -> 7f; else -> 4.5f }
            for (surface in listOf(c.surface, c.surfaceContainerHighest))
                assertTrue("onSurfaceVariant dark=$dark $level", ratio(surface, c.onSurfaceVariant) >= minimum)
        }
    }

    @Test fun outlineMarksBoundariesAtThreeToOne() {
        for ((dark, level, c) in schemes) assertTrue("outline dark=$dark $level", ratio(c.surface, c.outline) >= 3f)
    }

    @Test fun outlineVariantStrengthensWithContrast() {
        for (dark in listOf(false, true)) {
            val values = BrinkContrastLevel.entries.map { ratio(buildMonochromeColors(dark, it).surface, buildMonochromeColors(dark, it).outlineVariant) }
            assertTrue(values.zipWithNext().all { (a, b) -> b > a })
        }
    }

    @Test fun fixedRolesKeepOneToneAcrossThemes() {
        val light = buildMonochromeColors(false)
        val dark = buildMonochromeColors(true)
        assertEquals(light.primaryFixed, dark.primaryFixed)
        assertEquals(light.primaryFixedDim, dark.primaryFixedDim)
        assertEquals(light.onPrimaryFixed, dark.onPrimaryFixed)
        assertEquals(light.onSecondaryFixedVariant, dark.onSecondaryFixedVariant)
        assertTrue(light.primaryFixedDim.luminance() < light.primaryFixed.luminance())
    }

    @Test fun dimAndBrightBracketTheSurfaceInBothThemes() {
        for ((dark, _, c) in schemes) {
            assertTrue("dim dark=$dark", c.surfaceDim.luminance() <= c.surface.luminance())
            assertTrue("bright dark=$dark", c.surfaceBright.luminance() >= c.surface.luminance())
            assertTrue("dim < bright dark=$dark", c.surfaceDim.luminance() < c.surfaceBright.luminance())
        }
    }

    @Test fun containersRiseInEmphasisFromTheSurface() {
        for ((dark, _, c) in schemes) {
            val tiers = listOf(c.surfaceContainerLowest, c.surfaceContainerLow, c.surfaceContainer, c.surfaceContainerHigh, c.surfaceContainerHighest)
            val steps = tiers.map { ratio(it, c.onSurface) }
            // Each tier sits further from the canvas, so its ink contrast never rises.
            assertTrue("dark=$dark $steps", steps.zipWithNext().all { (a, b) -> b <= a })
        }
    }

    @Test fun platformContrastMapsToTheThreeLevels() {
        assertEquals(BrinkContrastLevel.Standard, BrinkContrast.levelFor(0f))
        assertEquals(BrinkContrastLevel.Standard, BrinkContrast.levelFor(-1f))
        assertEquals(BrinkContrastLevel.Medium, BrinkContrast.levelFor(.5f))
        assertEquals(BrinkContrastLevel.High, BrinkContrast.levelFor(1f))
    }
}

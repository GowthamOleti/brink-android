@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package club.cred.brink

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/*
 * Google Sans Flex is one variable font file (axes: wght 1–1000, opsz 1–144, wdth 25–151,
 * ROND 0–100, slnt −10–0). Each FontFamily below is a fixed point on the opsz/ROND axes with
 * the usual weight steps; Compose only instantiates the (family, weight) pairs that are drawn,
 * and every instance shares the same font file, so the bounded tier set keeps typeface count low.
 */
private val BrinkFlexWeights = intArrayOf(300, 400, 500, 600, 700, 800, 900)

/** Optical-size tiers, matched to the Material 3 type scale sizes they serve. */
internal enum class BrinkOpticalTier(val opsz: Float) {
    Text(14f),      // body + label (11–16sp)
    Title(22f),     // title styles (14–22sp) and headlineSmall
    Headline(32f),  // headlineLarge / headlineMedium (28–32sp)
    Display(52f)    // display styles (36–57sp)
}

private const val BrinkRoundnessEmphasized = 100f

private fun brinkFlexFamily(tier: BrinkOpticalTier, roundness: Float): FontFamily = FontFamily(
    BrinkFlexWeights.map { weight ->
        Font(
            R.font.google_sans_flex,
            weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(
                FontVariation.weight(weight),
                FontVariation.Setting("opsz", tier.opsz),
                FontVariation.Setting("ROND", roundness)
            )
        )
    }
)

private val BrinkFlexFamilies: Map<Pair<BrinkOpticalTier, Boolean>, FontFamily> =
    BrinkOpticalTier.entries.flatMap { tier ->
        listOf(
            (tier to false) to brinkFlexFamily(tier, 0f),
            (tier to true) to brinkFlexFamily(tier, BrinkRoundnessEmphasized)
        )
    }.toMap()

/** Google Sans Flex at the text optical size; use for ad-hoc text outside the type scale. */
internal val BrinkGoogleSans: FontFamily = BrinkFlexFamilies.getValue(BrinkOpticalTier.Text to false)

internal fun brinkFlexFamily(tier: BrinkOpticalTier, emphasized: Boolean = false): FontFamily =
    BrinkFlexFamilies.getValue(tier to emphasized)

/** One more expressive cut of the bundled font, used for the yearly recap’s display value. */
private val BrinkRecapDisplayFamily = FontFamily(Font(R.font.google_sans_flex, weight = FontWeight.W800,
    variationSettings = FontVariation.Settings(FontVariation.weight(800), FontVariation.width(90f),
        FontVariation.slant(-7f), FontVariation.Setting("opsz", 52f), FontVariation.Setting("ROND", 100f))))

internal fun TextStyle.brinkRecapDisplay(): TextStyle = copy(fontFamily = BrinkRecapDisplayFamily, fontWeight = FontWeight.W800)

/**
 * Discover's slightly narrow, soft-cornered cut. Only Discover uses it. Headings sit at Medium, the M3 emphasized
 * headline weight other page titles use; chart rank numerals take SemiBold. W800 read as far too heavy.
 */
private val BrinkDiscoverDisplayFamily = FontFamily(listOf(FontWeight.Medium, FontWeight.SemiBold).map { weight ->
    Font(R.font.google_sans_flex, weight = weight,
        variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight), FontVariation.width(92f),
            FontVariation.Setting("opsz", 32f), FontVariation.Setting("ROND", 24f)))
})

internal fun TextStyle.brinkDiscoverDisplay(weight: FontWeight = FontWeight.Medium): TextStyle =
    copy(fontFamily = BrinkDiscoverDisplayFamily, fontWeight = weight)

/** Tabular (monospaced) figures, which M3 asks for on values that change often, such as playback clocks. */
internal fun TextStyle.brinkTabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/**
 * Paragraph direction follows the text, as Android's TextView does. Left unspecified, Compose forces the layout
 * direction, so in Arabic or Hebrew an English title such as "100 Objects #26: Purity Ring" read
 * "Objects #26: Purity Ring 100" and "99% Invisible" read "Invisible 99%".
 */
private fun TextStyle.flex(tier: BrinkOpticalTier, emphasized: Boolean = false): TextStyle =
    copy(fontFamily = brinkFlexFamily(tier, emphasized), textDirection = TextDirection.Content)

internal fun brinkTypography(): Typography {
    val base = Typography()
    val display = BrinkOpticalTier.Display
    val headline = BrinkOpticalTier.Headline
    val title = BrinkOpticalTier.Title
    val text = BrinkOpticalTier.Text
    return base.copy(
        displayLarge = base.displayLarge.flex(display),
        displayMedium = base.displayMedium.flex(display),
        displaySmall = base.displaySmall.flex(display),
        headlineLarge = base.headlineLarge.flex(headline),
        headlineMedium = base.headlineMedium.flex(headline),
        headlineSmall = base.headlineSmall.flex(title),
        titleLarge = base.titleLarge.flex(title),
        titleMedium = base.titleMedium.flex(title),
        titleSmall = base.titleSmall.flex(title),
        bodyLarge = base.bodyLarge.flex(text),
        bodyMedium = base.bodyMedium.flex(text),
        bodySmall = base.bodySmall.flex(text),
        labelLarge = base.labelLarge.flex(text),
        labelMedium = base.labelMedium.flex(text),
        labelSmall = base.labelSmall.flex(text),
        displayLargeEmphasized = base.displayLargeEmphasized.flex(display, emphasized = true),
        displayMediumEmphasized = base.displayMediumEmphasized.flex(display, emphasized = true),
        displaySmallEmphasized = base.displaySmallEmphasized.flex(display, emphasized = true),
        headlineLargeEmphasized = base.headlineLargeEmphasized.flex(headline, emphasized = true),
        headlineMediumEmphasized = base.headlineMediumEmphasized.flex(headline, emphasized = true),
        headlineSmallEmphasized = base.headlineSmallEmphasized.flex(title, emphasized = true),
        titleLargeEmphasized = base.titleLargeEmphasized.flex(title, emphasized = true),
        titleMediumEmphasized = base.titleMediumEmphasized.flex(title, emphasized = true),
        titleSmallEmphasized = base.titleSmallEmphasized.flex(title, emphasized = true),
        bodyLargeEmphasized = base.bodyLargeEmphasized.flex(text, emphasized = true),
        bodyMediumEmphasized = base.bodyMediumEmphasized.flex(text, emphasized = true),
        bodySmallEmphasized = base.bodySmallEmphasized.flex(text, emphasized = true),
        labelLargeEmphasized = base.labelLargeEmphasized.flex(text, emphasized = true),
        labelMediumEmphasized = base.labelMediumEmphasized.flex(text, emphasized = true),
        labelSmallEmphasized = base.labelSmallEmphasized.flex(text, emphasized = true)
    )
}

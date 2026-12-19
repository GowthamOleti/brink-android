@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package club.cred.brink

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp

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

// Compose UI 1.13.1 adjusts the request before matching a weight. Its ResourceFont loader
// also adds the system adjustment to the variable wght axis. Load the matched cut directly
// so a +300 adjustment takes body text from 400 to 700 exactly once.
private class BrinkFlexFont(override val weight: FontWeight, axes: String) :
    AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    override val style = FontStyle.Normal
    val settings = "'wght' ${weight.weight}, $axes"

    private object Loader : TypefaceLoader {
        @Volatile private var baseTypeface: Typeface? = null

        override fun loadBlocking(context: Context, font: AndroidFont): Typeface {
            val base = baseTypeface ?: context.resources.getFont(R.font.google_sans_flex).also { baseTypeface = it }
            val paint = Paint()
            paint.typeface = base
            paint.fontVariationSettings = (font as BrinkFlexFont).settings
            return paint.typeface ?: base
        }

        override suspend fun awaitLoad(context: Context, font: AndroidFont) = loadBlocking(context, font)
    }
}

private fun brinkFlexFamily(axes: String): FontFamily =
    FontFamily(BrinkFlexWeights.map { BrinkFlexFont(FontWeight(it), axes) })

private fun brinkFlexFamily(tier: BrinkOpticalTier, roundness: Float): FontFamily =
    brinkFlexFamily("'opsz' ${tier.opsz}, 'ROND' $roundness")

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

/** Preserve each surface's type size and any stronger accessibility weight. */
private fun TextStyle.episodeTitleWeight() =
    copy(fontWeight = maxOf(FontWeight.SemiBold, fontWeight ?: FontWeight.Normal))

internal val Typography.brinkEpisodeTitle: TextStyle
    get() = headlineSmallEmphasized.episodeTitleWeight()

internal val Typography.brinkCarouselEpisodeTitle: TextStyle
    get() = titleLargeEmphasized.episodeTitleWeight()

/** One more expressive cut of the bundled font, used for the yearly recap’s display value. */
private val BrinkRecapDisplayFamily = brinkFlexFamily("'wdth' 90, 'slnt' -7, 'opsz' 52, 'ROND' 100")

internal fun TextStyle.brinkRecapDisplay(): TextStyle = copy(fontFamily = BrinkRecapDisplayFamily, fontWeight = FontWeight.W800)

/**
 * Discover headings use a narrower cut. Chart ranks use the rounded, emphasized display family.
 */
private val BrinkDiscoverDisplayFamily = brinkFlexFamily("'wdth' 92, 'opsz' 32, 'ROND' 24")

internal fun TextStyle.brinkDiscoverDisplay(weight: FontWeight = FontWeight.Medium): TextStyle =
    copy(fontFamily = BrinkDiscoverDisplayFamily, fontWeight = weight)

/** Editorial masthead and chapter cuts: condensed, rounded, expressive optical size. */
private val BrinkEditorialMastheadFamily = brinkFlexFamily("'wdth' 95, 'opsz' 36, 'ROND' 100")

internal val Typography.brinkEditorialMasthead: TextStyle
    get() = displaySmallEmphasized.copy(fontFamily = BrinkEditorialMastheadFamily, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)

internal val Typography.brinkEditorialEyebrow: TextStyle
    get() = labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)

internal val Typography.brinkEditorialChapter: TextStyle
    get() = headlineSmallEmphasized.copy(fontFamily = BrinkEditorialMastheadFamily, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp)

/** Tabular (monospaced) figures, which M3 asks for on values that change often, such as playback clocks. */
internal fun TextStyle.brinkTabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/**
 * Paragraph direction follows the text, as Android's TextView does. Left unspecified, Compose forces the layout
 * direction, so in Arabic or Hebrew an English title such as "100 Objects #26: Purity Ring" read
 * "Objects #26: Purity Ring 100" and "99% Invisible" read "Invisible 99%".
 */
private fun TextStyle.flex(tier: BrinkOpticalTier, emphasized: Boolean = false): TextStyle =
    copy(fontFamily = brinkFlexFamily(tier, emphasized), textDirection = TextDirection.Content)

// Compose already adds Android's weight adjustment when resolving the font. Undefined means no adjustment.
internal fun brinkNeedsBoldTypography(boldText: Boolean, systemWeight: Int): Boolean =
    boldText && (systemWeight <= 0 || systemWeight == android.content.res.Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED)

internal fun brinkTypography(bold: Boolean = false): Typography {
    fun TextStyle.styled(tier: BrinkOpticalTier, emphasized: Boolean = false): TextStyle {
        val style = flex(tier, emphasized)
        if (!bold) return style
        val weight = (style.fontWeight ?: FontWeight.Normal).weight
        return style.copy(fontWeight = FontWeight((weight + 200).coerceAtMost(900)))
    }
    val base = Typography()
    val display = BrinkOpticalTier.Display
    val headline = BrinkOpticalTier.Headline
    val title = BrinkOpticalTier.Title
    val text = BrinkOpticalTier.Text
    return base.copy(
        displayLarge = base.displayLarge.styled(display),
        displayMedium = base.displayMedium.styled(display),
        displaySmall = base.displaySmall.styled(display),
        headlineLarge = base.headlineLarge.styled(headline),
        headlineMedium = base.headlineMedium.styled(headline),
        headlineSmall = base.headlineSmall.styled(title),
        titleLarge = base.titleLarge.styled(title),
        titleMedium = base.titleMedium.styled(title),
        titleSmall = base.titleSmall.styled(title),
        bodyLarge = base.bodyLarge.styled(text),
        bodyMedium = base.bodyMedium.styled(text),
        bodySmall = base.bodySmall.styled(text),
        labelLarge = base.labelLarge.styled(text),
        labelMedium = base.labelMedium.styled(text),
        labelSmall = base.labelSmall.styled(text),
        displayLargeEmphasized = base.displayLargeEmphasized.styled(display, emphasized = true),
        displayMediumEmphasized = base.displayMediumEmphasized.styled(display, emphasized = true),
        displaySmallEmphasized = base.displaySmallEmphasized.styled(display, emphasized = true),
        headlineLargeEmphasized = base.headlineLargeEmphasized.styled(headline, emphasized = true),
        headlineMediumEmphasized = base.headlineMediumEmphasized.styled(headline, emphasized = true),
        headlineSmallEmphasized = base.headlineSmallEmphasized.styled(title, emphasized = true),
        titleLargeEmphasized = base.titleLargeEmphasized.styled(title, emphasized = true),
        titleMediumEmphasized = base.titleMediumEmphasized.styled(title, emphasized = true),
        titleSmallEmphasized = base.titleSmallEmphasized.styled(title, emphasized = true),
        bodyLargeEmphasized = base.bodyLargeEmphasized.styled(text, emphasized = true),
        bodyMediumEmphasized = base.bodyMediumEmphasized.styled(text, emphasized = true),
        bodySmallEmphasized = base.bodySmallEmphasized.styled(text, emphasized = true),
        labelLargeEmphasized = base.labelLargeEmphasized.styled(text, emphasized = true),
        labelMediumEmphasized = base.labelMediumEmphasized.styled(text, emphasized = true),
        labelSmallEmphasized = base.labelSmallEmphasized.styled(text, emphasized = true)
    )
}

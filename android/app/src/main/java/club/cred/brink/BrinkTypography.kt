@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package club.cred.brink

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

internal val BrinkGoogleSans = FontFamily(
    Font(R.font.google_sans, weight = FontWeight(300), variationSettings = FontVariation.Settings(FontVariation.weight(300))),
    Font(R.font.google_sans, weight = FontWeight(400), variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.google_sans, weight = FontWeight(500), variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.google_sans, weight = FontWeight(600), variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.google_sans, weight = FontWeight(700), variationSettings = FontVariation.Settings(FontVariation.weight(700))),
    Font(R.font.google_sans, weight = FontWeight(800), variationSettings = FontVariation.Settings(FontVariation.weight(800))),
    Font(R.font.google_sans, weight = FontWeight(900), variationSettings = FontVariation.Settings(FontVariation.weight(900)))
)

internal fun brinkTypography(): Typography {
    val base = Typography()
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = BrinkGoogleSans),
        displayMedium = base.displayMedium.copy(fontFamily = BrinkGoogleSans),
        displaySmall = base.displaySmall.copy(fontFamily = BrinkGoogleSans),
        headlineLarge = base.headlineLarge.copy(fontFamily = BrinkGoogleSans),
        headlineMedium = base.headlineMedium.copy(fontFamily = BrinkGoogleSans),
        headlineSmall = base.headlineSmall.copy(fontFamily = BrinkGoogleSans),
        titleLarge = base.titleLarge.copy(fontFamily = BrinkGoogleSans),
        titleMedium = base.titleMedium.copy(fontFamily = BrinkGoogleSans),
        titleSmall = base.titleSmall.copy(fontFamily = BrinkGoogleSans),
        bodyLarge = base.bodyLarge.copy(fontFamily = BrinkGoogleSans),
        bodyMedium = base.bodyMedium.copy(fontFamily = BrinkGoogleSans),
        bodySmall = base.bodySmall.copy(fontFamily = BrinkGoogleSans),
        labelLarge = base.labelLarge.copy(fontFamily = BrinkGoogleSans),
        labelMedium = base.labelMedium.copy(fontFamily = BrinkGoogleSans),
        labelSmall = base.labelSmall.copy(fontFamily = BrinkGoogleSans),
        displayLargeEmphasized = base.displayLargeEmphasized.copy(fontFamily = BrinkGoogleSans),
        displayMediumEmphasized = base.displayMediumEmphasized.copy(fontFamily = BrinkGoogleSans),
        displaySmallEmphasized = base.displaySmallEmphasized.copy(fontFamily = BrinkGoogleSans),
        headlineLargeEmphasized = base.headlineLargeEmphasized.copy(fontFamily = BrinkGoogleSans),
        headlineMediumEmphasized = base.headlineMediumEmphasized.copy(fontFamily = BrinkGoogleSans),
        headlineSmallEmphasized = base.headlineSmallEmphasized.copy(fontFamily = BrinkGoogleSans),
        titleLargeEmphasized = base.titleLargeEmphasized.copy(fontFamily = BrinkGoogleSans),
        titleMediumEmphasized = base.titleMediumEmphasized.copy(fontFamily = BrinkGoogleSans),
        titleSmallEmphasized = base.titleSmallEmphasized.copy(fontFamily = BrinkGoogleSans),
        bodyLargeEmphasized = base.bodyLargeEmphasized.copy(fontFamily = BrinkGoogleSans),
        bodyMediumEmphasized = base.bodyMediumEmphasized.copy(fontFamily = BrinkGoogleSans),
        bodySmallEmphasized = base.bodySmallEmphasized.copy(fontFamily = BrinkGoogleSans),
        labelLargeEmphasized = base.labelLargeEmphasized.copy(fontFamily = BrinkGoogleSans),
        labelMediumEmphasized = base.labelMediumEmphasized.copy(fontFamily = BrinkGoogleSans),
        labelSmallEmphasized = base.labelSmallEmphasized.copy(fontFamily = BrinkGoogleSans)
    )
}

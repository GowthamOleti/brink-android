package club.cred.brink

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

internal const val BrinkCategoryArtworkAspect = 1300f / 999f

internal fun brinkCategoryArtwork(genre: Int): Int? = when (genre) {
    1301 -> R.drawable.brink_category_arts
    1303 -> R.drawable.brink_category_comedy
    1304 -> R.drawable.brink_category_education
    1305 -> R.drawable.brink_category_kids_family
    1309 -> R.drawable.brink_category_tv_film
    1310 -> R.drawable.brink_category_music
    1318, 1528 -> R.drawable.brink_category_technology
    1321, 1490 -> R.drawable.brink_category_business
    1324 -> R.drawable.brink_category_society_culture
    1402 -> R.drawable.brink_category_design
    1487 -> R.drawable.brink_category_history
    1488 -> R.drawable.brink_category_true_crime
    1489, 1526, 1530 -> R.drawable.brink_category_news
    1491 -> R.drawable.brink_category_product
    1512 -> R.drawable.brink_category_health_fitness
    1511, 1527 -> R.drawable.brink_category_politics
    1533 -> R.drawable.brink_category_science
    1545, 1529 -> R.drawable.brink_category_sports
    else -> null
}

@Composable
internal fun BrinkDiscoverCategoryHeader(category: BrinkChartCategory) {
    if (!rememberBrinkDeviceProfile().decorativeEffects) return
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        brinkCategoryArtwork(category.genre)?.let { illustration ->
            val background = MaterialTheme.colorScheme.background
            Box(Modifier.widthIn(max = (520 * BrinkCategoryArtworkAspect).dp)
                .fillMaxWidth().aspectRatio(BrinkCategoryArtworkAspect).clipToBounds()) {
                Image(painterResource(illustration), contentDescription = null, Modifier.fillMaxSize(),
                    alignment = if (illustration == R.drawable.brink_category_news) AbsoluteAlignment.CenterLeft else Alignment.Center,
                    contentScale = ContentScale.Crop)
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(36.dp)
                    .background(Brush.verticalGradient(listOf(background.copy(alpha = 0f), background))))
            }
        }
    }
}

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal data class BrinkSimpleModeCover(
    val key: String,
    val primaryUrl: String,
    val fallbackUrl: String,
)

internal data class BrinkSimpleModeSummary(
    val episodes: Int,
    val shows: Int?,
    val days: Int,
    val episodeCovers: List<BrinkSimpleModeCover>,
    val showCovers: List<BrinkSimpleModeCover>,
)

internal object BrinkSimpleModeHeaderPolicy {
    const val ARTWORK_LIMIT = 3

    fun firstName(displayName: String?): String? {
        val token = displayName?.trim()?.split(Regex("\\s+"), limit = 2)?.firstOrNull()?.takeIf { it.isNotEmpty() }
            ?: return null
        if ('@' in token || token.equals("guest", ignoreCase = true)) return null
        return token
    }

    @StringRes
    fun greetingRes(hourOfDay: Int): Int = when (hourOfDay) {
        in 0..11 -> R.string.brink_simple_mode_greeting_morning
        in 12..16 -> R.string.brink_simple_mode_greeting_afternoon
        else -> R.string.brink_simple_mode_greeting_evening
    }

    fun compute(
        windowEpisodes: List<Episode>,
        days: Int,
        inProgressIds: Set<String>,
        currentId: String?,
        showArtworkById: Map<String, String>,
    ): BrinkSimpleModeSummary? {
        var episodeCount = 0
        val showKeys = LinkedHashSet<String>()
        val episodeCovers = mutableListOf<BrinkSimpleModeCover>()
        val seenEpisodeArt = HashSet<String>()
        val showCovers = mutableListOf<BrinkSimpleModeCover>()
        var hasUnknownShow = false

        for (episode in windowEpisodes) {
            if (episode.id == currentId || episode.id in inProgressIds) continue
            episodeCount++

            val showUrl = showArtworkById[episode.showId].orEmpty()
            val epUrl = episode.artworkUrl
            val epPrimary = epUrl.ifBlank { showUrl }
            val epArtKey = if (epUrl.isNotBlank()) epUrl else "show:${episode.showId}"
            if (episodeCovers.size < ARTWORK_LIMIT && seenEpisodeArt.add(epArtKey)) {
                episodeCovers.add(
                    BrinkSimpleModeCover(
                        key = "ep:$epArtKey",
                        primaryUrl = epPrimary,
                        fallbackUrl = showUrl.takeUnless { it == epPrimary }.orEmpty(),
                    ),
                )
            }

            val showKey = when {
                episode.showId.isNotBlank() -> "id:${episode.showId}"
                episode.showTitle.isNotBlank() -> "title:${episode.showTitle.trim().lowercase(Locale.ROOT)}"
                else -> {
                    hasUnknownShow = true
                    continue
                }
            }
            if (showKeys.add(showKey) && showCovers.size < ARTWORK_LIMIT) {
                val showPrimary = showUrl.ifBlank { epUrl }
                showCovers.add(
                    BrinkSimpleModeCover(
                        key = "show:$showKey",
                        primaryUrl = showPrimary,
                        fallbackUrl = epUrl.takeUnless { it == showPrimary }.orEmpty(),
                    ),
                )
            }
        }

        if (episodeCount == 0) return null
        return BrinkSimpleModeSummary(
            episodes = episodeCount,
            shows = if (hasUnknownShow) null else showKeys.size,
            days = days,
            episodeCovers = episodeCovers,
            showCovers = showCovers,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrinkSimpleModeHeader(
    displayName: String?,
    nowMillis: Long,
    summary: BrinkSimpleModeSummary?,
    modifier: Modifier = Modifier,
) {
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    var arrived by remember { mutableStateOf(!decorative) }
    LaunchedEffect(Unit) { arrived = true }
    val alpha by animateFloatAsState(
        targetValue = if (arrived) 1f else 0f,
        animationSpec = tween(durationMillis = if (decorative) 260 else 0),
        label = "simpleModeHeaderAlpha",
    )

    val hour = remember(nowMillis) {
        Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).hour
    }
    val greetingWord = stringResource(BrinkSimpleModeHeaderPolicy.greetingRes(hour))
    val firstName = remember(displayName) { BrinkSimpleModeHeaderPolicy.firstName(displayName) }
    val primaryInk = MaterialTheme.colorScheme.onBackground
    val mutedInk = primaryInk.copy(alpha = 0.76f)
    val baseStyle = MaterialTheme.typography.titleLarge.copy(
        fontSize = 21.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Normal,
        color = mutedInk,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = BrinkSpacing.space200)
            .padding(bottom = BrinkSpacing.space150)
            .graphicsLayer { this.alpha = alpha },
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
    ) {
        val greetingText = remember(greetingWord, firstName, primaryInk, mutedInk) {
            buildAnnotatedString {
                withStyle(SpanStyle(color = mutedInk)) { append(greetingWord) }
                if (firstName != null) {
                    withStyle(SpanStyle(color = mutedInk)) { append(", ") }
                    withStyle(SpanStyle(color = primaryInk, fontWeight = FontWeight.SemiBold)) { append(firstName) }
                }
                withStyle(SpanStyle(color = mutedInk)) { append(".") }
            }
        }
        Text(
            text = greetingText,
            style = baseStyle,
            modifier = Modifier.semantics { heading() },
        )

        if (summary != null) {
            val youHave = stringResource(R.string.brink_simple_mode_you_have)
            val from = stringResource(R.string.brink_simple_mode_from)
            val inTheLast = stringResource(R.string.brink_simple_mode_in_the_last)
            val episodesLabel = pluralStringResource(R.plurals.brink_simple_mode_episodes, summary.episodes, summary.episodes)
            val showsLabel = summary.shows?.let { pluralStringResource(R.plurals.brink_simple_mode_shows, it, it) }
            val daysLabel = pluralStringResource(R.plurals.brink_simple_mode_days, summary.days, summary.days)
            val accessibleSummary = buildString {
                append(youHave).append(' ').append(episodesLabel)
                if (showsLabel != null) append(' ').append(from).append(' ').append(showsLabel)
                append(' ').append(inTheLast).append(' ').append(daysLabel)
            }

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .clearAndSetSemantics { contentDescription = accessibleSummary },
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(youHave, style = baseStyle)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (summary.episodeCovers.isNotEmpty()) {
                        SimpleModeCoverStack(summary.episodeCovers, shows = false)
                    }
                    Text(episodesLabel, style = baseStyle.copy(color = primaryInk, fontWeight = FontWeight.SemiBold))
                }
                if (showsLabel != null) {
                    Text(from, style = baseStyle)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (summary.showCovers.isNotEmpty()) {
                            SimpleModeCoverStack(summary.showCovers, shows = true)
                        }
                        Text(showsLabel, style = baseStyle.copy(color = primaryInk, fontWeight = FontWeight.SemiBold))
                    }
                }
                Text(inTheLast, style = baseStyle)
                Text(daysLabel, style = baseStyle.copy(color = primaryInk, fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

@Composable
private fun SimpleModeCoverStack(covers: List<BrinkSimpleModeCover>, shows: Boolean) {
    val context = LocalContext.current
    val bg = MaterialTheme.colorScheme.background
    val placeholder = MaterialTheme.colorScheme.surfaceContainerHigh
    val iconTint = MaterialTheme.colorScheme.onSurfaceVariant
    val polygons = remember(shows) {
        if (shows) listOf(MaterialShapes.Sunny, MaterialShapes.Cookie6Sided, MaterialShapes.Gem)
        else listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Cookie4Sided)
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy((-6).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        covers.forEachIndexed { index, cover ->
            val shape = polygons[index % polygons.size].toShape()
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .zIndex((covers.size - index).toFloat())
                    .clip(shape)
                    .background(placeholder)
                    .border(width = 1.5.dp, color = bg, shape = shape),
                contentAlignment = Alignment.Center,
            ) {
                if (cover.primaryUrl.isNotBlank()) {
                    val request = remember(context, cover.primaryUrl) {
                        ImageRequest.Builder(context)
                            .data(cover.primaryUrl)
                            .size(96)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        BrinkSymbols.Podcasts,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

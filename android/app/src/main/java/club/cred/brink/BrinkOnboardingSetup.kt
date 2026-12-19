@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The hero shape steps through these, morphing from each into the next, one pastel per shape. */
private val SetupShapes get() = listOf(MaterialShapes.SoftBurst, MaterialShapes.Cookie9Sided, MaterialShapes.Clover8Leaf,
    MaterialShapes.Sunny, MaterialShapes.Flower)
private const val SetupStepMs = 1100
/** Each step holds its shape, then morphs into the next over the last part of the step. */
private const val SetupHold = .45f

/**
 * "Setting up your podcasts". While the follows save, a pastel shape behind the Brink mark keeps morphing and the picked
 * covers orbit it in their pick shapes. Once saved they spiral into the mark, which pops, and onboarding finishes.
 * Low-RAM phones and reduced motion get the settled burst without the loop.
 */
@Composable
internal fun OnboardingSetup(library: BrinkState, language: String, decorative: Boolean, committed: Boolean, onDone: () -> Unit) {
    val finish by rememberUpdatedState(onDone)
    val feedback = LocalBrinkFeedback.current
    val gather = remember { Animatable(0f) }
    val pop = remember { Animatable(1f) }
    var animate by remember { mutableStateOf(false) }
    var offerStart by remember { mutableStateOf(false) }
    val covers by produceState(emptyList<Show>(), library.followed, decorative, language) {
        if (decorative) value = withContext(Dispatchers.Default) {
            library.shows.asSequence().filter { it.id in library.followed && onboardingLanguageMatches(language, it.language) }.take(BrinkOnboardingPolicy.SetupCoverLimit).toList()
        }
    }
    val motion = MaterialTheme.motionScheme
    LaunchedEffect(decorative) {
        animate = decorative && (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
    }
    LaunchedEffect(decorative, committed) {
        if (!committed) return@LaunchedEffect
        if (decorative && (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f) {
            delay(280)
            gather.animateTo(1f, motion.slowSpatialSpec())
            feedback(BrinkHaptic.Confirm)
            pop.animateTo(1.14f, motion.fastSpatialSpec())
            pop.animateTo(1f, motion.defaultSpatialSpec())
        }
        finish()
        // Normally onboarding has moved on by now. If saving the profile is slow or failed, offer the way forward.
        delay(1200)
        offerStart = true
    }

    val accents = remember { List(SetupShapes.size) { brinkPastelAccent(it) } }
    val halos = List(SetupShapes.size) { brinkPastelPair(it).first }
    val morphs = remember { SetupShapes.let { shapes -> shapes.indices.map { Morph(shapes[it], shapes[(it + 1) % shapes.size]) } } }
    val loop = if (animate) rememberInfiniteTransition(label = "Setting up") else null
    val step = loop?.animateFloat(0f, SetupShapes.size.toFloat(),
        infiniteRepeatable(tween(SetupShapes.size * SetupStepMs, easing = LinearEasing), RepeatMode.Restart), label = "Setup shape")
    val spin = loop?.animateFloat(0f, 360f, infiniteRepeatable(tween(14_000, easing = LinearEasing)), label = "Setup orbit")
    val settled = SetupShapes.first().toShape()
    val halo = MaterialShapes.Cookie12Sided.toShape()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(BrinkSpacing.space200),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(280.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
            // A lighter scalloped halo turning the other way, then the morphing shape in a deeper tone of the same hue.
            Box(Modifier.size(244.dp).graphicsLayer {
                rotationZ = -(spin?.value ?: 0f) * .5f
                shape = halo
                clip = true
            }.drawBehind { drawRect(setupColor(halos, step)) })
            Box(Modifier.size(188.dp).graphicsLayer {
                val (index, fraction) = setupStep(step)
                rotationZ = (spin?.value ?: 0f) + index * 24f + fraction * 24f
                shape = if (step == null) settled else BrinkMorphShape(morphs[index], fraction)
                clip = true
            }.drawBehind { drawRect(setupColor(accents, step)) })
            covers.forEachIndexed { index, show ->
                val shape = onboardingPickShape(index).toShape()
                Box(Modifier.size(52.dp).graphicsLayer {
                    val left = 1f - gather.value
                    val angle = 2.0 * PI * index / covers.size + Math.toRadians((spin?.value ?: 0f).toDouble())
                    val radius = 118.dp.toPx() * left
                    translationX = cos(angle).toFloat() * radius
                    translationY = sin(angle).toFloat() * radius
                    scaleX = left
                    scaleY = left
                    alpha = left
                    rotationZ = (if (index % 2 == 0) 18f else -18f) * gather.value
                    this.shape = shape
                    clip = true
                }.background(Color.White)) {
                    if (show.artworkUrl.isBlank()) {
                        Image(painterResource(show.artwork), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        val context = LocalContext.current
                        val model = remember(context, show.artworkUrl) {
                            ImageRequest.Builder(context).data(show.artworkUrl).size(BrinkArtworkSizing.LIBRARY_BUCKET).build()
                        }
                        AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
            }
            Box(Modifier.graphicsLayer {
                // A slow breath while waiting, then the pop as the covers land.
                val breath = step?.let { sin(it.value * 2f * PI.toFloat()) * .025f } ?: 0f
                scaleX = pop.value + breath
                scaleY = pop.value + breath
            }) { BrinkAppMark(96.dp) }
        }
        Text(stringResource(R.string.brink_onboarding_setup), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = TextAlign.Center)
        SetupProgressOrStart(offerStart, onStart = { finish() })
    }
}

/** The expressive loading indicator, then "Start listening" if onboarding hasn't moved on by itself. */
@Composable
private fun SetupProgressOrStart(offerStart: Boolean, onStart: () -> Unit) {
    Box(Modifier.heightIn(min = 56.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (!offerStart) BrinkLoadingIndicator()
        AnimatedVisibility(offerStart, enter = fadeIn() + scaleIn(initialScale = .9f)) {
            OnboardingContinue(label = stringResource(R.string.brink_onboarding_start), onClick = onStart)
        }
    }
}

/** The current shape index and how far it has morphed into the next, holding each shape before it morphs. */
private fun setupStep(step: State<Float>?): Pair<Int, Float> {
    val value = step?.value ?: return 0 to 0f
    val index = floor(value).toInt().mod(SetupShapes.size)
    val local = value - floor(value)
    val fraction = FastOutSlowInEasing.transform(((local - SetupHold) / (1f - SetupHold)).coerceIn(0f, 1f))
    return index to fraction
}

private fun setupColor(colors: List<Color>, step: State<Float>?): Color {
    val (index, fraction) = setupStep(step)
    return lerp(colors[index], colors[(index + 1) % colors.size], fraction)
}

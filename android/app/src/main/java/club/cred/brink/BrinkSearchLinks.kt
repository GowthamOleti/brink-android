@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.net.URI

/** What a pasted link names; see [BrinkViewModel.previewLink]. */
internal sealed interface BrinkLinkPreview {
    data class Ready(val show: Show, val feedUrl: String, val following: Boolean, val youtube: Boolean) : BrinkLinkPreview
    data class NeedsPassword(val feedUrl: String) : BrinkLinkPreview
    data class YouTubeFailed(val failure: BrinkYouTubeCatalog.LookupFailure) : BrinkLinkPreview
    data object NotFollowable : BrinkLinkPreview
    data object Unreachable : BrinkLinkPreview
}

/** A search query read as a link: the link to preview, and whether it owns the results (iOS `feedLinkOwnsResults`). */
internal data class BrinkSearchLink(val link: String, val youtube: Boolean, val explicit: Boolean)

internal fun brinkSearchLink(query: String): BrinkSearchLink? {
    BrinkYouTubeFeedUrl.linkFromSearchInput(query)?.let { return BrinkSearchLink(it, youtube = true, explicit = true) }
    if (!BrinkSearchLinkQuery.isLinkLike(query)) return null
    val link = BrinkFeedUrlPolicy.normalize(query) ?: return null
    return BrinkSearchLink(link, youtube = false, explicit = BrinkSearchLinkQuery.isExplicit(query))
}

private const val TICKER_HOLD_MS = 2_600L
private const val TICKER_ROUNDS = 2

/**
 * The empty search field's placeholder, flipping through what the field takes: "Search for shows", "Add RSS link",
 * "Add YouTube link" (iOS `BrinkSearchPlaceholderTicker`). One coroutine runs only while this is composed; screen
 * readers hear the phrases as one sentence. With animations off, or on a constrained phone, it fades instead of rolling.
 */
@Composable
internal fun BrinkSearchTicker(modifier: Modifier = Modifier) {
    val phrases = listOf(stringResource(R.string.brink_search_ticker_shows), stringResource(R.string.brink_search_ticker_rss),
        stringResource(R.string.brink_search_ticker_youtube))
    val spoken = stringResource(R.string.brink_search_ticker_spoken)
    val rolls = rememberBrinkDeviceProfile().decorativeEffects
    var index by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        // Two rounds, then it rests on "Search for shows". Rolling for as long as Discover stayed open drew frames
        // every 2.6 s, each one re-recording the bottom bar's blur of the page.
        while (index < phrases.size * TICKER_ROUNDS) {
            delay(TICKER_HOLD_MS)
            index++
        }
    }
    AnimatedContent(targetState = index, modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        transitionSpec = {
            if (rolls) (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut())
            else fadeIn() togetherWith fadeOut()
        }, label = "search-ticker") { shown ->
        Text(phrases[shown % phrases.size], maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Pasting a feed or YouTube link into Search and getting the show, with Add, or Open when it is already followed
 * (iOS `SearchFeedLinkPreview` / `SearchYouTubeLinkPreview`). The link is read once the text has sat still for
 * [settleDelayMs], so a link typed by hand is not fetched at every pause. An explicit link owns the results and shows
 * its loading and failures; a bare dotted word ("radiolab.org") may be a show's name, so its card appears only once it
 * finds a show and the ordinary results stay underneath.
 */
@Composable
internal fun BrinkSearchLinkCard(link: BrinkSearchLink, model: BrinkViewModel, onOpen: (String) -> Unit,
    modifier: Modifier = Modifier, settleDelayMs: Long = 800L) {
    val feedback = LocalBrinkFeedback.current
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    var attempt by remember(link) { mutableIntStateOf(0) }
    var preview by remember(link) { mutableStateOf<BrinkLinkPreview?>(null) }
    var adding by remember(link) { mutableStateOf(false) }
    var addFailure by remember(link) { mutableStateOf<String?>(null) }
    var passwordFeed by remember(link) { mutableStateOf<String?>(null) }
    var rejected by remember(link) { mutableStateOf(false) }
    val saveFailed = stringResource(R.string.brink_link_save_failed)
    val unreachable = stringResource(if (offline) R.string.brink_link_offline else R.string.brink_link_unreachable)
    LaunchedEffect(link, attempt) {
        if (attempt == 0) delay(settleDelayMs)
        val result = model.previewLink(link.link)
        // A second 401 after signing in means the saved username or password is wrong.
        rejected = attempt > 0 && result is BrinkLinkPreview.NeedsPassword && rejected
        preview = result
    }
    val retry: () -> Unit = { addFailure = null; preview = null; attempt++ }
    LaunchedEffect(adding) {
        val ready = preview as? BrinkLinkPreview.Ready
        if (!adding || ready == null) return@LaunchedEffect
        try {
            val id = model.followLink(ready)
            feedback(BrinkHaptic.Confirm)
            onOpen(id)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: BrinkYouTubeCatalog.LookupException) { addFailure = null; preview = BrinkLinkPreview.YouTubeFailed(failure.failure) }
        catch (_: BrinkFeedAuthRequired) { retry() }
        catch (failure: Exception) { addFailure = if (failure is BrinkUserFailure) saveFailed else unreachable }
        finally { adding = false }
    }
    Column(modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        when (val current = preview) {
            null -> if (link.explicit) LinkSkeleton(if (link.youtube) R.string.brink_link_finding_youtube else R.string.brink_link_finding_show)
            is BrinkLinkPreview.Ready -> {
                LinkShowCard(current, adding,
                    onAction = {
                        if (current.following) { feedback(BrinkHaptic.Press); onOpen(current.show.id) }
                        else if (!adding) { feedback(BrinkHaptic.Press); addFailure = null; adding = true }
                    })
                addFailure?.let { LinkNotice(BrinkSymbols.Schedule, stringResource(
                    if (current.youtube) R.string.brink_youtube_add_failed else R.string.brink_link_add_failed), it) }
            }
            is BrinkLinkPreview.NeedsPassword -> if (link.explicit) LinkNotice(BrinkSymbols.Lock,
                stringResource(R.string.brink_feed_password_required),
                stringResource(if (rejected) R.string.brink_feed_password_rejected else R.string.brink_feed_password_required_body),
                stringResource(R.string.brink_feed_password_sign_in)) { passwordFeed = current.feedUrl }
            is BrinkLinkPreview.YouTubeFailed -> {
                val failure = current.failure
                val canRetry = failure != BrinkYouTubeCatalog.LookupFailure.NotFound && failure != BrinkYouTubeCatalog.LookupFailure.DailyLimit
                LinkNotice(if (failure == BrinkYouTubeCatalog.LookupFailure.DailyLimit) BrinkSymbols.Schedule else BrinkSymbols.PlayCircleOutline,
                    stringResource(if (failure == BrinkYouTubeCatalog.LookupFailure.DailyLimit) R.string.brink_youtube_daily_limit_title
                        else R.string.brink_youtube_load_failed),
                    stringResource(youTubeMessage(failure, offline)),
                    if (canRetry) stringResource(R.string.brink_ui_retry_942087) else null, retry)
            }
            BrinkLinkPreview.NotFollowable -> if (link.explicit) LinkNotice(BrinkSymbols.Link,
                stringResource(R.string.brink_link_add_failed), stringResource(R.string.brink_link_not_followable))
            BrinkLinkPreview.Unreachable -> if (link.explicit) LinkNotice(BrinkSymbols.CloudOff,
                stringResource(R.string.brink_link_add_failed), unreachable, stringResource(R.string.brink_ui_retry_942087), retry)
        }
    }
    passwordFeed?.let { feed ->
        BrinkFeedPasswordDialog(feed, model, onDismiss = { passwordFeed = null }, onSaved = {
            passwordFeed = null
            rejected = true
            preview = null
            attempt++
        })
    }
}

@StringRes
private fun youTubeMessage(failure: BrinkYouTubeCatalog.LookupFailure, offline: Boolean): Int = when (failure) {
    BrinkYouTubeCatalog.LookupFailure.DailyLimit -> R.string.brink_youtube_daily_limit
    BrinkYouTubeCatalog.LookupFailure.RateLimited -> R.string.brink_youtube_rate_limited
    BrinkYouTubeCatalog.LookupFailure.InProgress -> R.string.brink_youtube_in_progress
    BrinkYouTubeCatalog.LookupFailure.NotFound -> R.string.brink_youtube_not_found
    BrinkYouTubeCatalog.LookupFailure.Unavailable -> if (offline) R.string.brink_youtube_offline else R.string.brink_youtube_unavailable_now
}

@Composable
private fun LinkShowCard(preview: BrinkLinkPreview.Ready, adding: Boolean, onAction: () -> Unit) {
    val show = preview.show
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp)) {
        Row(Modifier.padding(BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
            verticalAlignment = Alignment.CenterVertically) {
            Cover(show.artwork, size = 88.dp, artworkUrl = show.artworkUrl, cornerRadius = 12.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                if (preview.youtube) Text(stringResource(R.string.brink_link_youtube_badge), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(show.title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (show.publisher.isNotBlank() && show.publisher != show.title) Text(show.publisher,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(BrinkSpacing.space50))
                val label = stringResource(when {
                    preview.following -> R.string.brink_link_open
                    adding -> R.string.brink_link_adding
                    else -> R.string.brink_link_add
                })
                if (preview.following) FilledTonalButton(onClick = onAction, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.semantics { contentDescription = "$label, ${show.title}" }) { Text(label) }
                else Button(onClick = onAction, enabled = !adding, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.semantics { contentDescription = "$label, ${show.title}" }) {
                    if (!adding) { Icon(BrinkSymbols.Add, null); Spacer(Modifier.width(BrinkSpacing.space50)) }
                    Text(label)
                }
            }
        }
    }
}

/** A quiet preview of the result's shape; nothing animates while the link is read. */
@Composable
private fun LinkSkeleton(@StringRes label: Int) {
    val description = stringResource(label)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp).clearAndSetSemantics { contentDescription = description }) {
        Row(Modifier.padding(BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(Modifier.size(88.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest) {}
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                BrinkSkeletonLine(.8f, 12.dp)
                BrinkSkeletonLine(.55f, 9.dp)
                BrinkSkeletonLine(.25f, 24.dp)
            }
        }
    }
}

@Composable
private fun LinkNotice(icon: ImageVector, title: String, message: String, action: String? = null, onAction: () -> Unit = {}) {
    val (container, ink) = brinkPastelPair(BrinkEmptyStyle.Search.pastel)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(BrinkSpacing.space150), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
            verticalAlignment = Alignment.CenterVertically) {
            BrinkShapedIcon(icon, BrinkEmptyStyle.Search.shape, container, ink, size = 44.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (action != null) TextButton(onClick = onAction, shapes = ButtonDefaults.shapes()) { Text(action) }
            }
        }
    }
}

/** Username and password for a password-protected feed, kept on this phone (iOS `brinkFeedPasswordPrompt`). */
@Composable
internal fun BrinkFeedPasswordDialog(feedUrl: String, model: BrinkViewModel, onDismiss: () -> Unit, onSaved: () -> Unit) {
    var username by rememberSaveable(feedUrl) { mutableStateOf("") }
    var password by remember(feedUrl) { mutableStateOf("") }
    var saving by remember(feedUrl) { mutableStateOf(false) }
    var failed by remember(feedUrl) { mutableStateOf(false) }
    val host = remember(feedUrl) { runCatching { URI(feedUrl).host }.getOrNull().orEmpty() }
    LaunchedEffect(saving) {
        if (!saving) return@LaunchedEffect
        try { model.saveFeedPassword(feedUrl, username.trim(), password); onSaved() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finally { saving = false }
    }
    val canSave = username.isNotBlank() && password.isNotEmpty() && !saving
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_feed_password_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Text(stringResource(R.string.brink_feed_password_body, host), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(username, { username = it.take(512) }, singleLine = true,
                    label = { Text(stringResource(R.string.brink_feed_password_username)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false), shape = brinkInputShape())
                OutlinedTextField(password, { password = it.take(512) }, singleLine = true,
                    label = { Text(stringResource(R.string.brink_feed_password_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), shape = brinkInputShape())
                if (failed) Text(stringResource(R.string.brink_feed_password_not_saved), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { failed = false; saving = true }, enabled = canSave, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_feed_password_sign_in))
        } },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

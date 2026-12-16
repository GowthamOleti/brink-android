@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** iPhone "Learn the App" topics (LearnTheAppCatalog), written for what Android does. */
internal object BrinkLearnCatalog {
    data class Topic(val title: Int, val body: Int, val icon: ImageVector)
    val topics: List<Topic> by lazy { listOf(
        Topic(R.string.brink_p15_ex_topic_home, R.string.brink_p15_ex_topic_home_body, BrinkSymbols.Inbox),
        Topic(R.string.brink_p15_ex_topic_up_next, R.string.brink_p15_ex_topic_up_next_body, BrinkSymbols.UpNext),
        Topic(R.string.brink_p15_ex_topic_library, R.string.brink_p15_ex_topic_library_body, BrinkSymbols.LibraryMusic),
        Topic(R.string.brink_p15_ex_topic_search, R.string.brink_p15_ex_topic_search_body, BrinkSymbols.Search),
        Topic(R.string.brink_p15_ex_topic_profile, R.string.brink_p15_ex_topic_profile_body, BrinkSymbols.Person),
        Topic(R.string.brink_p15_ex_topic_show, R.string.brink_p15_ex_topic_show_body, BrinkSymbols.Podcasts),
        Topic(R.string.brink_p15_ex_topic_episode, R.string.brink_p15_ex_topic_episode_body, BrinkSymbols.Description),
        Topic(R.string.brink_p15_ex_topic_player, R.string.brink_p15_ex_topic_player_body, BrinkSymbols.PlayCircle),
        Topic(R.string.brink_p15_ex_topic_actions, R.string.brink_p15_ex_topic_actions_body, BrinkSymbols.Star),
        Topic(R.string.brink_p15_ex_topic_downloads, R.string.brink_p15_ex_topic_downloads_body, BrinkSymbols.Download),
        Topic(R.string.brink_p15_ex_topic_transcripts, R.string.brink_p15_ex_topic_transcripts_body, BrinkSymbols.Subtitles),
    ) }

    /** What's New for this release, newest first. */
    val whatsNew: List<Pair<Int, Int>> = listOf(
        R.string.brink_p15_ex_new_1_title to R.string.brink_p15_ex_new_1_body,
        R.string.brink_p15_ex_new_2_title to R.string.brink_p15_ex_new_2_body,
        R.string.brink_p15_ex_new_3_title to R.string.brink_p15_ex_new_3_body,
        R.string.brink_p15_ex_new_4_title to R.string.brink_p15_ex_new_4_body,
    )

    /** The unread dot shows until What's New has been opened on this version. */
    fun whatsNewUnread(seenVersion: String, version: String): Boolean = seenVersion != version
}

/** Settings › Help › Learn Brink: walkthrough, Learn the app and What's New. */
@Composable
internal fun BrinkHelpLearnSection() {
    val context = LocalContext.current.applicationContext
    val experience by rememberBrinkExperience()
    var walkthrough by rememberSaveable { mutableStateOf(false) }
    var learn by rememberSaveable { mutableStateOf(false) }
    var whatsNew by rememberSaveable { mutableStateOf(false) }
    val version = BuildConfig.VERSION_NAME
    BrinkSettingsSection(stringResource(R.string.brink_p15_ex_learn_section)) {
        BrinkSettingsAction(stringResource(R.string.brink_p15_ex_walk_help), stringResource(R.string.brink_p15_ex_walk_help_detail),
            BrinkSymbols.AutoAwesome) { walkthrough = true }
        BrinkSettingsAction(stringResource(R.string.brink_p15_ex_learn), stringResource(R.string.brink_p15_ex_learn_detail),
            BrinkSymbols.TipsAndUpdates) { learn = true }
        val unread = BrinkLearnCatalog.whatsNewUnread(experience.whatsNewSeen, version)
        Box {
            BrinkSettingsAction(stringResource(R.string.brink_p15_ex_whats_new), stringResource(R.string.brink_p15_ex_whats_new_detail, version),
                BrinkSymbols.NotificationsActive) {
                whatsNew = true
                BrinkExperience.update(context) { it.copy(whatsNewSeen = version) }
            }
            if (unread) {
                val unreadLabel = stringResource(R.string.brink_p15_ex_whats_new_unread)
                Box(Modifier.align(Alignment.CenterEnd).padding(end = BrinkSpacing.space600)
                    .size(10.dp).background(MaterialTheme.colorScheme.onSurface, CircleShape)
                    .semantics { contentDescription = unreadLabel })
            }
        }
    }
    if (walkthrough) BrinkOnboardingWalkthrough { walkthrough = false }
    if (learn) BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_ex_learn), { learn = false }, headerIcon = BrinkSymbols.TipsAndUpdates) { _ ->
        BrinkLearnCatalog.topics.forEachIndexed { index, topic ->
            item(key = "learn-${topic.title}") { BrinkLearnCard(topic.icon, stringResource(topic.title), stringResource(topic.body), index) }
        }
    }
    if (whatsNew) BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_ex_whats_new), { whatsNew = false }, headerIcon = BrinkSymbols.AutoAwesome) { _ ->
        item(key = "whats-new-version") {
            Text(stringResource(R.string.brink_p15_ex_whats_new_detail, version), Modifier.padding(horizontal = BrinkSpacing.space300,
                vertical = BrinkSpacing.space100), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        BrinkLearnCatalog.whatsNew.forEachIndexed { index, (title, body) ->
            item(key = "whats-new-$title") { BrinkLearnCard(BrinkSymbols.AutoAwesome, stringResource(title), stringResource(body), index + 2) }
        }
    }
}

@Composable
private fun BrinkLearnCard(icon: ImageVector, title: String, body: String, accent: Int) {
    val (fill, ink) = brinkPastelPair(accent)
    Surface(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            BrinkShapedIcon(icon, MaterialShapes.Cookie9Sided, fill, ink, size = 40.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                Text(title, style = MaterialTheme.typography.titleMediumEmphasized)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

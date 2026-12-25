package club.cred.brink

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.gestures.scrollBy
import java.text.Normalizer
import kotlinx.coroutines.delay

/**
 * Settings search (iPhone 12-12): every query word must hit the same category, in its title, summary or the terms
 * people actually type ("too quiet", "free space", "random order", "wifi"). Words of four letters or more tolerate one
 * typo (two from eight letters). Results rank by how strongly the title matches.
 */
internal object BrinkSettingsSearch {
    /** English synonyms per category; localized titles and summaries are matched as well. */
    val terms: Map<BrinkSettingsCategory, String> = mapOf(
        BrinkSettingsCategory.AdSkipping to "ad skipping sponsors advertising promotion commercial skip fingerprint repeat",
        BrinkSettingsCategory.Bookmarks to "bookmarks save clips moments notes review recall",
        BrinkSettingsCategory.General to "audio speed rate sound too quiet louder volume skip intervals forward back seconds voice boost trim silence",
        BrinkSettingsCategory.Playback to "autoplay continue when up next ends keep playing rewind resume flip pause sleep timer bedtime chapters player mark as played",
        BrinkSettingsCategory.Transcripts to "transcript transcripts transcription cloud captions lyrics read along spoilers explicit words profanity swearing censor wifi wi-fi mobile data prepare chapters delete saved suggest shows",
        BrinkSettingsCategory.UpNext to "up next queue shuffle always shuffle random order swipe tap to play keep played",
        BrinkSettingsCategory.HomeSections to "home startup start page launch open brink to continue listening recommendations update preferences interests topics carousel simple mode simplify layout standard cards up next starred expected releases schedule",
        BrinkSettingsCategory.Notifications to "notifications alerts new episodes badges",
        BrinkSettingsCategory.Appearance to "appearance look and feel haptic haptics vibration vibrate feedback accessibility motion widgets shortcuts theme dark light mode colours colors icon artwork navigation bottom bar text size",
        BrinkSettingsCategory.Inbox to "inbox tap episode title archived releases from missing episodes daily limit episodes per show window priority hide shows filters group genre search pills",
        BrinkSettingsCategory.Language to "language region locale country translation discover search",
        BrinkSettingsCategory.Storage to "storage free space clear temporary files cache disk wifi wi-fi mobile data cellular metered stream",
        BrinkSettingsCategory.AutoArchive to "auto archive archive played inactive automation automations rules cleanup",
        BrinkSettingsCategory.AutoDownload to "downloads automatic downloads download on follow wifi wi-fi mobile data automation automations rules offline",
        BrinkSettingsCategory.AutoAdd to "auto add up next new episodes automation automations rules automatic queue limit",
        BrinkSettingsCategory.Headphones to "headphones bluetooth buttons double tap earbuds car remote",
        BrinkSettingsCategory.ImportExport to "import export opml backup restore move transfer pocket casts apple podcasts google drive screenshots photos",
        BrinkSettingsCategory.Privacy to "privacy policy data analytics",
        BrinkSettingsCategory.Advanced to "advanced debug diagnostics developer",
        BrinkSettingsCategory.Help to "help support feedback shake contact faq",
        BrinkSettingsCategory.About to "about version licenses open source",
    )

    private val accents = Regex("\\p{M}+")
    private val punctuation = Regex("[-‐’']")
    private val separator = Regex("[^\\p{L}\\p{N}]+")
    fun fold(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        .replace(accents, "").replace(punctuation, "")

    private fun words(text: String): List<String> = fold(text).split(separator).filter { it.isNotEmpty() }

    internal fun withinTypo(query: String, candidate: String): Boolean {
        if (query.length < 4 || candidate.length < 4) return false
        val allowed = if (query.length >= 8) 2 else 1
        if (kotlin.math.abs(query.length - candidate.length) > allowed) return false
        return distance(query, candidate) <= allowed
    }

    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = current
        }
        return previous[b.length]
    }

    /** 0 means no match. Title: exact 140, prefix 100, typo 60; other text: 70, 45, 20, as on iPhone. */
    private fun wordScore(word: String, title: List<String>, other: List<String>): Int {
        fun score(pool: List<String>, exact: Int, prefix: Int, typo: Int): Int = when {
            pool.any { it == word } -> exact
            pool.any { it.startsWith(word) } -> prefix
            pool.any { withinTypo(word, it) } -> typo
            else -> 0
        }
        return maxOf(score(title, 140, 100, 60), score(other, 70, 45, 20))
    }

    fun score(query: String, title: String, other: String, page: String = ""): Int {
        val q = words(query)
        if (q.isEmpty()) return 0
        val titleWords = words(title)
        val otherWords = words(other)
        // A page name can qualify a row ("appearance dark"), but cannot match every row by itself.
        val pageWords = if (page.isBlank()) emptyList() else words(page)
        var total = 0
        for (word in q) {
            val hit = wordScore(word, titleWords, otherWords)
            if (hit == 0 && wordScore(word, emptyList(), pageWords) == 0) return 0
            total += hit
        }
        if (total == 0) return 0
        val folded = fold(query).trim()
        val foldedTitle = fold(title)
        total += when {
            foldedTitle == folded -> 500
            foldedTitle.startsWith(folded) -> 320
            folded in foldedTitle -> 240
            else -> 0
        }
        return total
    }

    /** Categories matching every word of [query], best first. [text] supplies the localized title and summary. */
    fun matching(query: String, text: (BrinkSettingsCategory) -> Pair<String, String>,
        extra: (BrinkSettingsCategory) -> String = { "" }): List<BrinkSettingsCategory> =
        BrinkSettingsCategory.entries.mapNotNull { category ->
            val (title, summary) = text(category)
            val score = score(query, title, listOf(summary, terms[category].orEmpty(), extra(category)).joinToString(" "))
            if (score > 0) category to score else null
        }.sortedWith(compareByDescending<Pair<BrinkSettingsCategory, Int>> { it.second }.thenBy { it.first.ordinal }).map { it.first }
}

/** One searchable setting: the page it lives on, the row's own title, and English words people type for it. */
internal data class BrinkSettingsEntry(val category: BrinkSettingsCategory, @StringRes val title: Int, val terms: String = "")

/**
 * iPhone settings search depth (HomeSettingsSheet): individual settings, not only pages. A result names its page;
 * opening it scrolls to the row and highlights it ([LocalBrinkSettingsHighlight]).
 */
internal object BrinkSettingsIndex {
    private fun e(category: BrinkSettingsCategory, @StringRes title: Int, terms: String = "") = BrinkSettingsEntry(category, title, terms)
    val entries: List<BrinkSettingsEntry> by lazy { listOf(
        e(BrinkSettingsCategory.Language, R.string.brink_ui_app_language_b8352b, "language locale translation"),
        e(BrinkSettingsCategory.Language, R.string.brink_ui_discover_and_search_region_7c735e, "region country discover search charts"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_app_icon_56244b, "app icon launcher"),
        e(BrinkSettingsCategory.HomeSections, R.string.brink_p15_open_brink_to, "start page launch tab first screen open on"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_p15_ex_tap_title, "tap episode title row click open details play download"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_p15_ex_tap_everywhere, "inbox search shows tap everywhere"),
        e(BrinkSettingsCategory.General, R.string.brink_ui_skip_forward_328404, "jump ahead seconds skip interval fast forward"),
        e(BrinkSettingsCategory.General, R.string.brink_ui_skip_back_2876c1, "jump back rewind seconds skip interval"),
        e(BrinkSettingsCategory.General, R.string.brink_ui_trim_silence_f521df, "skip silence remove pauses gaps"),
        e(BrinkSettingsCategory.General, R.string.brink_ui_voice_boost_331120, "too quiet louder volume dialogue clarity"),
        e(BrinkSettingsCategory.General, R.string.brink_ui_playback_speed_afec2b, "speed rate faster slower tempo"),
        e(BrinkSettingsCategory.General, R.string.brink_p15_un_apply_all, "apply playback defaults all shows"),
        e(BrinkSettingsCategory.General, R.string.brink_p15_un_reset, "reset all podcast overrides"),
        e(BrinkSettingsCategory.Playback, R.string.brink_ui_follow_shows_you_play_9e9079, "automatically follow shows play"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_p15_au_alerts, "new releases alerts bell"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_p15_au_badge, "launcher dot count"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_p15_au_digest, "daily digest morning expected releases"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_p15_au_system_notifications, "android system notifications permission"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_p15_au_lock_scrub, "seek progress lock screen scrub"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_p15_au_legacy_bluetooth, "car older bluetooth metadata"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_media_action_order_8d5fb9, "order notification buttons"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_skip_buttons_28df8f, "media skip controls"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_p15_au_hide_played, "hide played archived"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_p15_au_open_browser, "links default web browser"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_ui_apply_to_existing_podcasts_2d6c96, "apply existing shows list display"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_manual_cleanup_6121ee, "cleanup free space downloaded files"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_add_imported_files_to_up_next_7c4b98, "imported audio files enqueue"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_delete_files_after_playing_08581d, "delete local files after playing"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_show_refresh_progress_f613ac, "refresh progress notification"),
        e(BrinkSettingsCategory.Storage, R.string.brink_p15_dl_leftovers, "leftover files reclaim space"),
        e(BrinkSettingsCategory.UpNext, R.string.brink_p15_un_keep_played, "keep played earlier group"),
        e(BrinkSettingsCategory.UpNext, R.string.brink_p15_un_toolbar, "selection toolbar actions"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_compact_player_widget_e7253b, "widget small player"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_wide_player_widget_78fe71, "widget wide player"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_widget_record_label, "record vinyl turntable widget"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_recently_played_71592f, "history widget recent"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_widget_actions_label, "quick actions widget"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_resume_listening_shortcut_b66613, "launcher resume listening shortcut"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_downloads_shortcut_2ad5eb, "launcher shortcut downloads"),
        e(BrinkSettingsCategory.Transcripts, R.string.brink_p15_tr_suggest, "suggest show transcript request"),
        e(BrinkSettingsCategory.About, R.string.brink_ui_brink_website_80e4fa, "brink website homepage"),
        // Playback
        e(BrinkSettingsCategory.AdSkipping, R.string.brink_p15_au_ad_chime, "ad skipped sound tone chime"),
        e(BrinkSettingsCategory.Playback, R.string.brink_p15_au_bedtime_reminder, "sleep timer bedtime reminder night"),
        e(BrinkSettingsCategory.Playback, R.string.brink_p15_rewind_right_away, "immediate rewind resume"),
        e(BrinkSettingsCategory.Playback, R.string.brink_p15_rewind_after_30_minutes, "rewind after half hour"),
        e(BrinkSettingsCategory.Playback, R.string.brink_p15_rewind_more_than_a_day, "rewind next day"),
        e(BrinkSettingsCategory.Playback, R.string.brink_playback_autoplay, "continue when up next ends autoplay keep playing next episode"),
        e(BrinkSettingsCategory.Playback, R.string.brink_ui_open_player_when_playback_starts_ca2fcc, "open player full screen on play auto open"),
        e(BrinkSettingsCategory.Playback, R.string.brink_ui_keep_screen_awake_4a6be3, "screen on stay awake display sleep lock"),
        e(BrinkSettingsCategory.Playback, R.string.brink_ui_adjust_remaining_time_025558, "time left speed remaining duration"),
        e(BrinkSettingsCategory.Playback, R.string.brink_playback_notifications, "duck interruptions navigation directions other apps sounds volume"),
        e(BrinkSettingsCategory.AdSkipping, R.string.brink_repeat_ads, "detect repeated ads fingerprint downloaded audio"),
        e(BrinkSettingsCategory.AdSkipping, R.string.brink_publisher_ad_auto, "ads adverts sponsor skip ads"),
        e(BrinkSettingsCategory.Playback, R.string.brink_p15_rewind_on_resume, "rewind resume go back when resuming"),
        e(BrinkSettingsCategory.Playback, R.string.brink_fliptopause, "flip face down pause"),
        e(BrinkSettingsCategory.Bookmarks, R.string.brink_autobookmarks, "automatic bookmark transcript highlights"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_livealerts, "live podcast stream alerts"),
        e(BrinkSettingsCategory.Bookmarks, R.string.brink_p15_one_tap_bookmark, "bookmark quick save moment clip"),
        e(BrinkSettingsCategory.Bookmarks, R.string.brink_p15_bookmark_chime, "bookmark sound tone chime"),
        e(BrinkSettingsCategory.Playback, R.string.brink_p15_mark_as_played, "finished complete played threshold"),
        // Transcripts
        e(BrinkSettingsCategory.Transcripts, R.string.brink_p15_tr_cloud, "cloud transcripts captions subtitles text"),
        e(BrinkSettingsCategory.Transcripts, R.string.brink_p15_tr_prepare, "prepare chapters transcript generate"),
        e(BrinkSettingsCategory.Transcripts, R.string.brink_p15_tr_show_default, "open transcript default captions"),
        e(BrinkSettingsCategory.Transcripts, R.string.brink_p15_tr_wifi, "wifi wi-fi mobile data transcripts"),
        e(BrinkSettingsCategory.Transcripts, R.string.brink_p15_tr_spoilers, "spoilers hide ahead"),
        e(BrinkSettingsCategory.Transcripts, R.string.brink_p15_tr_explicit, "swearing profanity explicit censor"),
        e(BrinkSettingsCategory.Transcripts, R.string.brink_p15_tr_delete, "delete saved transcripts free space"),
        // Up Next
        e(BrinkSettingsCategory.UpNext, R.string.brink_p15_ex_tap_up_next, "tap to play queue tap open details"),
        e(BrinkSettingsCategory.UpNext, R.string.brink_settings_right_swipe, "swipe play next play last queue gesture"),
        e(BrinkSettingsCategory.UpNext, R.string.brink_p15_swipe_left_edge, "full swipe archive mark played gesture"),
        e(BrinkSettingsCategory.UpNext, R.string.brink_label_shuffle_up_next, "random order shuffle mix"),
        e(BrinkSettingsCategory.UpNext, R.string.brink_p15_ex_compact, "compact smaller dense cards rows"),
        // Home sections
        e(BrinkSettingsCategory.HomeSections, R.string.brink_settings_update_preferences, "interests topics recommendations personalise"),
        e(BrinkSettingsCategory.HomeSections, R.string.brink_p15_home_layout, "simple mode standard layout simplify"),
        e(BrinkSettingsCategory.HomeSections, R.string.brink_inbox_featured_episodes, "carousel featured top cards hero"),
        e(BrinkSettingsCategory.HomeSections, R.string.brink_p15_carousel_cards, "carousel card count limit"),
        e(BrinkSettingsCategory.HomeSections, R.string.brink_p15_carousel_source, "carousel new episodes starred up next"),
        e(BrinkSettingsCategory.HomeSections, R.string.brink_ui_continue_listening_7d9d58, "resume in progress unfinished"),
        e(BrinkSettingsCategory.HomeSections, R.string.brink_p15_expected_card, "expected releases schedule upcoming"),
        e(BrinkSettingsCategory.HomeSections, R.string.brink_p15_ex_show_all_sections, "restore reset hidden sections"),
        // Notifications
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_new_episode_actions_3444c8, "alert buttons new episode notification"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_daily_listening_reminder_30166c, "reminder daily nudge habit"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_reminder_time_3e7cfd, "reminder time hour"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_sound_and_vibration_849ea0, "ringtone vibrate silent alert sound"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_artwork_on_lock_screen_4a1f38, "lock screen artwork cover image"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_hide_notification_when_paused_cd33a3, "media notification paused dismiss"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_custom_media_actions_179a2c, "media buttons notification controls lock screen"),
        e(BrinkSettingsCategory.Notifications, R.string.brink_ui_show_played_episodes_in_the_car_50706b, "android auto car played"),
        // Appearance
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_theme_efb52e, "dark mode light mode night theme"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_dark_up_next_f0c399, "dark queue up next black"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_refresh_all_artwork_d6b982, "artwork images covers reload"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_wallpaper_colours_for_widgets_585c30, "widget colours colors material you"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_ui_show_archived_episodes_3ddea7, "archived hidden episodes library"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_ui_haptic_feedback_153d8b, "vibration vibrate haptics taps"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_a11y_high_contrast, "accessibility high contrast low vision"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_a11y_bold_text, "accessibility font weight bold text readability"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_a11y_manual_transcript, "accessibility transcript auto scroll follow playback"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_a11y_extended_undo, "accessibility undo timeout time to act"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_a11y_system, "accessibility talkback switch access magnification font size larger text screen reader"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_p15_ex_reduce, "motion animation reduce motion accessibility calm"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_voice_glow, "voice glow player strip light audio artwork"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_p15_ex_minimise, "tab bar navigation bar hide scroll bottom bar"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_p15_ex_sounds, "sounds chime tone audio feedback"),
        e(BrinkSettingsCategory.Appearance, R.string.brink_p15_ex_compact, "compact smaller dense cards rows"),
        // Inbox
        e(BrinkSettingsCategory.Inbox, R.string.brink_ui_episode_row_button_a28a06, "row button play download primary"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_label_group, "inbox grouping day show genre"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_label_sort, "inbox order newest oldest shortest longest"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_settings_filter_start, "inbox default opening filter"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_settings_filter_first, "inbox pin first filter"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_label_releases_from, "window days releases since"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_p15_episodes_per_show, "daily limit releases per day"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_p15_show_limits, "episodes per show limit cap"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_label_length_genre_filters, "filter length genre pills"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_ui_sort_episodes_53f86c, "order newest oldest sort"),
        e(BrinkSettingsCategory.Inbox, R.string.brink_ui_group_episodes_8c107f, "group seasons episodes"),
        // Storage
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_fix_downloads_81b6c2, "repair broken missing downloads"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_downloads_on_mobile_data_4fc46f, "cellular metered mobile data"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_warn_before_streaming_on_mobile_data_82cc9c, "cellular warning streaming data"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_clear_streaming_cache_21235b, "free space cache temporary"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_clear_artwork_cache_6b5bf3, "free space images cache"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_save_new_downloads_to_44c992, "sd card location folder storage"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_refresh_podcasts_in_the_background_c4f150, "background refresh update feeds"),
        e(BrinkSettingsCategory.Storage, R.string.brink_ui_play_video_as_audio_f933ea, "video audio only"),
        // Auto archive
        e(BrinkSettingsCategory.AutoArchive, R.string.brink_ui_archive_played_episodes_1f3ea4, "cleanup finished archive"),
        e(BrinkSettingsCategory.AutoArchive, R.string.brink_ui_archive_inactive_episodes_0140ff, "old unplayed cleanup"),
        e(BrinkSettingsCategory.AutoArchive, R.string.brink_archive_unfinished_on_switch_title, "unfinished same show play switch archive"),
        e(BrinkSettingsCategory.AutoArchive, R.string.brink_archive_unfinished_24h_title, "unfinished 24 hours timer archive"),
        e(BrinkSettingsCategory.AutoArchive, R.string.brink_ui_include_liked_episodes_b4c1bc, "liked favourites archive"),
        // Downloads
        e(BrinkSettingsCategory.AutoDownload, R.string.brink_ui_automatic_downloads_349326, "auto download new episodes offline"),
        e(BrinkSettingsCategory.AutoDownload, R.string.brink_p15_dl_on_follow, "download when following"),
        e(BrinkSettingsCategory.AutoDownload, R.string.brink_ui_download_up_next_ba42ff, "queue offline download"),
        e(BrinkSettingsCategory.AutoDownload, R.string.brink_ui_only_on_wi_fi_60e232, "wifi wi-fi only unmetered"),
        e(BrinkSettingsCategory.AutoDownload, R.string.brink_ui_only_while_charging_06587d, "charging battery power"),
        e(BrinkSettingsCategory.AutoDownload, R.string.brink_p15_dl_storage_limit, "space cap storage limit"),
        e(BrinkSettingsCategory.AutoDownload, R.string.brink_p15_dl_delete_after_listening, "delete remove after played"),
        // Auto add
        e(BrinkSettingsCategory.AutoAdd, R.string.brink_ui_add_new_episodes_9d7d6f, "auto add queue new episodes"),
        e(BrinkSettingsCategory.AutoAdd, R.string.brink_ui_auto_add_limit_a89df5, "limit queue size"),
        e(BrinkSettingsCategory.AutoAdd, R.string.brink_p12_daily_queue_limit, "per day daily cap"),
        // Headphones
        e(BrinkSettingsCategory.Headphones, R.string.brink_output_suggestions, "audio output switcher suggestions nearby bluetooth speakers headphones earbuds"),
        e(BrinkSettingsCategory.Headphones, R.string.brink_ui_previous_button_45460c, "back button earbuds remote previous"),
        e(BrinkSettingsCategory.Headphones, R.string.brink_ui_next_button_415c1d, "next button earbuds remote double tap"),
        e(BrinkSettingsCategory.Headphones, R.string.brink_ui_bookmark_confirmation_sound_5597fd, "tone bookmark headphones sound"),
        // Import & export
        e(BrinkSettingsCategory.ImportExport, R.string.brink_onboarding_screenshot_heading, "import screenshots photos pocket casts"),
        e(BrinkSettingsCategory.ImportExport, R.string.brink_ui_import_opml_file_379300, "opml import file"),
        e(BrinkSettingsCategory.ImportExport, R.string.brink_ui_import_from_another_app_1dbbc8, "pocket casts apple podcasts spotify switch move"),
        e(BrinkSettingsCategory.ImportExport, R.string.brink_ui_library_backup_3bc589, "backup google drive save"),
        e(BrinkSettingsCategory.ImportExport, R.string.brink_ui_restore_library_213b17, "restore recover backup"),
        // Privacy, Advanced, Help, About
        e(BrinkSettingsCategory.Privacy, R.string.brink_ui_privacy_policy_ba445c, "policy data"),
        e(BrinkSettingsCategory.Privacy, R.string.brink_p15_privacy_permissions, "permissions app info"),
        e(BrinkSettingsCategory.Advanced, R.string.brink_ui_prioritise_seek_accuracy_9c7b07, "seek exact mp3 accuracy"),
        e(BrinkSettingsCategory.Advanced, R.string.brink_ui_cache_whole_episode_while_streaming_83f828, "cache buffer streaming"),
        e(BrinkSettingsCategory.Help, R.string.brink_p15_ex_walk_help, "tour walkthrough onboarding intro"),
        e(BrinkSettingsCategory.Help, R.string.brink_p15_ex_learn, "guide tutorial how to learn"),
        e(BrinkSettingsCategory.Help, R.string.brink_p15_ex_whats_new, "release notes changelog new features update"),
        e(BrinkSettingsCategory.Help, R.string.brink_feedback_shake_setting, "shake report bug"),
        e(BrinkSettingsCategory.Help, R.string.brink_feedback_email, "email contact bug report diagnostics"),
        e(BrinkSettingsCategory.About, R.string.brink_ui_rate_brink_caf818, "rate review play store stars"),
        e(BrinkSettingsCategory.About, R.string.brink_ui_open_source_licenses_1a1b83, "licenses open source"),
    ).filter { it.title != R.string.brink_output_suggestions || android.os.Build.VERSION.SDK_INT >= 37 } }

    /** Settings matching every word of [query], best first. [title] resolves a row title; [page] a category title. */
    fun matching(query: String, title: (Int) -> String, page: (BrinkSettingsCategory) -> String, limit: Int = 12): List<BrinkSettingsEntry> =
        entries.mapNotNull { entry ->
            val score = BrinkSettingsSearch.score(query, title(entry.title), entry.terms, page(entry.category))
            if (score > 0) entry to score else null
        }.sortedWith(compareByDescending<Pair<BrinkSettingsEntry, Int>> { it.second }.thenBy { entries.indexOf(it.first) })
            .take(limit).map { it.first }
}

/** The row a settings search result opened: rows whose title matches scroll into view and flash once. */
internal class BrinkSettingsHighlight(val title: String, val page: String) {
    var found by mutableStateOf(false)
    var consumed = false
}

internal val LocalBrinkSettingsHighlight = compositionLocalOf<BrinkSettingsHighlight?> { null }

/** Applied by the shared settings rows (switch, choice, action) to themselves. */
@Composable
internal fun Modifier.brinkSettingsTarget(title: String): Modifier {
    val target = LocalBrinkSettingsHighlight.current
    if (target == null || target.consumed || target.title != title) return this
    val requester = remember { BringIntoViewRequester() }
    val flash = remember { Animatable(0f) }
    val calm = rememberBrinkDeviceProfile().calmMotion
    LaunchedEffect(target) {
        target.found = true
        withFrameNanos { }
        requester.bringIntoView()
        if (calm) flash.snapTo(1f) else flash.animateTo(1f, tween(220))
        delay(1100)
        if (calm) flash.snapTo(0f) else flash.animateTo(0f, tween(650))
        target.consumed = true
    }
    val ink = MaterialTheme.colorScheme.onSurface
    return this.bringIntoViewRequester(requester).drawWithContent {
        drawContent()
        drawRect(ink.copy(alpha = 0.12f * flash.value))
    }
}

/** Rows below the fold aren't composed in a lazy list yet: page down until the target row reports itself. */
@Composable
internal fun BrinkSettingsSeek(list: LazyListState, highlight: BrinkSettingsHighlight?) {
    LaunchedEffect(list, highlight) {
        if (highlight == null) return@LaunchedEffect
        if (!highlight.found) list.scrollToItem(0)
        for (step in 0 until 16) {
            withFrameNanos { }
            if (highlight.found || !list.canScrollForward) return@LaunchedEffect
            list.scrollBy(list.layoutInfo.viewportSize.height * 0.7f)
        }
    }
}

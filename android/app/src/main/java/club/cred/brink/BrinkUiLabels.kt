package club.cred.brink

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/** Localizes known application labels only; never call on podcast titles, notes or other user content. */
@Composable
internal fun brinkUiLabel(value: String): String = brinkUiLabel(LocalContext.current, value)

internal fun brinkUiLabel(context: Context, value: String): String {
    val resource = when (value) {
        "About" -> R.string.brink_ui_about_4efca0
        "Account" -> R.string.brink_label_account
        "Actions" -> R.string.brink_ui_actions_ff8059
        "Add to playlist" -> R.string.brink_ui_add_to_playlist_5d0200
        "Adjust remaining time" -> R.string.brink_ui_adjust_remaining_time_025558
        "Advanced" -> R.string.brink_ui_advanced_9f088d
        "All" -> R.string.brink_ui_all_a52ace
        "All podcasts" -> R.string.brink_ui_all_podcasts_e9ac2c
        "App Settings" -> R.string.brink_label_app_settings
        "Appearance" -> R.string.brink_ui_appearance_3907fa
        "Archive" -> R.string.brink_ui_archive_66f480
        "Archive episode?" -> R.string.brink_ui_archive_episode_c9b729
        "Archive inactive episodes" -> R.string.brink_ui_archive_inactive_episodes_0140ff
        "Archive played episodes" -> R.string.brink_ui_archive_played_episodes_1f3ea4
        "Auto archive" -> R.string.brink_ui_auto_archive_eca6b8
        "Auto download" -> R.string.brink_ui_auto_download_7bfee2
        "Autoplay" -> R.string.brink_ui_autoplay_892aea
        "Back" -> R.string.brink_ui_back_76900f
        "Badges" -> R.string.brink_ui_badges_185d8e
        "Bookmark confirmation sound" -> R.string.brink_ui_bookmark_confirmation_sound_5597fd
        "Bookmarks" -> R.string.brink_ui_bookmarks_96316f
        "Cancel" -> R.string.brink_ui_cancel_19766e
        "Chapters" -> R.string.brink_ui_chapters_983137
        "Choose folder" -> R.string.brink_ui_choose_folder_3db741
        "Choose podcasts" -> R.string.brink_ui_choose_podcasts_40f9d3
        "Clear" -> R.string.brink_ui_clear_83b12c
        "Clear Up Next" -> R.string.brink_ui_clear_up_next_c7598e
        "Clear all" -> R.string.brink_ui_clear_all_29a390
        "Clear history" -> R.string.brink_history_clear_action
        "Close player" -> R.string.brink_ui_close_player_df6a15
        "Close search" -> R.string.brink_ui_close_search_55656b
        "Continue" -> R.string.brink_ui_continue_31fbef
        "Continue listening" -> R.string.brink_ui_continue_listening_7d9d58
        "Create clip" -> R.string.brink_ui_create_clip_6cc23f
        "Custom order" -> R.string.brink_ui_custom_order_8c750b
        "Delete" -> R.string.brink_ui_delete_e2d0a5
        "Delete folder" -> R.string.brink_ui_delete_folder_39f35f
        "Discover" -> R.string.brink_label_discover
        "Done" -> R.string.brink_ui_done_11a676
        "Download" -> R.string.brink_ui_download_d6eafe
        "Download episodes" -> R.string.brink_show_download_episodes
        "Downloaded" -> R.string.brink_download_downloaded
        "Downloads" -> R.string.brink_ui_downloads_d5fdc1
        "Duration" -> R.string.brink_ui_duration_4fc52a
        "Episode details" -> R.string.brink_ui_episode_details_8476bd
        "Episode info" -> R.string.brink_label_episode_info
        "Episode limit" -> R.string.brink_ui_episode_limit_a8e22c
        "Episode link" -> R.string.brink_ui_episode_link_e94fca
        "Episode unavailable" -> R.string.brink_ui_episode_unavailable_76c9fe
        "Episodes" -> R.string.brink_ui_episodes_83f972
        "Fix downloads" -> R.string.brink_ui_fix_downloads_81b6c2
        "Folder name" -> R.string.brink_ui_folder_name_14d34e
        "Folders" -> R.string.brink_ui_folders_c4d6bb
        "Follow" -> R.string.brink_ui_follow_641d1e
        "Following" -> R.string.brink_ui_following_344b42
        "Group episodes" -> R.string.brink_ui_group_episodes_8c107f
        "Headphone controls" -> R.string.brink_ui_headphone_controls_47293c
        "Help & feedback" -> R.string.brink_label_help_feedback
        "Help & support" -> R.string.brink_label_help_support
        "History" -> R.string.brink_ui_history_0e7696
        "Home" -> R.string.brink_ui_home_3a7869
        "Import" -> R.string.brink_ui_import_2cff9b
        "Import podcasts" -> R.string.brink_ui_import_podcasts_1449e5
        "In progress" -> R.string.brink_ui_in_progress_c1f88e
        "Intelligent playback resumption" -> R.string.brink_ui_intelligent_playback_resumption_aa6f56
        "Keep screen awake" -> R.string.brink_ui_keep_screen_awake_4a6be3
        "Layout" -> R.string.brink_ui_layout_a51190
        "Library" -> R.string.brink_ui_library_dc20b3
        "Library Backup" -> R.string.brink_ui_library_backup_3bc589
        "Liked" -> R.string.brink_library_liked
        "Listening history" -> R.string.brink_label_listening_history
        "Listening stats" -> R.string.brink_label_listening_stats
        "Loading episode…" -> R.string.brink_label_loading_episode
        "Longest first" -> R.string.brink_sort_longest
        "Look and feel" -> R.string.brink_label_look_and_feel
        "Manage downloads" -> R.string.brink_ui_manage_downloads_db077d
        "Mark all as listened" -> R.string.brink_show_mark_all_listened
        "Mark as played" -> R.string.brink_ui_mark_as_played_fcbed1
        "Mark played" -> R.string.brink_ui_mark_played_ec3643
        "Mark unplayed" -> R.string.brink_ui_mark_unplayed_03a2dc
        "More" -> R.string.brink_ui_more_d47d7c
        "More actions" -> R.string.brink_ui_more_actions_f8d46c
        "Move" -> R.string.brink_ui_move_6ecc3d
        "Name" -> R.string.brink_ui_name_dcd1d5
        "New episodes" -> R.string.brink_ui_new_episodes_de4d2c
        "New folder" -> R.string.brink_ui_new_folder_cf28f4
        "New playlist" -> R.string.brink_ui_new_playlist_b5db70
        "Newest first" -> R.string.brink_sort_newest
        "Next episode" -> R.string.brink_ui_next_episode_a38c4e
        "No grouping" -> R.string.brink_group_none
        "No limit" -> R.string.brink_settings_no_limit
        "No results" -> R.string.brink_ui_no_results_a43619
        "None" -> R.string.brink_ui_none_dc937b
        "Not now" -> R.string.brink_ui_not_now_a0e63d
        "Notifications" -> R.string.brink_ui_notifications_788011
        "Older" -> R.string.brink_ui_older_03281c
        "Oldest first" -> R.string.brink_sort_oldest
        "Pause" -> R.string.brink_ui_pause_858e4b
        "Play" -> R.string.brink_ui_play_436e61
        "Play episode" -> R.string.brink_ui_play_episode_b717b4
        "Play last" -> R.string.brink_ui_play_last_2b8d5b
        "Play next" -> R.string.brink_ui_play_next_994ffa
        "Play over notifications" -> R.string.brink_ui_play_over_notifications_91001f
        "Playback" -> R.string.brink_ui_playback_2db1db
        "Playback speed" -> R.string.brink_ui_playback_speed_afec2b
        "Played" -> R.string.brink_ui_played_900b1e
        "Player" -> R.string.brink_ui_player_64aee8
        "Playlist name" -> R.string.brink_ui_playlist_name_159728
        "Playlists" -> R.string.brink_ui_playlists_dcd0a4
        "Preview" -> R.string.brink_ui_preview_324b13
        "Priority" -> R.string.brink_home_filter_priority
        "Privacy" -> R.string.brink_ui_privacy_54a57c
        "Privacy policy" -> R.string.brink_ui_privacy_policy_ba445c
        "Profile" -> R.string.brink_ui_profile_d696a3
        "QR code" -> R.string.brink_ui_qr_code_2c24d3
        "Recent searches" -> R.string.brink_ui_recent_searches_228c84
        "Refresh now" -> R.string.brink_ui_refresh_now_148677
        "Remove from Up Next" -> R.string.brink_ui_remove_from_up_next_357fcf
        "Retry" -> R.string.brink_ui_retry_942087
        "Retry download" -> R.string.brink_download_retry
        "Save" -> R.string.brink_ui_save_1509f5
        "Search" -> R.string.brink_ui_search_49c266
        "Seasons" -> R.string.brink_group_seasons
        "Select" -> R.string.brink_ui_select_2a7802
        "Settings" -> R.string.brink_ui_settings_74a883
        "Share" -> R.string.brink_ui_share_29887a
        "Share episode" -> R.string.brink_ui_share_episode_5a0321
        "Shortest first" -> R.string.brink_sort_shortest
        "Show archived" -> R.string.brink_ui_show_archived_e9de9f
        "Sign out" -> R.string.brink_ui_sign_out_48f0d3
        "Skip back" -> R.string.brink_ui_skip_back_2876c1
        "Skip forward" -> R.string.brink_ui_skip_forward_328404
        "Smart playlists" -> R.string.brink_ui_smart_playlists_0acc0e
        "Sort episodes" -> R.string.brink_ui_sort_episodes_53f86c
        "Storage" -> R.string.brink_ui_storage_a69c4d
        "Stream" -> R.string.brink_ui_stream_1eec30
        "Support" -> R.string.brink_ui_support_be9194
        "Theme" -> R.string.brink_ui_theme_efb52e
        "This week" -> R.string.brink_home_filter_this_week
        "Title" -> R.string.brink_ui_title_7e8cd2
        "Title: A–Z" -> R.string.brink_sort_title_az
        "Title: Z–A" -> R.string.brink_sort_title_za
        "Today" -> R.string.brink_ui_today_2b065c
        "Transcript" -> R.string.brink_ui_transcript_721164
        "Unarchive" -> R.string.brink_ui_unarchive_f56531
        "Unplayed" -> R.string.brink_ui_unplayed_ee288d
        "Up Next" -> R.string.brink_ui_up_next_f9730e
        "Up Next swipe" -> R.string.brink_ui_up_next_swipe_4ee858
        "Use app default" -> R.string.brink_settings_use_app_default
        "Website" -> R.string.brink_ui_website_b5a229
        "Yesterday" -> R.string.brink_home_filter_yesterday
        "Your Library" -> R.string.brink_label_your_library
        "Your year" -> R.string.brink_label_your_year
        else -> return value
    }
    return context.getString(resource)
}

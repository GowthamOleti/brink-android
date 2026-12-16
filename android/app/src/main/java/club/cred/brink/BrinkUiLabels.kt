package club.cred.brink

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/** Localizes known application labels only; never call on podcast titles, notes or other user content. */
@Composable
internal fun brinkUiLabel(value: String): String = brinkUiLabel(LocalContext.current, value)

internal fun brinkUiLabel(context: Context, value: String): String {
    val resource = when (value) {
        "30 min+" -> R.string.brink_ui_30_min_3273df
        "About" -> R.string.brink_ui_about_4efca0
        "Account" -> R.string.brink_ui_account_85dfa3
        "Actions" -> R.string.brink_ui_actions_ff8059
        "Add bookmark" -> R.string.brink_ui_add_bookmark_5e57a7
        "Add to Up Next" -> R.string.brink_ui_add_to_queue_34b25c
        "Add to playlist" -> R.string.brink_ui_add_to_playlist_5d0200
        "Adjust remaining time" -> R.string.brink_ui_adjust_remaining_time_025558
        "Advanced" -> R.string.brink_ui_advanced_9f088d
        "After 1 week" -> R.string.brink_ui_after_1_week_9276b8
        "After 2 days" -> R.string.brink_ui_after_2_days_62ee9b
        "After 2 weeks" -> R.string.brink_ui_after_2_weeks_3763a1
        "After 24 hours" -> R.string.brink_ui_after_24_hours_e2983b
        "After 30 days" -> R.string.brink_ui_after_30_days_c99d9f
        "After 90 days" -> R.string.brink_ui_after_90_days_820a6e
        "After playing" -> R.string.brink_ui_after_playing_79489f
        "All" -> R.string.brink_ui_all_a52ace
        "All matching episodes" -> R.string.brink_ui_all_matching_episodes_37e4da
        "All podcasts" -> R.string.brink_ui_all_podcasts_e9ac2c
        "Android is waiting to resume the transfer." -> R.string.brink_ui_android_is_waiting_to_resume_the_transfe_e9f2b4
        "Android will retry the transfer automatically." -> R.string.brink_ui_android_will_retry_the_transfer_automati_b40742
        "Android will start this download when ready." -> R.string.brink_ui_android_will_start_this_download_when_re_2688bc
        "Any download status" -> R.string.brink_ui_any_download_status_1e37a3
        "Any other app" -> R.string.brink_ui_any_other_app_4cac32
        "Any status" -> R.string.brink_ui_any_status_55201a
        "Any time" -> R.string.brink_ui_any_time_d78541
        "App Settings" -> R.string.brink_ui_app_settings_09439e
        "Appearance" -> R.string.brink_ui_appearance_3907fa
        "Archive" -> R.string.brink_ui_archive_66f480
        "Archive episode" -> R.string.brink_ui_archive_episode_73f3d8
        "Archive episode?" -> R.string.brink_ui_archive_episode_c9b729
        "Archive inactive episodes" -> R.string.brink_ui_archive_inactive_episodes_0140ff
        "Archive played episodes" -> R.string.brink_ui_archive_played_episodes_1f3ea4
        "Archive selected" -> R.string.brink_ui_archive_selected_d70bea
        "Archived" -> R.string.brink_ui_archived_eddc81
        "Audio and video" -> R.string.brink_ui_audio_and_video_0b7345
        "Audio only" -> R.string.brink_ui_audio_only_bdba76
        "Auto archive" -> R.string.brink_ui_auto_archive_eca6b8
        "Auto download" -> R.string.brink_ui_auto_download_7bfee2
        "Autoplay" -> R.string.brink_ui_autoplay_892aea
        "Available offline" -> R.string.brink_ui_available_offline_3e5798
        "Back" -> R.string.brink_ui_back_76900f
        "Badges" -> R.string.brink_ui_badges_185d8e
        // Queue history snapshot names, stored in English with each snapshot.
        "Before archiving episodes" -> R.string.brink_ui2_history_before_archiving
        "Before clearing Up Next" -> R.string.brink_ui2_history_before_clearing
        "Before marking episodes played" -> R.string.brink_ui2_history_before_marking_played
        "Before removing an episode" -> R.string.brink_ui2_history_before_removing_one
        "Before removing episodes" -> R.string.brink_ui2_history_before_removing
        "Before reordering" -> R.string.brink_ui2_history_before_reordering
        "Before replacing queue" -> R.string.brink_ui2_history_before_replacing
        "Before restoring queue" -> R.string.brink_ui2_history_before_restoring_queue
        "Before shuffling" -> R.string.brink_ui2_history_before_shuffling
        "Before shuffling queue" -> R.string.brink_ui2_history_before_shuffling_queue
        "Before sorting queue" -> R.string.brink_ui2_history_before_sorting_queue
        "Black" -> R.string.brink_ui_black_b406fb
        "Bookmark" -> R.string.brink_ui_bookmark_441da1
        "Bookmark confirmation sound" -> R.string.brink_ui_bookmark_confirmation_sound_5597fd
        "Bookmark current position" -> R.string.brink_ui_bookmark_current_position_1a8553
        "Bookmark this passage" -> R.string.brink_ui_bookmark_this_passage_de8d01
        "Bookmarks" -> R.string.brink_ui_bookmarks_96316f
        "Brink orange" -> R.string.brink_ui_brink_orange_248b5d
        "Business" -> R.string.brink_ui_business_d6663d
        "By day" -> R.string.brink_ui_by_day_d27d4f
        "By show" -> R.string.brink_ui_by_show_745e67
        "By genre" -> R.string.brink_p15_group_by_genre
        "Other" -> R.string.brink_p15_group_other
        "Cancel" -> R.string.brink_ui_cancel_19766e
        "Cancel download" -> R.string.brink_ui_cancel_download_67bb11
        "Cancel sleep timer" -> R.string.brink_ui_cancel_sleep_timer_44e2c7
        "Change artwork" -> R.string.brink_ui_change_artwork_998df3
        "Chapters" -> R.string.brink_ui_chapters_983137
        "Check your connection and retry." -> R.string.brink_ui_check_your_connection_and_retry_a8e3bd
        "Choose folder" -> R.string.brink_ui_choose_folder_3db741
        "Choose podcasts" -> R.string.brink_ui_choose_podcasts_40f9d3
        "Clear" -> R.string.brink_ui_clear_83b12c
        "Clear Up Next" -> R.string.brink_ui_clear_up_next_c7598e
        "Clear all" -> R.string.brink_ui_clear_all_29a390
        "Clear failed downloads" -> R.string.brink_ui_clear_failed_downloads_23df8d
        "Clear history" -> R.string.brink_ui_clear_history_496121
        "Close player" -> R.string.brink_ui_close_player_df6a15
        "Close search" -> R.string.brink_ui_close_search_55656b
        "Comedy" -> R.string.brink_ui_comedy_11381a
        "Comfortable" -> R.string.brink_ui_comfortable_231370
        "Compact" -> R.string.brink_ui_compact_1df39a
        "Completed" -> R.string.brink_ui_completed_1798b3
        "Continue" -> R.string.brink_ui_continue_31fbef
        "Continue Listening" -> R.string.brink_ui_continue_listening_e829a4
        "Continue listening" -> R.string.brink_ui_continue_listening_7d9d58
        "Create clip" -> R.string.brink_ui_create_clip_6cc23f
        "Culture & Arts" -> R.string.brink_ui_culture_arts_b7ee35
        "Custom order" -> R.string.brink_ui_custom_order_8c750b
        "Cycle playback speed" -> R.string.brink_ui_cycle_playback_speed_0405db
        "Dark" -> R.string.brink_ui_dark_ae1ef0
        "Date followed" -> R.string.brink_ui_date_followed_462d1d
        "Days listened" -> R.string.brink_ui_days_listened_817604
        "Delete" -> R.string.brink_ui_delete_e2d0a5
        "Delete all downloads" -> R.string.brink_ui_delete_all_downloads_eceefa
        "Delete file" -> R.string.brink_ui_delete_file_b9ea4b
        "Delete folder" -> R.string.brink_ui_delete_folder_39f35f
        "Delete in-progress downloads" -> R.string.brink_ui_delete_in_progress_downloads_ed5f96
        "Delete played downloads" -> R.string.brink_ui_delete_played_downloads_280171
        "Delete unplayed downloads" -> R.string.brink_ui_delete_unplayed_downloads_c003a8
        "Device region" -> R.string.brink_ui_device_region_67e95c
        "Discover" -> R.string.brink_ui_discover_4827ea
        "Done" -> R.string.brink_ui_done_11a676
        "Download" -> R.string.brink_ui_download_d6eafe
        "Download again to restore the offline copy." -> R.string.brink_ui_download_again_to_restore_the_offline_co_c39aa5
        "Download episodes" -> R.string.brink_ui_download_episodes_600187
        "Download failed" -> R.string.brink_ui_download_failed_01125e
        "Download selected" -> R.string.brink_ui_download_selected_c941b4
        "Download storage is unavailable. Reconnect it, then retry." -> R.string.brink_ui_download_storage_is_unavailable_reconnec_d9a030
        "Downloaded" -> R.string.brink_ui_downloaded_c61970
        "Downloading" -> R.string.brink_ui_downloading_9b4592
        "Downloads" -> R.string.brink_ui_downloads_d5fdc1
        "Duration" -> R.string.brink_ui_duration_4fc52a
        "End current playback" -> R.string.brink_ui_end_current_playback_971383
        "Earlier releases" -> R.string.brink_ui2_earlier_releases
        "Episode details" -> R.string.brink_ui_episode_details_8476bd
        "Episode info" -> R.string.brink_ui_episode_info_fe6624
        "Episode limit" -> R.string.brink_ui_episode_limit_a8e22c
        "Episode link" -> R.string.brink_ui_episode_link_e94fca
        "Episode lists and pages" -> R.string.brink_ui_episode_lists_and_pages_b558b6
        "Episode position" -> R.string.brink_ui_episode_position_ca4555
        "Episode" -> R.string.brink_p15_bm_sort_episode
        "Episode unavailable" -> R.string.brink_ui_episode_unavailable_76c9fe
        "Episodes" -> R.string.brink_ui_episodes_83f972
        "Failed" -> R.string.brink_ui_failed_09fef5
        "File unavailable" -> R.string.brink_ui_file_unavailable_0d18b6
        "Files" -> R.string.brink_ui_files_6ce6c5
        "Finish playback and keep listening history" -> R.string.brink_ui_finish_playback_and_keep_listening_histo_a017e7
        "Finish this episode and continue the queue" -> R.string.brink_ui_finish_this_episode_and_continue_the_que_b904e0
        "Finish this episode and continue with the next one" -> R.string.brink_ui_finish_this_episode_and_continue_with_th_7a35e9
        "Fix downloads" -> R.string.brink_ui_fix_downloads_81b6c2
        "Folder name" -> R.string.brink_ui_folder_name_14d34e
        "Folders" -> R.string.brink_ui_folders_c4d6bb
        "Follow" -> R.string.brink_ui_follow_641d1e
        "Follow system" -> R.string.brink_ui_follow_system_1b16bc
        "Following" -> R.string.brink_ui_following_344b42
        "Free some device storage, then retry." -> R.string.brink_ui_free_some_device_storage_then_retry_0acf1e
        "Go to show" -> R.string.brink_ui_go_to_show_7a36ae
        "Graphite" -> R.string.brink_ui_graphite_220c98
        "Group episodes" -> R.string.brink_ui_group_episodes_8c107f
        "Headphone controls" -> R.string.brink_ui_headphone_controls_47293c
        "Health & Fitness" -> R.string.brink_ui_health_fitness_89fc91
        "Help & feedback" -> R.string.brink_settings_category_help
        "Help & support" -> R.string.brink_ui_help_support_722ec0
        "History" -> R.string.brink_ui_history_0e7696
        "Home" -> R.string.brink_ui_home_3a7869
        "Ideas & Interviews" -> R.string.brink_ui_ideas_interviews_6a9add
        "Import" -> R.string.brink_ui_import_2cff9b
        "Import podcasts" -> R.string.brink_ui_import_podcasts_1449e5
        "In progress" -> R.string.brink_ui_in_progress_c1f88e
        "Intelligent playback resumption" -> R.string.brink_ui_intelligent_playback_resumption_aa6f56
        "Intro and outro" -> R.string.brink_ui_intro_and_outro_32444e
        "Keep playing at full volume" -> R.string.brink_ui_keep_playing_at_full_volume_1f3955
        "Keep screen awake" -> R.string.brink_ui_keep_screen_awake_4a6be3
        "Landscape" -> R.string.brink_ui_landscape_7dc4be
        "Large grid" -> R.string.brink_library_large_grid
        "Last 24 hours" -> R.string.brink_ui_last_24_hours_99d633
        "Latest release" -> R.string.brink_ui_latest_release_2c3457
        "Layout" -> R.string.brink_ui_layout_a51190
        "Library" -> R.string.brink_ui_library_dc20b3
        "Library Backup" -> R.string.brink_ui_library_backup_3bc589
        "Light" -> R.string.brink_ui_light_a36ef8
        "Like" -> R.string.brink_ui_like_c7e02c
        "Like or unlike current episode" -> R.string.brink_ui_like_or_unlike_current_episode_4e797a
        "Liked" -> R.string.brink_library_liked
        "List" -> R.string.brink_ui_list_a1fffa
        "Listening history" -> R.string.brink_ui_listening_history_bd9991
        "Listening stats" -> R.string.brink_ui_listening_stats_a760b2
        "Loading episode…" -> R.string.brink_ui_loading_episode_168ec0
        "Longest" -> R.string.brink_ui_longest_691955
        "Longest first" -> R.string.brink_ui_longest_first_59205f
        "Season and episode" -> R.string.brink_p15_sort_serial
        "Title A to Z" -> R.string.brink_p15_show_sort_title_az
        "Title Z to A" -> R.string.brink_p15_show_sort_title_za
        "Shortest to longest" -> R.string.brink_p15_show_sort_shortest
        "Longest to shortest" -> R.string.brink_p15_show_sort_longest
        "Longest remaining first" -> R.string.brink_ui_longest_remaining_first_85ce8e
        "Look and feel" -> R.string.brink_ui_look_and_feel_bc4b63
        "Lower volume" -> R.string.brink_ui_lower_volume_221d9d
        "Manage downloads" -> R.string.brink_ui_manage_downloads_db077d
        "Mark all as listened" -> R.string.brink_ui_mark_all_as_listened_e87d2b
        "Mark as played" -> R.string.brink_ui_mark_as_played_fcbed1
        "Mark current episode as played" -> R.string.brink_ui_mark_current_episode_as_played_47de25
        "Mark played" -> R.string.brink_ui_mark_played_ec3643
        "Mark unplayed" -> R.string.brink_ui_mark_unplayed_03a2dc
        "Maximum" -> R.string.brink_ui_maximum_a8df2f
        "Medium" -> R.string.brink_ui_medium_d40496
        "Mild" -> R.string.brink_ui_mild_17538a
        "More" -> R.string.brink_ui_more_d47d7c
        "More actions" -> R.string.brink_ui_more_actions_f8d46c
        "More episode actions" -> R.string.brink_ui_more_episode_actions_7c2dc2
        "More selection actions" -> R.string.brink_ui_more_selection_actions_f3c6db
        "More show actions" -> R.string.brink_ui_more_show_actions_8d6216
        "Move" -> R.string.brink_ui_move_6ecc3d
        "Move to bottom" -> R.string.brink_label_move_to_bottom
        "Move to top" -> R.string.brink_label_move_to_top
        "Music" -> R.string.brink_ui_music_131260
        "Name" -> R.string.brink_ui_name_dcd1d5
        "Never" -> R.string.brink_ui_never_80c305
        "New episode dot" -> R.string.brink_ui_new_episode_dot_fce3a6
        "New episodes" -> R.string.brink_ui_new_episodes_de4d2c
        "New folder" -> R.string.brink_ui_new_folder_cf28f4
        "New playlist" -> R.string.brink_ui_new_playlist_b5db70
        "Newest" -> R.string.brink_ui_newest_d04428
        "Newest added" -> R.string.brink_ui_newest_added_d83c6e
        "Newest first" -> R.string.brink_ui_newest_first_f5ec77
        "Newest saved" -> R.string.brink_ui_newest_saved_c25ef9
        "Newest to oldest" -> R.string.brink_ui_newest_to_oldest_52786e
        "News" -> R.string.brink_ui_news_34c808
        "Next episode" -> R.string.brink_ui_next_episode_a38c4e
        "Next transcript match" -> R.string.brink_ui_next_transcript_match_6c6c51
        "No grouping" -> R.string.brink_ui_no_grouping_a0d021
        "No limit" -> R.string.brink_ui_no_limit_10850b
        "No playback error right now" -> R.string.brink_ui_no_playback_error_right_now_fa54bd
        "No results" -> R.string.brink_ui_no_results_a43619
        "No season" -> R.string.brink_ui_no_season_c09922
        "None" -> R.string.brink_ui_none_dc937b
        "Not downloaded" -> R.string.brink_ui_not_downloaded_5fe04f
        "Not liked" -> R.string.brink_ui_not_liked_f06c15
        "Not now" -> R.string.brink_ui_not_now_a0e63d
        "Notes" -> R.string.brink_ui_notes_704400
        "Notifications" -> R.string.brink_ui_notifications_788011
        "Off" -> R.string.brink_ui_off_e3de5a
        "Offline" -> R.string.brink_ui_offline_e01fa7
        "Older" -> R.string.brink_ui_older_03281c
        "Oldest" -> R.string.brink_ui_oldest_c47bb8
        "Oldest added" -> R.string.brink_ui_oldest_added_e701db
        "Oldest first" -> R.string.brink_ui_oldest_first_6a99c6
        "Oldest saved" -> R.string.brink_ui_oldest_saved_d1baaf
        "Oldest to newest" -> R.string.brink_ui_oldest_to_newest_7632e6
        "Only add to top" -> R.string.brink_ui_only_add_to_top_793eee
        "Pause" -> R.string.brink_ui_pause_858e4b
        "Pause playback" -> R.string.brink_ui_pause_playback_d4bbd2
        "Paused" -> R.string.brink_ui_paused_c7dfb6
        "Phone storage" -> R.string.brink_ui_phone_storage_e53bf8
        "Play" -> R.string.brink_ui_play_436e61
        "Play episode" -> R.string.brink_ui_play_episode_b717b4
        "Play last" -> R.string.brink_ui_play_last_2b8d5b
        "Play next" -> R.string.brink_ui_play_next_994ffa
        "Previous chapter" -> R.string.brink_p15_headphone_previous_chapter
        "Next chapter" -> R.string.brink_p15_headphone_next_chapter
        "Do nothing" -> R.string.brink_p15_headphone_nothing
        "Play or pause" -> R.string.brink_ui_play_or_pause_fe13ca
        "Play over notifications" -> R.string.brink_ui_play_over_notifications_91001f
        "Play selected next" -> R.string.brink_ui_play_selected_next_042ed2
        "Playback" -> R.string.brink_ui_playback_2db1db
        "Playback speed" -> R.string.brink_ui_playback_speed_afec2b
        "Played" -> R.string.brink_ui_played_900b1e
        "Player" -> R.string.brink_ui_player_64aee8
        "Player and mini-player" -> R.string.brink_ui_player_and_mini_player_bd2ee5
        "Playing now" -> R.string.brink_ui_playing_now_885700
        "Playlist" -> R.string.brink_ui_playlist_cd95b4
        "Playlist name" -> R.string.brink_ui_playlist_name_159728
        "Playlists" -> R.string.brink_ui_playlists_dcd0a4
        "Podcasts followed" -> R.string.brink_ui_podcasts_followed_49a87d
        "Preview" -> R.string.brink_ui_preview_324b13
        "Previous transcript match" -> R.string.brink_ui_previous_transcript_match_fdb89f
        "Priority" -> R.string.brink_home_filter_priority
        "Privacy" -> R.string.brink_ui_privacy_54a57c
        "Privacy policy" -> R.string.brink_ui_privacy_policy_ba445c
        "Profile" -> R.string.brink_ui_profile_d696a3
        "QR code" -> R.string.brink_ui_qr_code_2c24d3
        "Queue actions" -> R.string.brink_ui_queue_actions_d7dc2d
        "Queue history" -> R.string.brink_ui_queue_history_4a7178
        "Queue update" -> R.string.brink_ui2_history_queue_update
        "Queued" -> R.string.brink_ui_queued_6a5998
        "Recent searches" -> R.string.brink_ui_recent_searches_228c84
        "Recently played" -> R.string.brink_ui_recently_played_71592f
        "Refresh now" -> R.string.brink_ui_refresh_now_148677
        "Remove" -> R.string.brink_ui_remove_e96390
        "Remove download" -> R.string.brink_ui_remove_download_147742
        "Remove failed download" -> R.string.brink_ui_remove_failed_download_49bbe9
        "Remove from Up Next" -> R.string.brink_ui_remove_from_up_next_357fcf
        "Rename file" -> R.string.brink_ui_rename_file_e3526a
        "Retry" -> R.string.brink_ui_retry_942087
        "Retry download" -> R.string.brink_ui_retry_download_255673
        "Retry failed downloads" -> R.string.brink_ui_retry_failed_downloads_6eb549
        "Retry playback" -> R.string.brink_ui_retry_playback_090c88
        "SD card" -> R.string.brink_ui_sd_card_6a202a
        "SD card (not inserted)" -> R.string.brink_ui_sd_card_not_inserted_65cef4
        "Save" -> R.string.brink_ui_save_1509f5
        "Science" -> R.string.brink_ui_science_d2d066
        "Search" -> R.string.brink_ui_search_49c266
        "Seasons" -> R.string.brink_ui_seasons_27d882
        "Select" -> R.string.brink_ui_select_2a7802
        "Select episodes" -> R.string.brink_label_select_episodes
        "Settings" -> R.string.brink_ui_settings_74a883
        "Share" -> R.string.brink_ui_share_29887a
        "Share Brink link" -> R.string.brink_ui_share_brink_link_eebbcd
        "Share episode" -> R.string.brink_ui_share_episode_5a0321
        "Share my year" -> R.string.brink_ui_share_my_year_aa3bcc
        "Share this passage" -> R.string.brink_ui_share_this_passage_79047c
        "Shortest" -> R.string.brink_ui_shortest_da9356
        "Shortest first" -> R.string.brink_ui_shortest_first_83494b
        "Shortest remaining first" -> R.string.brink_ui_shortest_remaining_first_7d8726
        "Show archived" -> R.string.brink_ui_show_archived_e9de9f
        "Show name" -> R.string.brink_ui_show_name_67dcc3
        "Shows" -> R.string.brink_design_search_shows
        "Shuffle current order" -> R.string.brink_ui_shuffle_current_order_c50f1e
        "Sign out" -> R.string.brink_ui_sign_out_48f0d3
        "Skip back" -> R.string.brink_ui_skip_back_2876c1
        "Skip forward" -> R.string.brink_ui_skip_forward_328404
        "Skipping" -> R.string.brink_ui_skipping_22c22c
        "Sleep timer: 15 minutes" -> R.string.brink_ui_sleep_timer_15_minutes_764b0e
        "Sleep timer: 30 minutes" -> R.string.brink_ui_sleep_timer_30_minutes_010e1f
        "Sleep timer: 60 minutes" -> R.string.brink_ui_sleep_timer_60_minutes_bf48d6
        "Small grid" -> R.string.brink_ui_small_grid_ab66d3
        "Smart playlist" -> R.string.brink_playlist_smart
        "Smart playlists" -> R.string.brink_ui_smart_playlists_0acc0e
        "Sort Up Next" -> R.string.brink_ui_sort_up_next_07c9dc
        "Sort episodes" -> R.string.brink_ui_sort_episodes_53f86c
        "Sport" -> R.string.brink_ui_sport_1855c2
        "Square" -> R.string.brink_ui_square_82810c
        "Stop active downloads" -> R.string.brink_ui_stop_active_downloads_b7a705
        "Stop adding" -> R.string.brink_ui_stop_adding_4595b7
        "Storage" -> R.string.brink_ui_storage_a69c4d
        "Story" -> R.string.brink_ui_story_86b4ba
        "Stream" -> R.string.brink_ui_stream_1eec30
        "Support" -> R.string.brink_ui_support_be9194
        "Technology" -> R.string.brink_ui_technology_d018b0
        "The offline file could not be saved. Retry the download." -> R.string.brink_ui_the_offline_file_could_not_be_saved_retr_429fcf
        "The publisher couldn’t provide the audio." -> R.string.brink_ui_the_publisher_couldn_t_provide_the_audio_46be38
        "The publisher’s link redirected too many times." -> R.string.brink_ui_the_publisher_s_link_redirected_too_many_001d30
        "Theme" -> R.string.brink_ui_theme_efb52e
        "This week" -> R.string.brink_home_filter_this_week
        "Title" -> R.string.brink_ui_title_7e8cd2
        "Title A–Z" -> R.string.brink_ui_title_a_z_44a459
        "Title Z–A" -> R.string.brink_ui_title_z_a_ff0f9c
        "Title: A–Z" -> R.string.brink_ui_title_a_z_3cb63e
        "Title: Z–A" -> R.string.brink_ui_title_z_a_33ecff
        "Today" -> R.string.brink_ui_today_2b065c
        "Transcript" -> R.string.brink_ui_transcript_721164
        "Trim silence" -> R.string.brink_ui_trim_silence_f521df
        "True Crime" -> R.string.brink_ui_true_crime_7a3f06
        "Unarchive" -> R.string.brink_ui_unarchive_f56531
        "Unarchive episode" -> R.string.brink_ui_unarchive_episode_82ff2b
        "Under 30 min" -> R.string.brink_ui_under_30_min_f4a542
        "Unfinished episodes" -> R.string.brink_ui_unfinished_episodes_839bd9
        "Unplayed" -> R.string.brink_ui_unplayed_ee288d
        "Unplayed count" -> R.string.brink_ui_unplayed_count_44c362
        "Up Next" -> R.string.brink_ui_up_next_f9730e
        "Up Next swipe" -> R.string.brink_ui_up_next_swipe_4ee858
        "Use app default" -> R.string.brink_ui_use_app_default_b42026
        "Variable speed" -> R.string.brink_ui_variable_speed_fefa7c
        "Video only" -> R.string.brink_ui_video_only_0d3dc2
        "Waiting for Wi-Fi" -> R.string.brink_ui_waiting_for_wi_fi_819ba5
        "Waiting for network" -> R.string.brink_ui_waiting_for_network_6f118d
        "Waiting to retry" -> R.string.brink_ui_waiting_to_retry_ac710f
        "Website" -> R.string.brink_ui_website_b5a229
        "White" -> R.string.brink_ui_white_37619f
        "Yesterday" -> R.string.brink_home_filter_yesterday
        "Your Library" -> R.string.brink_ui_your_library_fd740f
        "Your year" -> R.string.brink_ui_your_year_b1a186
        else -> return value
    }
    return context.getString(resource)
}

/** Interest topics are stored by their English names (shared with iOS); this shows them in the app language. */
@Composable
internal fun brinkTopicLabel(name: String): String = brinkTopicLabel(LocalContext.current, name)

internal fun brinkTopicLabel(context: Context, name: String): String {
    val resource = when (name) {
        "True Crime" -> R.string.brink_ui_true_crime_7a3f06
        "Design" -> R.string.brink_ui2_topic_design
        "Product" -> R.string.brink_ui2_topic_product
        "Tech" -> R.string.brink_ui2_topic_tech
        "Startups" -> R.string.brink_ui2_topic_startups
        "Cybersecurity" -> R.string.brink_ui2_topic_cybersecurity
        "Space" -> R.string.brink_ui2_topic_space
        "Climate" -> R.string.brink_ui2_topic_climate
        "Markets" -> R.string.brink_ui2_topic_markets
        "Crypto" -> R.string.brink_ui2_topic_crypto
        "Policy" -> R.string.brink_ui2_topic_policy
        "World" -> R.string.brink_ui2_topic_world
        "Business" -> R.string.brink_ui_business_d6663d
        "Science" -> R.string.brink_ui_science_d2d066
        "Health" -> R.string.brink_ui2_topic_health
        "Sports" -> R.string.brink_ui2_topic_sports
        "Entertainment" -> R.string.brink_ui2_topic_entertainment
        "Lame Jokes" -> R.string.brink_ui2_topic_lame_jokes
        "Gaming" -> R.string.brink_ui2_topic_gaming
        "AI" -> R.string.brink_ui2_topic_ai
        "Music" -> R.string.brink_ui_music_131260
        "News" -> R.string.brink_ui_news_34c808
        "History" -> R.string.brink_ui2_topic_history
        "Comedy" -> R.string.brink_ui_comedy_11381a
        else -> return name
    }
    return context.getString(resource)
}

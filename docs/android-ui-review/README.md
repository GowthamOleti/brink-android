# Brink Android design review

Use this as the release checklist. Check a line after reviewing it in context. Leave it open if the design needs a change or the state still needs to be exercised. Approval is recorded in the checklist and review notes.

- [Screenshot comparisons](#screenshot-comparisons)
- [Release checks](#release-checks)
- [Shared components](#shared-components)
- [Screens and screen states](#screens-and-screen-states)
- [Settings and choices](#settings-and-choices)
- [Bottom sheets](#bottom-sheets)
- [Dialogs, menus and feedback](#dialogs-menus-and-feedback)
- [System and companion surfaces](#system-and-companion-surfaces)

## Screenshot comparisons

Record feedback against the row ID. Keep the original PNG in `baseline/`. After a change, capture the same route, state, viewport, theme and content in `revisions/<change-id>/`. Put that image in the **Revised** column beside the original. Keep earlier revisions linked in the Notes column and record approval against the revision that was reviewed. For a multi-screen change, update each affected row. Capture the release candidate again when baseline content or conditions have changed enough to prevent a direct comparison.

<!-- screenshot-table-start -->

**136 screenshot baselines across 179 review rows.** Rows marked **Pending capture** still need visual evidence.

### First run and navigation

| Surface and review ID | Baseline | Revised | Notes |
| --- | --- | --- | --- |
| Android launch splash<br><code>startup-splash</code> | <a href="baseline/startup-splash.png"><img src="baseline/startup-splash.png" width="170" alt="Android launch splash"></a> | — | Open release check for the observed cold-start stall. |
| Welcome<br><code>welcome</code> | <a href="baseline/welcome.png"><img src="baseline/welcome.png" width="170" alt="Welcome"></a> | — |  |
| Welcome with chart artwork<br><code>welcome-cover-wall</code> | Pending capture | — |  |
| Welcome → Restore your library<br><code>welcome-restore</code> | <a href="baseline/welcome-restore.png"><img src="baseline/welcome-restore.png" width="170" alt="Welcome → Restore your library"></a> | — |  |
| Welcome → Name<br><code>welcome-name</code> | <a href="baseline/welcome-name.png"><img src="baseline/welcome-name.png" width="170" alt="Welcome → Name"></a> | — |  |
| Welcome → Interests<br><code>welcome-interests</code> | <a href="baseline/welcome-interests.png"><img src="baseline/welcome-interests.png" width="170" alt="Welcome → Interests"></a> | — |  |
| Welcome → Ready<br><code>welcome-ready</code> | <a href="baseline/welcome-ready.png"><img src="baseline/welcome-ready.png" width="170" alt="Welcome → Ready"></a> | — |  |
| Inbox → New listener<br><code>inbox-empty</code> | <a href="baseline/inbox-empty.png"><img src="baseline/inbox-empty.png" width="170" alt="Inbox → New listener"></a> | — |  |
| Inbox → Populated carousel<br><code>inbox-populated</code> | <a href="baseline/inbox-populated.png"><img src="baseline/inbox-populated.png" width="170" alt="Inbox → Populated carousel"></a> | — |  |
| Inbox → Carousel artwork loading<br><code>inbox-artwork-loading</code> | <a href="baseline/inbox-artwork-loading.png"><img src="baseline/inbox-artwork-loading.png" width="170" alt="Inbox → Carousel artwork loading"></a> | — |  |
| Inbox → New release rows<br><code>inbox-new-releases</code> | <a href="baseline/inbox-new-releases.png"><img src="baseline/inbox-new-releases.png" width="170" alt="Inbox → New release rows"></a> | — |  |
| Inbox → Continue listening<br><code>inbox-continue-listening</code> | <a href="baseline/inbox-continue-listening.png"><img src="baseline/inbox-continue-listening.png" width="170" alt="Inbox → Continue listening"></a> | — |  |
| Inbox → Compact rows<br><code>inbox-compact</code> | Pending capture | — |  |
| Inbox → Bulk selection<br><code>inbox-selection</code> | <a href="baseline/inbox-selection.png"><img src="baseline/inbox-selection.png" width="170" alt="Inbox → Bulk selection"></a> | — |  |
| Inbox → Sort and refine menu<br><code>menu-inbox-filters</code> | <a href="baseline/menu-inbox-filters.png"><img src="baseline/menu-inbox-filters.png" width="170" alt="Inbox → Sort and refine menu"></a> | — |  |
| Inbox → Day or show actions<br><code>menu-inbox-group</code> | <a href="baseline/menu-inbox-group.png"><img src="baseline/menu-inbox-group.png" width="170" alt="Inbox → Day or show actions"></a> | — |  |
| Inbox → Episode actions<br><code>menu-inbox-episode</code> | <a href="baseline/menu-inbox-episode.png"><img src="baseline/menu-inbox-episode.png" width="170" alt="Inbox → Episode actions"></a> | — |  |
| Up Next → Empty<br><code>up-next-empty</code> | <a href="baseline/up-next-empty.png"><img src="baseline/up-next-empty.png" width="170" alt="Up Next → Empty"></a> | — |  |
| Up Next → Queue before playback<br><code>up-next-queued</code> | <a href="baseline/up-next-queued.png"><img src="baseline/up-next-queued.png" width="170" alt="Up Next → Queue before playback"></a> | — |  |
| Up Next → Current and waiting<br><code>up-next-populated</code> | <a href="baseline/up-next-populated.png"><img src="baseline/up-next-populated.png" width="170" alt="Up Next → Current and waiting"></a> | — |  |
| Up Next → Selection<br><code>up-next-selection</code> | Pending capture | — |  |
| Up Next → Waiting episode actions<br><code>menu-queue-episode</code> | <a href="baseline/menu-queue-episode.png"><img src="baseline/menu-queue-episode.png" width="170" alt="Up Next → Waiting episode actions"></a> | — |  |
| Expanded mini-player and navigation<br><code>mini-player</code> | <a href="baseline/mini-player.png"><img src="baseline/mini-player.png" width="170" alt="Expanded mini-player and navigation"></a> | — |  |
| Tablet/landscape navigation<br><code>tablet-navigation</code> | <a href="baseline/tablet-navigation.png"><img src="baseline/tablet-navigation.png" width="170" alt="Tablet/landscape navigation"></a> | — |  |

### Library and collections

| Surface and review ID | Baseline | Revised | Notes |
| --- | --- | --- | --- |
| Library → Small grid<br><code>library-grid</code> | <a href="baseline/library-grid.png"><img src="baseline/library-grid.png" width="170" alt="Library → Small grid"></a> | — |  |
| Library → Large grid<br><code>library-large-grid</code> | <a href="baseline/library-large-grid.png"><img src="baseline/library-large-grid.png" width="170" alt="Library → Large grid"></a> | — |  |
| Library → List<br><code>library-list</code> | <a href="baseline/library-list.png"><img src="baseline/library-list.png" width="170" alt="Library → List"></a> | — |  |
| Library → Folder<br><code>library-folder</code> | Pending capture | — |  |
| Library → Unfiled<br><code>library-unfiled</code> | <a href="baseline/library-unfiled.png"><img src="baseline/library-unfiled.png" width="170" alt="Library → Unfiled"></a> | — |  |
| Library → Layout and badges menu<br><code>menu-library-layout</code> | <a href="baseline/menu-library-layout.png"><img src="baseline/menu-library-layout.png" width="170" alt="Library → Layout and badges menu"></a> | — |  |
| Library → Sort menu<br><code>menu-library-sort</code> | <a href="baseline/menu-library-sort.png"><img src="baseline/menu-library-sort.png" width="170" alt="Library → Sort menu"></a> | — |  |
| Downloads → Empty<br><code>downloads-empty</code> | <a href="baseline/downloads-empty.png"><img src="baseline/downloads-empty.png" width="170" alt="Downloads → Empty"></a> | — |  |
| Downloads → Saved or in progress<br><code>downloads-populated</code> | Pending capture | — |  |
| Downloads → Manage downloads menu<br><code>menu-downloads-management</code> | <a href="baseline/menu-downloads-management.png"><img src="baseline/menu-downloads-management.png" width="170" alt="Downloads → Manage downloads menu"></a> | — |  |
| Liked → Empty<br><code>liked-empty</code> | <a href="baseline/liked-empty.png"><img src="baseline/liked-empty.png" width="170" alt="Liked → Empty"></a> | — |  |
| Liked → Saved episodes<br><code>liked-populated</code> | Pending capture | — |  |
| Bookmarks → Empty<br><code>bookmarks-empty</code> | <a href="baseline/bookmarks-empty.png"><img src="baseline/bookmarks-empty.png" width="170" alt="Bookmarks → Empty"></a> | — |  |
| Bookmarks → Saved moments<br><code>bookmarks-populated</code> | <a href="baseline/bookmarks-populated.png"><img src="baseline/bookmarks-populated.png" width="170" alt="Bookmarks → Saved moments"></a> | — |  |
| Files → Empty<br><code>files-empty</code> | <a href="baseline/files-empty.png"><img src="baseline/files-empty.png" width="170" alt="Files → Empty"></a> | — |  |
| Files → Imported audio<br><code>files-populated</code> | Pending capture | — |  |
| Listening history → Empty<br><code>history-empty</code> | <a href="baseline/history-empty.png"><img src="baseline/history-empty.png" width="170" alt="Listening history → Empty"></a> | — |  |
| Listening history → Populated<br><code>history-populated</code> | Pending capture | — |  |
| Playlists → Empty<br><code>playlists-empty</code> | <a href="baseline/playlists-empty.png"><img src="baseline/playlists-empty.png" width="170" alt="Playlists → Empty"></a> | — |  |
| Playlists → Manual playlist added<br><code>playlists-populated</code> | <a href="baseline/playlists-populated.png"><img src="baseline/playlists-populated.png" width="170" alt="Playlists → Manual playlist added"></a> | — |  |
| Manual playlist → Detail<br><code>playlist-manual</code> | <a href="baseline/playlist-manual.png"><img src="baseline/playlist-manual.png" width="170" alt="Manual playlist → Detail"></a> | — |  |
| Smart playlist → Detail<br><code>playlist-smart</code> | Pending capture | — |  |
| Add to playlist → Full-screen picker<br><code>playlist-picker</code> | Pending capture | — |  |

### Search, show and episode

| Surface and review ID | Baseline | Revised | Notes |
| --- | --- | --- | --- |
| Search → Discover with keyboard<br><code>search-landing</code> | <a href="baseline/search-landing.png"><img src="baseline/search-landing.png" width="170" alt="Search → Discover with keyboard"></a> | — |  |
| Search → Options<br><code>search-options</code> | <a href="baseline/search-options.png"><img src="baseline/search-options.png" width="170" alt="Search → Options"></a> | — |  |
| Search → Matched shows and episodes<br><code>search-results</code> | <a href="baseline/search-results.png"><img src="baseline/search-results.png" width="170" alt="Search → Matched shows and episodes"></a> | — |  |
| Search → Recent searches<br><code>search-recent</code> | Pending capture | — |  |
| Search → No results<br><code>search-no-results</code> | Pending capture | — |  |
| Search → Show preview<br><code>dialog-show-preview</code> | Pending capture | — |  |
| Show → Followed and expanded artwork<br><code>show-followed</code> | <a href="baseline/show-followed.png"><img src="baseline/show-followed.png" width="170" alt="Show → Followed and expanded artwork"></a> | — |  |
| Show → Unfollowed<br><code>show-unfollowed</code> | Pending capture | — |  |
| Show → Scrolled episode list<br><code>show-episodes</code> | <a href="baseline/show-episodes.png"><img src="baseline/show-episodes.png" width="170" alt="Show → Scrolled episode list"></a> | — |  |
| Show → Bulk selection<br><code>show-selection</code> | Pending capture | — |  |
| Show → Show-wide menu<br><code>menu-show-actions</code> | <a href="baseline/menu-show-actions.png"><img src="baseline/menu-show-actions.png" width="170" alt="Show → Show-wide menu"></a> | — |  |
| Show → Episode row menu<br><code>menu-episode-row</code> | <a href="baseline/menu-episode-row.png"><img src="baseline/menu-episode-row.png" width="170" alt="Show → Episode row menu"></a> | — |  |
| Episode details<br><code>episode-details</code> | <a href="baseline/episode-details.png"><img src="baseline/episode-details.png" width="170" alt="Episode details"></a> | — |  |
| Episode details → Show notes<br><code>episode-details-lower</code> | <a href="baseline/episode-details-lower.png"><img src="baseline/episode-details-lower.png" width="170" alt="Episode details → Show notes"></a> | — |  |
| Episode details → Unavailable<br><code>episode-unavailable</code> | Pending capture | — |  |

### Player, profile and backup

| Surface and review ID | Baseline | Revised | Notes |
| --- | --- | --- | --- |
| Now Playing → Playing<br><code>player-playing</code> | <a href="baseline/player-playing.png"><img src="baseline/player-playing.png" width="170" alt="Now Playing → Playing"></a> | — |  |
| Now Playing → Buffering<br><code>player-buffering</code> | <a href="baseline/player-buffering.png"><img src="baseline/player-buffering.png" width="170" alt="Now Playing → Buffering"></a> | — |  |
| Now Playing → Paused<br><code>player-paused</code> | <a href="baseline/player-paused.png"><img src="baseline/player-paused.png" width="170" alt="Now Playing → Paused"></a> | — |  |
| Now Playing → Chapter artwork<br><code>player-chapter-active</code> | Pending capture | — |  |
| Now Playing → Video<br><code>player-video</code> | Pending capture | — |  |
| Now Playing → Wide reading pane<br><code>player-reading-pane</code> | <a href="baseline/player-reading-pane.png"><img src="baseline/player-reading-pane.png" width="170" alt="Now Playing → Wide reading pane"></a> | — |  |
| Now Playing → Playback error<br><code>player-error</code> | Pending capture | — |  |
| Now Playing → Episode info<br><code>player-episode-info</code> | <a href="baseline/player-episode-info.png"><img src="baseline/player-episode-info.png" width="170" alt="Now Playing → Episode info"></a> | — |  |
| Now Playing → Up Next<br><code>player-up-next</code> | <a href="baseline/player-up-next.png"><img src="baseline/player-up-next.png" width="170" alt="Now Playing → Up Next"></a> | — |  |
| Now Playing → Transcript<br><code>player-transcript</code> | Pending capture | — |  |
| Profile → Local listener<br><code>profile</code> | <a href="baseline/profile.png"><img src="baseline/profile.png" width="170" alt="Profile → Local listener"></a> | — |  |
| Profile → Interests and app links<br><code>profile-lower</code> | <a href="baseline/profile-lower.png"><img src="baseline/profile-lower.png" width="170" alt="Profile → Interests and app links"></a> | — |  |
| Profile → Connected Google account<br><code>profile-signed-in</code> | Pending capture | — |  |
| Library Backup → Disconnected<br><code>library-backup</code> | <a href="baseline/library-backup.png"><img src="baseline/library-backup.png" width="170" alt="Library Backup → Disconnected"></a> | — |  |
| Library Backup → Connected<br><code>library-backup-connected</code> | Pending capture | — |  |
| Open source licenses<br><code>open-source-licenses</code> | <a href="baseline/open-source-licenses.png"><img src="baseline/open-source-licenses.png" width="170" alt="Open source licenses"></a> | — |  |

### Settings pages

| Surface and review ID | Baseline | Revised | Notes |
| --- | --- | --- | --- |
| Settings → Categories<br><code>settings</code> | <a href="baseline/settings.png"><img src="baseline/settings.png" width="170" alt="Settings → Categories"></a> | — | The app bar and the page heading both read Settings. |
| Settings → Dark mode<br><code>settings-dark</code> | <a href="baseline/settings-dark.png"><img src="baseline/settings-dark.png" width="170" alt="Settings → Dark mode"></a> | — |  |
| General → Playback and episode lists<br><code>settings-general</code> | <a href="baseline/settings-general.png"><img src="baseline/settings-general.png" width="170" alt="General → Playback and episode lists"></a> | — |  |
| General → Player and continuous playback<br><code>settings-general-lower</code> | <a href="baseline/settings-general-lower.png"><img src="baseline/settings-general-lower.png" width="170" alt="General → Player and continuous playback"></a> | — |  |
| General → Episode list defaults, Library and App<br><code>settings-general-library</code> | <a href="baseline/settings-general-library.png"><img src="baseline/settings-general-library.png" width="170" alt="General → Episode list defaults, Library and App"></a> | — |  |
| Notifications → Media controls<br><code>settings-notifications</code> | <a href="baseline/settings-notifications.png"><img src="baseline/settings-notifications.png" width="170" alt="Notifications → Media controls"></a> | — |  |
| Notifications → New episodes and reminder<br><code>settings-notifications-lower</code> | <a href="baseline/settings-notifications-lower.png"><img src="baseline/settings-notifications-lower.png" width="170" alt="Notifications → New episodes and reminder"></a> | — |  |
| Appearance → Theme and artwork<br><code>settings-appearance</code> | <a href="baseline/settings-appearance.png"><img src="baseline/settings-appearance.png" width="170" alt="Appearance → Theme and artwork"></a> | — |  |
| Appearance → Widgets, icon and shortcuts<br><code>settings-appearance-lower</code> | <a href="baseline/settings-appearance-lower.png"><img src="baseline/settings-appearance-lower.png" width="170" alt="Appearance → Widgets, icon and shortcuts"></a> | — |  |
| Headphone controls<br><code>settings-headphones</code> | <a href="baseline/settings-headphones.png"><img src="baseline/settings-headphones.png" width="170" alt="Headphone controls"></a> | — |  |
| Storage & data use → Storage<br><code>settings-storage</code> | <a href="baseline/settings-storage.png"><img src="baseline/settings-storage.png" width="170" alt="Storage & data use → Storage"></a> | — |  |
| Storage & data use → Cache and data<br><code>settings-storage-middle</code> | <a href="baseline/settings-storage-middle.png"><img src="baseline/settings-storage-middle.png" width="170" alt="Storage & data use → Cache and data"></a> | — |  |
| Storage & data use → Offline listening<br><code>settings-storage-lower</code> | <a href="baseline/settings-storage-lower.png"><img src="baseline/settings-storage-lower.png" width="170" alt="Storage & data use → Offline listening"></a> | — |  |
| Auto archive<br><code>settings-auto-archive</code> | <a href="baseline/settings-auto-archive.png"><img src="baseline/settings-auto-archive.png" width="170" alt="Auto archive"></a> | — |  |
| Auto download<br><code>settings-auto-download</code> | <a href="baseline/settings-auto-download.png"><img src="baseline/settings-auto-download.png" width="170" alt="Auto download"></a> | — |  |
| Auto download → Scheduling and cleanup<br><code>settings-auto-download-lower</code> | <a href="baseline/settings-auto-download-lower.png"><img src="baseline/settings-auto-download-lower.png" width="170" alt="Auto download → Scheduling and cleanup"></a> | — |  |
| Auto add to Up Next<br><code>settings-auto-up-next</code> | <a href="baseline/settings-auto-up-next.png"><img src="baseline/settings-auto-up-next.png" width="170" alt="Auto add to Up Next"></a> | — |  |
| Import & export<br><code>settings-import-export</code> | <a href="baseline/settings-import-export.png"><img src="baseline/settings-import-export.png" width="170" alt="Import & export"></a> | — |  |
| Import & export → OPML progress<br><code>settings-opml-progress</code> | <a href="baseline/settings-opml-progress.png"><img src="baseline/settings-opml-progress.png" width="170" alt="Import & export → OPML progress"></a> | — |  |
| Import & export → OPML result<br><code>settings-opml-complete</code> | Pending capture | — |  |
| Privacy<br><code>settings-privacy</code> | <a href="baseline/settings-privacy.png"><img src="baseline/settings-privacy.png" width="170" alt="Privacy"></a> | — |  |
| Advanced<br><code>settings-advanced</code> | <a href="baseline/settings-advanced.png"><img src="baseline/settings-advanced.png" width="170" alt="Advanced"></a> | — |  |
| Help & feedback<br><code>settings-help</code> | <a href="baseline/settings-help.png"><img src="baseline/settings-help.png" width="170" alt="Help & feedback"></a> | — |  |
| About<br><code>settings-about</code> | <a href="baseline/settings-about.png"><img src="baseline/settings-about.png" width="170" alt="About"></a> | — |  |
| Appearance → Theme chooser<br><code>menu-theme</code> | <a href="baseline/menu-theme.png"><img src="baseline/menu-theme.png" width="170" alt="Appearance → Theme chooser"></a> | — |  |

### Bottom sheets

| Surface and review ID | Baseline | Revised | Notes |
| --- | --- | --- | --- |
| Customize Inbox<br><code>sheet-customize-inbox</code> | <a href="baseline/sheet-customize-inbox.png"><img src="baseline/sheet-customize-inbox.png" width="170" alt="Customize Inbox"></a> | — |  |
| Customize Inbox → Hidden shows<br><code>sheet-customize-inbox-hidden</code> | Pending capture | — |  |
| YouTube uploads<br><code>sheet-youtube-uploads</code> | Pending capture | — |  |
| YouTube companion<br><code>sheet-youtube-companion</code> | <a href="baseline/sheet-youtube-companion.png"><img src="baseline/sheet-youtube-companion.png" width="170" alt="YouTube companion"></a> | — |  |
| Show Settings → Notifications, downloads and retention<br><code>sheet-show-settings</code> | <a href="baseline/sheet-show-settings.png"><img src="baseline/sheet-show-settings.png" width="170" alt="Show Settings → Notifications, downloads and retention"></a> | — |  |
| Show Settings → Playback and skip controls<br><code>sheet-show-settings-middle</code> | <a href="baseline/sheet-show-settings-middle.png"><img src="baseline/sheet-show-settings-middle.png" width="170" alt="Show Settings → Playback and skip controls"></a> | — |  |
| Show Settings → Episode list and Automatic Up Next<br><code>sheet-show-settings-lower</code> | <a href="baseline/sheet-show-settings-lower.png"><img src="baseline/sheet-show-settings-lower.png" width="170" alt="Show Settings → Episode list and Automatic Up Next"></a> | — |  |
| Show bookmarks<br><code>sheet-show-bookmarks</code> | Pending capture | — |  |
| Show share card<br><code>sheet-show-share-card</code> | <a href="baseline/sheet-show-share-card.png"><img src="baseline/sheet-show-share-card.png" width="170" alt="Show share card"></a> | — |  |
| Folder for show<br><code>sheet-folder-for-show</code> | <a href="baseline/sheet-folder-for-show.png"><img src="baseline/sheet-folder-for-show.png" width="170" alt="Folder for show"></a> | — |  |
| New folder<br><code>sheet-new-folder</code> | <a href="baseline/sheet-new-folder.png"><img src="baseline/sheet-new-folder.png" width="170" alt="New folder"></a> | — |  |
| Edit folder<br><code>sheet-edit-folder</code> | Pending capture | — |  |
| Custom order<br><code>sheet-custom-order</code> | Pending capture | — |  |
| Suggested folders<br><code>sheet-suggested-folders</code> | <a href="baseline/sheet-suggested-folders.png"><img src="baseline/sheet-suggested-folders.png" width="170" alt="Suggested folders"></a> | — |  |
| Share podcast list<br><code>sheet-share-podcast-list</code> | <a href="baseline/sheet-share-podcast-list.png"><img src="baseline/sheet-share-podcast-list.png" width="170" alt="Share podcast list"></a> | — |  |
| Bulk Add to playlist<br><code>sheet-bulk-add-playlist</code> | Pending capture | — |  |
| New smart playlist<br><code>sheet-new-smart-playlist</code> | <a href="baseline/sheet-new-smart-playlist.png"><img src="baseline/sheet-new-smart-playlist.png" width="170" alt="New smart playlist"></a> | — |  |
| New smart playlist → Duration, order and save<br><code>sheet-new-smart-playlist-lower</code> | <a href="baseline/sheet-new-smart-playlist-lower.png"><img src="baseline/sheet-new-smart-playlist-lower.png" width="170" alt="New smart playlist → Duration, order and save"></a> | — |  |
| Edit smart playlist<br><code>sheet-edit-smart-playlist</code> | Pending capture | — |  |
| Add episodes to manual playlist<br><code>sheet-add-playlist-episodes</code> | <a href="baseline/sheet-add-playlist-episodes.png"><img src="baseline/sheet-add-playlist-episodes.png" width="170" alt="Add episodes to manual playlist"></a> | — |  |
| Fix downloads<br><code>sheet-fix-downloads</code> | <a href="baseline/sheet-fix-downloads.png"><img src="baseline/sheet-fix-downloads.png" width="170" alt="Fix downloads"></a> | — |  |
| Mini-player long-press menu<br><code>sheet-mini-player-menu</code> | <a href="baseline/sheet-mini-player-menu.png"><img src="baseline/sheet-mini-player-menu.png" width="170" alt="Mini-player long-press menu"></a> | — |  |
| Player More<br><code>sheet-player-more</code> | <a href="baseline/sheet-player-more.png"><img src="baseline/sheet-player-more.png" width="170" alt="Player More"></a> | — |  |
| Player More → Action priorities<br><code>sheet-player-more-lower</code> | <a href="baseline/sheet-player-more-lower.png"><img src="baseline/sheet-player-more-lower.png" width="170" alt="Player More → Action priorities"></a> | — |  |
| Playback Settings → App defaults<br><code>sheet-playback-settings-default</code> | <a href="baseline/sheet-playback-settings-default.png"><img src="baseline/sheet-playback-settings-default.png" width="170" alt="Playback Settings → App defaults"></a> | — |  |
| Playback Settings → Player scope<br><code>sheet-playback-settings-player</code> | <a href="baseline/sheet-playback-settings-player.png"><img src="baseline/sheet-playback-settings-player.png" width="170" alt="Playback Settings → Player scope"></a> | — |  |
| Bedtime → Setup<br><code>sheet-bedtime</code> | <a href="baseline/sheet-bedtime.png"><img src="baseline/sheet-bedtime.png" width="170" alt="Bedtime → Setup"></a> | — |  |
| Bedtime → Episode, chapter and restart controls<br><code>sheet-bedtime-lower</code> | <a href="baseline/sheet-bedtime-lower.png"><img src="baseline/sheet-bedtime-lower.png" width="170" alt="Bedtime → Episode, chapter and restart controls"></a> | — |  |
| Bedtime → Active<br><code>sheet-bedtime-active</code> | <a href="baseline/sheet-bedtime-active.png"><img src="baseline/sheet-bedtime-active.png" width="170" alt="Bedtime → Active"></a> | — |  |
| Chapters<br><code>sheet-player-chapters</code> | <a href="baseline/sheet-player-chapters.png"><img src="baseline/sheet-player-chapters.png" width="170" alt="Chapters"></a> | — |  |
| Episode bookmarks<br><code>sheet-episode-bookmarks</code> | <a href="baseline/sheet-episode-bookmarks.png"><img src="baseline/sheet-episode-bookmarks.png" width="170" alt="Episode bookmarks"></a> | — |  |
| Now Playing bookmarks<br><code>sheet-player-bookmarks</code> | <a href="baseline/sheet-player-bookmarks.png"><img src="baseline/sheet-player-bookmarks.png" width="170" alt="Now Playing bookmarks"></a> | — |  |
| Now Playing bookmarks → Saved moment<br><code>sheet-player-bookmarks-populated</code> | <a href="baseline/sheet-player-bookmarks-populated.png"><img src="baseline/sheet-player-bookmarks-populated.png" width="170" alt="Now Playing bookmarks → Saved moment"></a> | — |  |
| Bookmark note editor<br><code>sheet-bookmark-note</code> | <a href="baseline/sheet-bookmark-note.png"><img src="baseline/sheet-bookmark-note.png" width="170" alt="Bookmark note editor"></a> | — |  |
| Share episode<br><code>sheet-share-episode</code> | <a href="baseline/sheet-share-episode.png"><img src="baseline/sheet-share-episode.png" width="170" alt="Share episode"></a> | — |  |
| Episode share card<br><code>sheet-episode-share-card</code> | <a href="baseline/sheet-episode-share-card.png"><img src="baseline/sheet-episode-share-card.png" width="170" alt="Episode share card"></a> | — |  |
| QR code<br><code>sheet-episode-qr</code> | <a href="baseline/sheet-episode-qr.png"><img src="baseline/sheet-episode-qr.png" width="170" alt="QR code"></a> | — |  |
| Create clip<br><code>sheet-create-clip</code> | <a href="baseline/sheet-create-clip.png"><img src="baseline/sheet-create-clip.png" width="170" alt="Create clip"></a> | — |  |
| Play on Sonos<br><code>sheet-sonos</code> | <a href="baseline/sheet-sonos.png"><img src="baseline/sheet-sonos.png" width="170" alt="Play on Sonos"></a> | — |  |
| Having trouble?<br><code>sheet-playback-help</code> | Pending capture | — |  |
| Up Next order<br><code>sheet-up-next-order</code> | <a href="baseline/sheet-up-next-order.png"><img src="baseline/sheet-up-next-order.png" width="170" alt="Up Next order"></a> | — |  |
| Queue History → Empty<br><code>sheet-queue-history-empty</code> | <a href="baseline/sheet-queue-history-empty.png"><img src="baseline/sheet-queue-history-empty.png" width="170" alt="Queue History → Empty"></a> | — |  |
| Queue History → Snapshots<br><code>sheet-queue-history-populated</code> | Pending capture | — |  |
| Queue History → Snapshot details<br><code>sheet-queue-history-details</code> | Pending capture | — |  |
| Listening stats<br><code>sheet-listening-stats</code> | <a href="baseline/sheet-listening-stats.png"><img src="baseline/sheet-listening-stats.png" width="170" alt="Listening stats"></a> | — |  |
| Listening stats → Time saved and recent days<br><code>sheet-listening-stats-lower</code> | <a href="baseline/sheet-listening-stats-lower.png"><img src="baseline/sheet-listening-stats-lower.png" width="170" alt="Listening stats → Time saved and recent days"></a> | — |  |
| Your year in podcasts<br><code>sheet-your-year</code> | <a href="baseline/sheet-your-year.png"><img src="baseline/sheet-your-year.png" width="170" alt="Your year in podcasts"></a> | — |  |
| Media action order<br><code>sheet-media-action-order</code> | <a href="baseline/sheet-media-action-order.png"><img src="baseline/sheet-media-action-order.png" width="170" alt="Media action order"></a> | — |  |
| New episode actions<br><code>sheet-new-episode-actions</code> | <a href="baseline/sheet-new-episode-actions.png"><img src="baseline/sheet-new-episode-actions.png" width="170" alt="New episode actions"></a> | — |  |
| Automatic playlist downloads<br><code>sheet-automatic-playlist-downloads</code> | <a href="baseline/sheet-automatic-playlist-downloads.png"><img src="baseline/sheet-automatic-playlist-downloads.png" width="170" alt="Automatic playlist downloads"></a> | — |  |
| Automatic Up Next podcasts<br><code>sheet-automatic-up-next-podcasts</code> | <a href="baseline/sheet-automatic-up-next-podcasts.png"><img src="baseline/sheet-automatic-up-next-podcasts.png" width="170" alt="Automatic Up Next podcasts"></a> | — |  |
| Manual cleanup<br><code>sheet-manual-cleanup</code> | Pending capture | — |  |
| Import from another app<br><code>sheet-import-guide</code> | <a href="baseline/sheet-import-guide.png"><img src="baseline/sheet-import-guide.png" width="170" alt="Import from another app"></a> | — |  |

### Dialogs and system handoffs

| Surface and review ID | Baseline | Revised | Notes |
| --- | --- | --- | --- |
| Follow an RSS feed<br><code>dialog-rss</code> | <a href="baseline/dialog-rss.png"><img src="baseline/dialog-rss.png" width="170" alt="Follow an RSS feed"></a> | — |  |
| Open a YouTube link<br><code>dialog-youtube-link</code> | <a href="baseline/dialog-youtube-link.png"><img src="baseline/dialog-youtube-link.png" width="170" alt="Open a YouTube link"></a> | — |  |
| Clear recent searches<br><code>dialog-clear-search</code> | Pending capture | — |  |
| Import OPML from a link<br><code>dialog-opml-link</code> | <a href="baseline/dialog-opml-link.png"><img src="baseline/dialog-opml-link.png" width="170" alt="Import OPML from a link"></a> | — |  |
| Listening reminder time<br><code>dialog-reminder-time</code> | <a href="baseline/dialog-reminder-time.png"><img src="baseline/dialog-reminder-time.png" width="170" alt="Listening reminder time"></a> | — |  |
| Stream on mobile data<br><code>dialog-stream-mobile</code> | Pending capture | — |  |
| Your name<br><code>dialog-name</code> | <a href="baseline/dialog-name.png"><img src="baseline/dialog-name.png" width="170" alt="Your name"></a> | — |  |
| Reset listening stats<br><code>dialog-reset-stats</code> | Pending capture | — |  |
| New playlist<br><code>dialog-new-playlist</code> | <a href="baseline/dialog-new-playlist.png"><img src="baseline/dialog-new-playlist.png" width="170" alt="New playlist"></a> | — |  |
| Rename playlist<br><code>dialog-rename-playlist</code> | <a href="baseline/dialog-rename-playlist.png"><img src="baseline/dialog-rename-playlist.png" width="170" alt="Rename playlist"></a> | — |  |
| Delete playlist<br><code>dialog-delete-playlist</code> | <a href="baseline/dialog-delete-playlist.png"><img src="baseline/dialog-delete-playlist.png" width="170" alt="Delete playlist"></a> | — |  |
| Smart playlist → Choose shows<br><code>dialog-smart-choose-shows</code> | <a href="baseline/dialog-smart-choose-shows.png"><img src="baseline/dialog-smart-choose-shows.png" width="170" alt="Smart playlist → Choose shows"></a> | — |  |
| Smart playlist → Choose folder<br><code>dialog-smart-choose-folder</code> | <a href="baseline/dialog-smart-choose-folder.png"><img src="baseline/dialog-smart-choose-folder.png" width="170" alt="Smart playlist → Choose folder"></a> | — |  |
| Clear Up Next<br><code>dialog-clear-queue</code> | <a href="baseline/dialog-clear-queue.png"><img src="baseline/dialog-clear-queue.png" width="170" alt="Clear Up Next"></a> | — |  |
| Mark all episodes as listened<br><code>dialog-mark-show-listened</code> | Pending capture | — |  |
| Download show episodes<br><code>dialog-show-download-all</code> | Pending capture | — |  |
| Archive all played episodes<br><code>dialog-show-archive-all</code> | Pending capture | — |  |
| Replace this library<br><code>dialog-restore-library</code> | Pending capture | — |  |
| Android → OPML picker<br><code>system-opml-picker</code> | <a href="baseline/system-opml-picker.png"><img src="baseline/system-opml-picker.png" width="170" alt="Android → OPML picker"></a> | — |  |
| Android → Media notification<br><code>system-media-notification</code> | <a href="baseline/system-media-notification.png"><img src="baseline/system-media-notification.png" width="170" alt="Android → Media notification"></a> | — |  |
| Android → Share chooser<br><code>system-share-chooser</code> | <a href="baseline/system-share-chooser.png"><img src="baseline/system-share-chooser.png" width="170" alt="Android → Share chooser"></a> | — |  |
| Android → Compact widget<br><code>system-widget-compact</code> | Pending capture | — |  |
| Android → Wide widget<br><code>system-widget-wide</code> | Pending capture | — |  |

<!-- screenshot-table-end -->

## Release checks

- [ ] Identify the primary action and read the title and essential metadata at a glance on each screen.
- [ ] Check type hierarchy, line breaks, alignment, gutters, corner joins, row spacing, icon scale, disabled states and consistency across related surfaces.
- [ ] Check light and dark, bright and dark artwork, missing artwork, system bars, contrast, and neutral loading/canvas/chrome. Profile, Stats and Settings use the fixed lavender, peach, sky, blush and butter palette with black or white ink.
- [ ] Check carousel peek and top-card-only stroke, dominant show palette, soft secondary player actions and saturated play/pause and progress.
- [ ] Check connected action groups, selected and pressed shape changes, haptic settings, reduced motion, ripple bounds, and actions during motion.
- [ ] Check floating bottom chrome with and without a current episode. Content scrolls behind it. Last rows in lists and grids clear its measured height.
- [ ] Check small phone, portrait and landscape, tablet, book/tabletop fold posture, system gesture and three-button navigation, keyboard and display cutouts.
- [ ] Check large font and display size, long titles, long translations, right-to-left, TalkBack names and traversal, keyboard focus, and touch target spacing.
- [ ] Check loading, offline, errors and retry, empty, populated, selected, disabled and destructive states. Context should survive cancel, Back, rotation and temporary interruption wherever supported.
- [ ] Check high-volume feeds, large library, long queue, and fast scrolling on a **physical entry-level low-RAM Android phone**. Look for placeholder stalls, frame drops, memory pressure and delays after opening details. Record separately from emulator and Pixel checks.
- [ ] Check release build and real system handoffs separately from debug emulator screenshots.
- [ ] Review and approve each revised surface. Resolve open findings and missing release evidence before signing off.

## Shared components

- [ ] App bars — title, scroll behavior, back icon, trailing actions, system bar blend and contrast.
- [ ] Bottom navigation toolbar — selected indicator, icon and label, touch height and gesture clearance.
- [ ] Navigation rail and sidebar — selected indicator, labels, focus, orientation and pane width.
- [ ] Floating mini-player — artwork crop, title and show ellipsis, transport hit areas and queue badge.
- [ ] Filled, tonal, outlined and text buttons — primary hierarchy, loading, disabled and label wrapping.
- [ ] Icon buttons — optical alignment, pressed shape, selected state, labels and unavailable actions.
- [ ] Connected button groups — first, middle, last and single shapes, spacing, overflow and pressed movement.
- [ ] Episode transport — play/pause morph, buffering, skip labels and spacing in all widths.
- [ ] Sliders and steppers — wave track, progress gap, current value, disabled state, touch and accessibility.
- [ ] Linear, circular and loading indicators — sizing, neutral initial colors, progress state and space reserved.
- [ ] Section headings — typography, alignment, counts, supporting text, and section spacing.
- [ ] Settings segments — first, middle and last corners, title/summary alignment, disabled rows and long text.
- [ ] List and episode rows — leading artwork, metadata/status, trailing controls, truncation and pressed feedback.
- [ ] Swipe actions — revealed actions, label fit, icon contrast, dismissal and selection interaction.
- [ ] Checkboxes, switches and radio buttons — on/off, selected, disabled, row tap and accessible labels.
- [ ] Action pills, filter chips and choice menus — selection, count, truncation, ripple, horizontal scroll and clear state.
- [ ] Inputs — search and text field borders, placeholder/focus, keyboard, clear and validation states.
- [ ] Cards, cover art and fallbacks — crop, palette extraction, dark/light artwork, edge fade and missing images.
- [ ] Avatars, shaped icons and artwork badges — visible silhouettes, pastel ink contrast, count and new-dot legibility.
- [ ] Empty and error views — copy, artwork/icon, action emphasis, actionable retry and spacing.
- [ ] Snackbars, toasts and menus — wrapping, placement over controls, Undo, constrained width and accessibility.
- [ ] Sheets and dialogs — scrim, container contrast, edge insets, close/confirm placement and focus restoration.
- [ ] Shared swipe, navigation and sheet motion — entry, exit, interruption, reduced motion and state continuity.

## Screens and screen states

### Launch and first run

- [ ] Initial load, cold start, return to saved route and library/profile recovery paths.
- [ ] Cold start with the previous episode in Android media resumption. On the review emulator, one start stalled at the splash while the main thread waited in the legacy Media3 browser connection. Captures resumed after force-stopping Brink and temporarily disabling Android media resumption on that emulator.
- [ ] Welcome with cover wall and neutral fallback, Google action, local-only option, and already-use-Brink restore entry.
- [ ] Welcome restore with its own back header, both local file and Drive paths.
- [ ] Name entry, empty or prefilled name, keyboard and Next/Back.
- [ ] Interests, each chip selected/unselected, selected count, skip and re-personalize flow.
- [ ] Ready, signed-in and local-only copy, hints and Start listening.
- [ ] Library startup failure and restoring/working states, including access to backup.

### Inbox

- [ ] Empty/new listener with Discover entry, small-library compact layout and followed-shows section.
- [ ] Single feature card, artwork carousel with adjacent peeks, long episode metadata, and active-card Play/Queue/Download group.
- [ ] Continue listening with one episode and with a scrolling rail. Review Resume/Pause, minutes left, progress and download states.
- [ ] New releases in comfortable and compact rows, day and show groups, and flat list.
- [ ] Scope and length/genre chips, selected/count states, empty filtered results, refresh and next batch.
- [ ] Episode overflow, group archive actions, hide-show Undo and bulk archive Undo.
- [ ] Selection mode, clipped menus, all visible vs partial selection and cancel.

### Up Next and navigation

- [ ] Expanded nav toolbar with Inbox, Up Next, Library and Search selected in turn. Check profile access and route Back behavior.
- [ ] Tablet navigation rail, selected and unselected states, and focus. The compact bottom-navigation implementation is held in expanded mode by the current phone route.
- [ ] Mini-player expanded and compact, empty queue, queue count, artwork, progress if shown, buffering, playing and paused, skip and long press.
- [ ] Up Next empty, current episode only and populated queue. Review time summary, current row, queued state and any automatic additions.
- [ ] Queue long-press reordering, drag to edge, swipe actions, selected rows, bulk remove and playback after edits.
- [ ] Up Next opened from the mini-player and from the full player. Check forced dark mode and return to playback.

### Library and collections

- [ ] Empty and small library, populated shortcuts, followed show count, badges off/count/dot, large grid, small grid and list.
- [ ] Folders strip, Unfiled, open folder, empty folder, long names, member preview and folder controls.
- [ ] Downloads with no items, downloaded, queued, waiting, downloading, failed and repaired files. Check storage totals, quick actions, selection and removal.
- [ ] Downloads chips — All, In progress, Offline and Failed.
- [ ] Manage downloads — Stop active downloads, Clear failed downloads, Retry failed downloads, Delete played downloads, Delete all downloads, Delete unplayed downloads and Delete in-progress downloads.
- [ ] Liked empty and populated, row play/queue/download/more and bulk actions.
- [ ] Bookmarks empty and populated, search, sorting, timestamps, notes, play from bookmark, edit, delete and missing episode.
- [ ] Playlists index with manual and smart playlists, empty index, new actions and counts.
- [ ] Manual playlist detail, empty and populated, add/remove, reorder and Play/Add to Up Next.
- [ ] Smart playlist detail, no matches and populated, refresh, edit rules and resolved membership/count.
- [ ] Full-screen Add to playlist picker, empty and populated, creation from picker, duplicate/already-added state.
- [ ] Listening history empty and populated, timestamps/order, episode navigation and paging.
- [ ] Files empty and populated, Import audio, local artwork fallback, sort, rename/delete and queue behavior.
- [ ] Unavailable or invalid collection and missing content fallback where reachable.

### Search, show and episode

- [ ] Search landing, keyboard shown/hidden, recent terms, clearing history and category chips.
- [ ] Discover charts and category results, topic/region changes, artwork rows, recommendations and available YouTube entry points.
- [ ] Local and online search results, matched shows and episodes, long search, no results, loading, offline/local-only and online failure.
- [ ] Show preview before opening the full show.
- [ ] Show unfollowed, followed and loading/refresh errors. Check artwork edge fades, toolbar scrolled/unscrolled, byline, genre, notes expansion, website/support, network and related shows.
- [ ] Show episode list for Episodes, In progress, Liked, Completed and Archived, plus Show archived. Check sort/group, season/bonus/trailer rows, paging, archiving and selection.
- [ ] Episode details from lists and external links. Check artwork, identity, duration, date, details, show notes, rich links, actions, processing and missing/deleted episode fallback.
- [ ] Episode video and YouTube companion, transcripts, chapters, bookmarks, import-file cases, and audio/download/queue/like/played/archived action states.

### Full player, profile and backup

- [ ] Now Playing stacked, landscape, tablet reading pane, foldable book and tabletop. Check audio artwork, chapter artwork, notes pane and video, including the compact video surface.
- [ ] Playing, paused, buffering, duration unknown, ended, stream blocked, offline, playback error, retry and recovery.
- [ ] Progress and chapter markers, elapsed and remaining time, skip, seek, speed, artwork linking to show, transport morphs, shortcut rail, More and overflow.
- [ ] Chapter navigation in the player, no chapters, current chapter and changed artwork.
- [ ] Chapter inclusion checkbox and its selected/skipped labels.
- [ ] Publisher-marked ad chapter Skip and Undo when offered.
- [ ] Ad chapters keep the artwork and colours of the content before them, including after Skip and Undo.
- [ ] Settings › Playback › Skip publisher-marked ads: jumps once per ad, "Skipped a publisher-marked ad" with Undo for about 10 seconds, ad plays after Undo or a seek back into it; no jump on Cast, publisher video or a chapter sleep timer.
- [ ] Player Episode info and player Up Next.
- [ ] Transcript page with synced/unsynced, loading/failed/unavailable, search, count, previous/next match, follow-scroll and seek states.
- [ ] Transcript passage Bookmark and Share actions, sheet transitions and restoration of reading position.
- [ ] Profile, local identity, Google signed-in and account loading/error, avatar, name, topics, stats shortcut, saved collection shortcuts and Sign out.
- [ ] Settings landing and each of its 13 pages in the next section, including headings, category summaries, long labels and back-stack behavior.
- [ ] Open-source licenses page, entry chips, selected license text, Save a copy and error state.
- [ ] Library Backup disconnected, connected and busy. Review last backup, empty/populated restore list, refresh, success/error, local file actions, and recovery after restore.

## Settings and choices

For each row, inspect the default, selected value, available options and disabled state when present. Change the value, revisit the screen, and check where its effect appears. For controls with drafts, exercise both Apply and Cancel.

### General

- [ ] Speed and effects entry and current speed/trim summary.
- [ ] Skip silence.
- [ ] Voice boost.
- [ ] Episode row button — Play or Download.
- [ ] Up Next swipe — Play next or Play last.
- [ ] Play Up Next on tap.
- [ ] Keep screen awake.
- [ ] Open player when playback starts.
- [ ] Adjust remaining time.
- [ ] Autoplay.
- [ ] Intelligent playback resumption.
- [ ] Play over notifications — Never, Lower volume or Always.
- [ ] Follow shows you play.
- [ ] Episode list defaults — Apply to existing podcasts.
- [ ] Episode list defaults — Sort episodes by newest, oldest, title A–Z or Z–A, shortest or longest.
- [ ] Episode list defaults — Group episodes by no grouping, downloaded, unplayed, seasons or liked.
- [ ] Show archived episodes.
- [ ] Discover and search region — device region and explicit storefronts.
- [ ] Haptic feedback.

### Notifications

- [ ] Custom media actions.
- [ ] Media action order — Playback speed, Mark as played, Next episode, Archive and Like. Check inclusion, reorder and display on lock screen, notification and car.
- [ ] Show played episodes in the car.
- [ ] Skip buttons — skip intervals versus previous and next episodes.
- [ ] Artwork on lock screen.
- [ ] Hide notification when paused.
- [ ] New episode actions — Play, Play next, Play last, Archive and Download. Check order and the three-action limit.
- [ ] Sound and vibration — Android notification channel settings and return.
- [ ] Daily listening reminder — disabled, enabled, and notification permission allowed/denied.
- [ ] Reminder time — time picker, 12/24-hour format, save and cancel.

### Appearance

- [ ] Theme — Follow system, Light and Dark.
- [ ] App language — Device language and all locales shipped in the menu. Check Arabic right-to-left, translated strings with long labels, and regional English, Spanish, French and Chinese variants.
- [ ] Dark Up Next.
- [ ] Episode artwork — Home.
- [ ] Episode artwork — Player and mini-player.
- [ ] Episode artwork — Up Next.
- [ ] Episode artwork — Episode lists and pages.
- [ ] Refresh all artwork — loading, fallback, repopulation.
- [ ] Wallpaper colours for widgets.
- [ ] App icon — Brink orange, Black, White and Graphite; launcher continuity.
- [ ] Compact player widget pin.
- [ ] Wide player widget pin.
- [ ] Resume listening shortcut pin.
- [ ] Downloads shortcut pin.

### Storage & data use

- [ ] Storage and free-space summary, initially measuring and loaded.
- [ ] Save new downloads to — phone and removable storage, including unavailable SD card.
- [ ] Move existing downloads — both destination confirmations and progress.
- [ ] Manual cleanup — Played.
- [ ] Manual cleanup — Unplayed.
- [ ] Manual cleanup — In progress.
- [ ] Manual cleanup — Include liked episodes.
- [ ] Manual cleanup — affected count/size, disabled zero-result action and cleanup completion.
- [ ] Clear streaming cache.
- [ ] Clear artwork cache.
- [ ] Add imported files to Up Next.
- [ ] Delete files after playing.
- [ ] Refresh podcasts in the background.
- [ ] Show refresh progress.
- [ ] Warn before streaming on mobile data.
- [ ] Play video as audio.
- [ ] Fix downloads — Check files, Stop check, Check again, progress, repaired links, missing/unverified files and completion or failure.
- [ ] Downloads on mobile data.

### Auto archive

- [ ] Archive played episodes — Never, after playing, 24 hours, 2 days or 1 week.
- [ ] Archive inactive episodes — Never, 24 hours, 2 days, 1 week, 2 weeks, 30 or 90 days.
- [ ] Include liked episodes.

### Auto download

- [ ] Automatic downloads.
- [ ] Download Up Next.
- [ ] Download when following.
- [ ] Download playlists automatically — no playlists, manual playlist and smart playlist.
- [ ] Playlist download limit — all matching and 5, 10, 20, 40 or 100 episodes.
- [ ] Limit per show — 1, 2, 3, 5 or 10 episodes.
- [ ] Only on Wi-Fi.
- [ ] Only while charging.
- [ ] Clean up played automatic downloads.

### Auto add to Up Next

- [ ] Auto-add limit — 10, 25, 50, 100, 200 and 500 pending episodes.
- [ ] When the limit is reached — Stop adding or Only add to top, with the corresponding summary.
- [ ] Choose podcasts — filter followed podcasts, empty search and Show more.
- [ ] Per-podcast rule — Off, Play next and Play last.

### Headphone controls

- [ ] Previous button — Skip back, Skip forward or Add bookmark.
- [ ] Next button — Skip back, Skip forward or Add bookmark.
- [ ] Bookmark confirmation sound, including when a headset action is set to Add bookmark.

### Import & export

- [ ] Import from another app — each guide section and both OPML entry points.
- [ ] Import OPML file — picker, progress, completion, errors, duplicates and Stop import.
- [ ] Import OPML from a link — empty/invalid field, valid URL and loading/failure.
- [ ] Export podcasts (OPML) — busy, picker and result.
- [ ] Library Backup entry.
- [ ] Restore library entry and preview.

### Privacy, Advanced, Help & feedback and About

- [ ] Privacy disclosure and Privacy policy handoff.
- [ ] Prioritise seek accuracy.
- [ ] Cache whole episode while streaming.
- [ ] Playback problems and conditional Retry playback.
- [ ] Share diagnostics, Help on the web and cancellation.
- [ ] Rate Brink, Brink website, Open source licenses, app version and build label.

### Playback Settings

- [ ] Apply changes to — All podcasts or This show.
- [ ] Playback speed — decrement, reset, increment, slider and visible value from 0.5× to 5×.
- [ ] Trim silence — Off, Mild, Medium or Maximum.
- [ ] Voice boost — global and show scope.
- [ ] Use app skip intervals.
- [ ] Skip back — 5, 10, 15, 20, 30, 45, 60, 90 or 120 seconds.
- [ ] Skip forward — same options, independent selection.
- [ ] Skip intro — Off, 15, 30, 45, 60, 90, 120, 180, 300 or 600 seconds.
- [ ] Skip outro — same options, independent selection.
- [ ] Resume rewind.
- [ ] Headphone Previous action.
- [ ] Headphone Next action.
- [ ] Conditional Bookmark confirmation sound.
- [ ] Apply and Cancel, including an unchanged draft and the unavailable state.

### Show Settings

- [ ] New episodes notifications.
- [ ] Download new episodes.
- [ ] Episode limit — app default or 1, 2, 3, 5 or 10.
- [ ] Archive played episodes — inherited and show-specific.
- [ ] Archive inactive episodes — inherited and show-specific.
- [ ] Keep latest episodes — all, 1, 2, 5 or 10.
- [ ] Custom playback.
- [ ] Playback speed.
- [ ] Trim silence.
- [ ] Voice boost.
- [ ] Custom skip intervals.
- [ ] Skip back.
- [ ] Skip forward.
- [ ] Skip intro.
- [ ] Skip outro.
- [ ] Resume rewind.
- [ ] Episode list — Use app defaults.
- [ ] Episode list — Sort episodes.
- [ ] Episode list — Group episodes.
- [ ] Add new episodes to Automatic Up Next.
- [ ] Smart playlist membership — selected shows, inherited folder and all-followed variants.
- [ ] Priority show.
- [ ] Add show to Home screen.
- [ ] Done and Back.

### Inbox and Library

- [ ] Inbox Sort — Newest, Oldest, Shortest and Longest.
- [ ] Inbox Show refinement — All, Unplayed and Starred, including clearing the selection.
- [ ] Inbox Group — By day, By show or No grouping.
- [ ] Inbox Rows — Comfortable or Compact.
- [ ] Inbox Releases from — last 3, 7 or 14 days.
- [ ] Inbox Hide played.
- [ ] Inbox Length & genre filters.
- [ ] Inbox duration facets — Under 30 min and 30 min+.
- [ ] Inbox genre facets — True Crime, Technology, Business, Science, History, Comedy, News, Sport, Health & Fitness, Music, Ideas & Interviews, and Culture & Arts when present.
- [ ] Inbox All scope locked as visible.
- [ ] Inbox Today scope visibility.
- [ ] Inbox Yesterday scope visibility.
- [ ] Inbox This week scope visibility.
- [ ] Inbox Priority scope visibility.
- [ ] Inbox Hidden shows and Unhide.
- [ ] Library layout — Large grid, Small grid or List.
- [ ] Library badges — Off, Unplayed count or New episode dot.
- [ ] Library sort — Name, Latest release, Recently played, Date followed or Custom order.
- [ ] Folder sort — Use library order and per-folder overrides where offered.
- [ ] Hide fully played podcasts / Show fully played podcasts.
- [ ] Custom ordering — earlier/later, boundary states and result.
- [ ] Folder editor — name.
- [ ] Folder editor — default and all color swatches.
- [ ] Folder editor — followed show checkboxes, membership count and save.
- [ ] Files sort — Newest added, Oldest added, Title A–Z, Title Z–A, Shortest or Longest.
- [ ] Bookmark sort in Library — Newest saved, Oldest saved or Episode position.
- [ ] Bookmark sort in show context.
- [ ] Bookmark sort in episode context.
- [ ] Bookmark sort in player context.
- [ ] Up Next shuffle toggle and current-order result.
- [ ] Up Next order — Newest to oldest, Oldest to newest, Shortest remaining first, Longest remaining first, Clear Up Next and Save as playlist.
- [ ] Queue History — snapshot details, Add missing and Replace queue.

### Playlists, Bedtime, Profile and Backup

- [ ] Manual playlist name — create, rename, blank and long name.
- [ ] Smart playlist name.
- [ ] Smart playlist inclusion — selected shows / all followed shows.
- [ ] Smart playlist folder.
- [ ] Smart playlist played status.
- [ ] Smart playlist download status.
- [ ] Smart playlist liked only.
- [ ] Smart playlist include archived.
- [ ] Smart playlist Released — Any time, Last 24 hours, Last 3, 7, 14 or 31 days.
- [ ] Smart playlist minimum minutes.
- [ ] Smart playlist maximum minutes and invalid-range message.
- [ ] Smart playlist media type.
- [ ] Smart playlist episode order.
- [ ] Bedtime — 15 min, 30 min and 1 hour presets.
- [ ] Bedtime — custom duration stepper and bounds.
- [ ] Bedtime — end of episodes count and availability.
- [ ] Bedtime — end of chapters count and availability.
- [ ] Bedtime — +1 minute, +5 minutes, end of episode/chapter from an active timer.
- [ ] Bedtime — change timer, restart, restart previous timer and cancel.
- [ ] Bedtime — Auto restart.
- [ ] Bedtime — Shake to restart, with and without supported sensor.
- [ ] Player More — include/omit each visible action, move earlier/later and Reset to default.
- [ ] Profile — Your name.
- [ ] Profile — Your topics and selected count.
- [ ] Profile — Personalize again.
- [ ] Profile — Sign out.
- [ ] Listening stats — Record detailed listening stats.
- [ ] Listening stats — Reset and Your year.
- [ ] Library Backup — Connect Google Drive and Disconnect Google Drive.
- [ ] Library Backup — Back up automatically.
- [ ] Library Backup — Wi-Fi only.
- [ ] Library Backup — Back up now, Refresh and pick a restore point.
- [ ] Library Backup — Recover previous library, Export backup file and Restore backup file.

## Bottom sheets

Review each sheet’s title, handle or close button, scrim and background, scroll edges, keyboard and navigation-bar clearance, Back/drag/outside dismissal, draft behavior and focus return. Check the full-screen presentation where a sheet adapts to a foldable.

### Inbox, search, show and library

- [ ] **Customize Inbox** — Layout, Filters, Hidden shows and Done.
- [ ] **YouTube uploads** — title, matching uploads, channel or playlist links, loading, empty and error.
- [ ] **YouTube companion** — episode match, direct link, candidates and open externally.
- [ ] **Show Settings** — sections, inherited values, smart playlist membership, shortcut and Done.
- [ ] **Show bookmarks** — long show title, search/sort, empty and populated, bookmark actions.
- [ ] **Show share card** — Square, Story and Landscape previews, generating, share target and error.
- [ ] **Folder for show** — membership choices, new folder name, Create and add, and Remove from folder.
- [ ] **New folder** — name, colors, select shows and save.
- [ ] **Edit folder** — prefilled state, membership removal and cancel.
- [ ] **Custom order** — earlier/later controls, first and last item, long list.
- [ ] **Suggested folders** — empty, suggestions, suggested membership/count and accept.
- [ ] **Share podcast list** — library and folder entry points, list name and count, share card and OPML.
- [ ] **Bulk Add to playlist** — no playlists, one and multiple selected episodes, target and completion.
- [ ] **New smart playlist** — creation, keyboard, selectors, validation and save.
- [ ] **Edit smart playlist** — existing rules, changed values and cancel.
- [ ] **Add episodes to manual playlist** — search, selection, already-added state, long list and Add.
- [ ] **Fix downloads** — both Settings and Downloads entry points, empty and repairable data, completion and error.

### Playback and queue

- [ ] **Mini-player long-press menu** — dynamic title, Mark as played, End playback, Clear Up Next and Open Up Next.
- [ ] **Player More** — visible actions, priority order editor, conditional Sonos and episode actions handoff.
- [ ] **Playback Settings (app defaults)** — opened from General and Headphone controls.
- [ ] **Playback Settings (player)** — All podcasts/This show, conditional controls and floating Apply/Cancel.
- [ ] **Bedtime setup** — presets, stepper, countdown and episode/chapter limits.
- [ ] **Bedtime active** — countdown, restart, cancel, extend and alternate ending.
- [ ] **Chapters** — indexed list, current chapter, seek, unavailable/loading and artwork variants.
- [ ] **Episode bookmarks** — episode details entry, add timestamp, note, sort, edit and remove.
- [ ] **Bookmark note editor within the sheet** — note, transcript excerpt, timestamp, keyboard, Save note and Cancel.
- [ ] **Now Playing bookmarks** — player entry, current-position affordance, seek and return to playback.
- [ ] **Share episode** — link, media links, availability, share-at-position and subviews.
- [ ] **Share card** — Square, Story and Landscape, Cover/Editorial/Split/Minimal style, optional caption, preview, retry and Share.
- [ ] **QR code** — scannability, preview and Share.
- [ ] **Create clip** — start/end trim, position nudges, preview, generating/progress, share and failure.
- [ ] **Sonos** — discovery, no speakers, available, connecting, active and failure.
- [ ] **Having trouble?** — context, repair advice, retry and share diagnostics.
- [ ] **Up Next order** — all order actions, Clear Up Next and Save as playlist.
- [ ] **Queue History** — empty/populated, snapshot rows and details, restore choices and related confirmations.

### Profile and settings

- [ ] **Listening stats** — zero and populated totals, time saved, recent days, recording and annual recap entry.
- [ ] **Your year in podcasts** — empty/populated recap, shapes, top shows and share result.
- [ ] **Media action order** — order, toggle, move controls, bounds and disabled state.
- [ ] **New episode actions** — toggle list, selection numbering and max count.
- [ ] **Automatic playlist downloads** — empty entry state, manual/smart options, per-playlist limit.
- [ ] **Automatic Up Next podcasts** — followed shows, search, three rule values, more results and no matches.
- [ ] **Manual cleanup** — switches, estimate/count and removal.
- [ ] **Import from another app** — supported app instructions, file/link actions and return.
- [ ] **Legacy sheet implementations** — Auto archive and the alternate Automatic playlist downloads card are defined without a current navigation entry. Recheck their reachability when adjacent code changes.

## Dialogs, menus and feedback

- [ ] Show preview, Clear recent searches, Follow an RSS feed, Open a YouTube link and Import podcast list.
- [ ] Your name, Sign out of Google, Reset listening stats and Disconnect Google Drive.
- [ ] Replace this library, Recover previous library and restoring progress dialog.
- [ ] Import OPML from a link, Listening reminder time and Stream on mobile data.
- [ ] New playlist, Rename playlist, Delete playlist, Replace Up Next from playlist, and smart playlist Choose shows/Choose folder.
- [ ] Delete folder, Move downloads to SD card/phone storage, and bulk download-management confirmation for each enabled action.
- [ ] Clear Up Next from queue and mini-player, Clear queue history, and queue history replacement/merge paths.
- [ ] Archive episode, Inbox group and older archive, bulk archive, bulk removal, bookmark note, Rename file and Delete file.
- [ ] Show overflow — Download all, Archive all played, Unarchive all, and mark-all-listened confirmation. Check the Follow/Unfollow morph and current follow state.
- [ ] Inbox filter menu, grouped day/show menu, episode row menu, row swipe and hidden/show/archive feedback.
- [ ] Search category/add menu, layout/badges and sort menus, folder menu, Files sort and the four Bookmarks sort contexts.
- [ ] Playlist creation/detail/episode menus, download management menu, settings choice menus, smart playlist rule choices and connected group overflows.
- [ ] Undo, confirmation snackbars, refresh/import/download progress, inline errors, launcher success/failure toast, disabled reasons and accessible announcements.

## System and companion surfaces

### Phone system

- [ ] Launcher icon, shortcuts and supported pin confirmation pop-ups.
- [ ] Compact and wide player widgets, resized sizes, light/dark, optional wallpaper tint, empty/playing/paused, seek/skip and open-app target.
- [ ] Media notification, lock screen and quick settings media controls. Check controls, artwork, custom actions, buffering and pause dismissal.
- [ ] New episode notifications, listening reminder, background refresh notification, ongoing downloads and shortcut intents.
- [ ] Android permissions, notification channel settings, file open/create pickers, share sheet, Google credential/Drive consent, browser and Play Store handoffs.
- [ ] Picture-in-picture entry, ongoing video and expand.
- [ ] Tasker action editor — Play, Pause, Play or pause, Skip forward/back, Next episode, Mark played, Like/unlike, Cycle speed, Bookmark position, End playback, 15/30/60-minute sleep timer and Cancel sleep timer.
- [ ] Tasker action result, native review prompt and system listening recommendations where eligible.

### Android Auto and Automotive

- [ ] Android Auto media browser — Brink root, Up Next, Podcasts, Playlists and Library. Check folders and show episodes under Podcasts and Downloads, Liked, History and Files under Library.
- [ ] Android Auto now playing, browse artwork, media actions, empty/unsupported/loading roots, and the connection/return path.
- [ ] Automotive parked settings landing, Add podcasts, Your podcasts, Playback, Downloads and About.
- [ ] Automotive Playback — Skip back, Skip forward, Speed, Trim silence and Volume boost.
- [ ] Automotive Downloads — Download on mobile data and offline-library guidance.
- [ ] Automotive unavailable and driving restriction states supplied by the system.

### Android TV

- [ ] Home and rows for Continue listening, Up Next, library and recommendations as available, plus empty/loading.
- [ ] Search, keyboard, local/online results, no matches and D-pad focus return.
- [ ] Show details, episode list, follow/unfollow, episode info, notes, chapters, transcripts and mobile-data warning when shown.
- [ ] Now Playing audio/video, paused/buffering, seek controls, focus, remote Back and About.

### Wear OS

- [ ] Home and phone connection states, phone-player remote, phone Up Next and phone Library browse including nested lists.
- [ ] On Watch library, empty/saved/transfer/retry/remove states and episode details.
- [ ] Local Watch player, playback progress/controls, phone handoff and the Watch playback options screen.
- [ ] Watch Automatic phone sync switch and Sync now.
- [ ] Watch speed presets, selected value and ±0.1×.
- [ ] Watch Trim silence.
- [ ] Watch Volume boost.
- [ ] Watch Volume − and Volume +.
- [ ] Watch sleep timer — end of episode, 10/15/30/45/60/90 minutes and Cancel timer.
- [ ] Tile, complication, notification and deep-link return paths.

## Coverage record

The inventory follows current source routes and their visible branches, including in-screen pages and controls. This mobile emulator pass uses a clean local-only app profile. Separate environments, services and peripherals are still open wherever a row has no evidence. Confirm release compatibility and low-memory behavior on physical hardware.

**Baseline environment.** Android 16 / API 36, Pixel 7 emulator profile (`Brink_UI_Review`), 1080 × 2400 native capture at 420 dpi. The tablet navigation and wide player captures use 1600 × 1920 at 240 dpi. Captured 26 November 2026 from the current debug working tree at base commit `593d05a`. The APK SHA-256 begins `597f9923d6d795a3`. The in-app profile is local and the library showed 10 follows after importing the [11-feed OPML fixture](review-feeds.opml). Publisher feeds and chart content can change between captures.

**Update the review.** Record the route and any new state in the inventory when its UI first ships. When a change affects an existing screenshot, update the review row with its new image and the decision that prompted it. Reopen the associated checkbox until it has been reviewed again.

### Source entry points

- [Phone routes, onboarding entry and recovery](../../android/app/src/main/java/club/cred/brink/BrinkApp.kt)
- [Search, show, collections and Settings categories](../../android/app/src/main/java/club/cred/brink/BrinkScreens.kt)
- [Inbox and releases](../../android/app/src/main/java/club/cred/brink/BrinkInboxHome.kt) and [Inbox controls](../../android/app/src/main/java/club/cred/brink/BrinkInboxFilters.kt)
- [Library](../../android/app/src/main/java/club/cred/brink/BrinkLibraryScreen.kt), [Up Next](../../android/app/src/main/java/club/cred/brink/BrinkUpNext.kt) and [Now Playing](../../android/app/src/main/java/club/cred/brink/BrinkPlayer.kt)
- [Sheet presentation](../../android/app/src/main/java/club/cred/brink/BrinkBottomSheet.kt) and [Playback Settings](../../android/app/src/main/java/club/cred/brink/BrinkPlaybackSettingsSheet.kt)
- [Phone manifest](../../android/app/src/main/AndroidManifest.xml), [Android TV](../../android/tv/src/main/java/club/cred/brink/tv/BrinkTvScreens.kt), [Automotive](../../android/automotive/src/main/java/club/cred/brink/automotive/BrinkCarSettingsActivity.kt) and [Wear OS](../../android/wear/src/main/java/club/cred/brink/wear/BrinkWatchActivity.kt)

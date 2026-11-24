# Pocket Casts full-parity gap matrix — 9 November 2026

Reference: Automattic/pocket-casts-android `154161cf16c31208406043d6fcf6c0188cb13bc8` (local sparse clone `/tmp/brink-pocketcasts-android-ui-ref`).
Base inventory: `ANDROID_AGENT_HANDOFF_2026_11_09.md` (P/L/D/A IDs). This pass re-swept upstream `Settings.kt` (every `UserSetting`), the deep-link module and the `modules/features` tree, and adds **N-series** items the earlier inventory missed. Status was checked by source search of `android/app/src/main/java/club/cred/brink`; it shows whether a code path exists, not device acceptance.

Already implemented (do not rebuild): see "Already implemented" in the handoff plus P01, P03, P04, P06–P09, P11, P13–P15, P17, L02, L05, D04, D12.

## 1. Buildable on-device (no backend)

### Batch 1 — playback and queue completeness
| ID | Feature | Status | Upstream evidence |
|---|---|---|---|
| P05 | Keep playing after Up Next empties (continue from current list/show) | **Implemented B1** | `autoPlayNextEpisodeOnEmpty`, `lastAutoPlaySource` |
| P22 | Up Next shuffle | **Implemented B1** (random next is moved to the top of Up Next so it stays visible) | `upNextShuffle` |
| P02 | Auto-add limit "Only add to top" behaviour | **Implemented B1** | `autoAddUpNextLimitBehaviour` |
| P16 | Intelligent resumption (rewind scaled to pause length), global toggle | **Implemented B1** (10/15/30 s after 5 min/1 h/24 h, survives restarts) | `intelligentPlaybackResumption` |
| N01 | Skip chapters: deselect chapters so playback jumps over them | **Implemented B1** | `player/view/chapters/ChaptersPage.kt`, `PreselectChapters.kt` |
| N02 | Auto-follow a show when you play its episode | **Implemented B1** (in-app plays) | `autoSubscribeToPlayed` |
| N03 | Cache entire episode while streaming | **Implemented B1** (capped at 3/4 of the bounded stream cache) | `cacheEntirePlayingEpisode` |
| N04 | Prioritise seek accuracy (exact vs fast seeks) | **Implemented B1** | `prioritizeSeekAccuracy` |
| N05 | Play over notifications: never / duck / always | **Implemented B1** | `playOverNotification` |
| N06 | Save Up Next as a playlist | **Implemented B1** | `saveUpNextAsPlaylist` |
| P18 | Show page "Download all" | **Implemented B1** (newest 100 unplayed, shared bulk bound) | `PodcastFragment.kt` |
| P19 | Edit playlist membership from show settings | **Implemented B1** (smart playlists) | `PodcastSettingsHomePage.kt` |

### Batch 2 — player, notification and media controls
| ID | Feature | Status | Upstream evidence |
|---|---|---|---|
| P10 | Configurable player shelf: choose and reorder shortcuts | **Implemented B2** (10 shortcuts, More sheet, accessible up/down reorder) | `player/view/shelf/*`, `shelfItems` |
| P12 | Notification/Auto media actions: visibility, order, top-3 priority | **Implemented B2** (speed, mark played, next episode, archive and play next, like) | `mediaControlItems`, `customMediaActionsVisibility` |
| N07 | Next/previous-track buttons skip instead of changing episode | **Implemented B2** (skip buttons, or previous plus Next episode) | `nextPreviousTrackSkipButtons` |
| N08 | Hide media notification when paused | **Implemented B2** | `hideNotificationOnPause` |
| N09 | Artwork on lock screen toggle | **Implemented B2** (notification, lock screen and car; applies from next episode) | `showArtworkOnLockScreen` |
| N10 | Headphone bookmark confirmation sound | Already implemented | `headphoneControlsPlayBookmarkConfirmationSound` |
| N11 | New-episode notification actions (Play/Queue/Download/Archive), sound and vibration | **Implemented B2** (up to 3 actions; sound/vibration via Android channel settings) | `newEpisodeNotificationActions`, `notificationSound`, `notificationVibrate` |
| P21 | Multi-action swipe trays in every list context | **Implemented B2** (episode rows: queue next/last, archive, share; Up Next: move to top/bottom, remove; full swipe runs the first action) | `SwipeRowActions.Factory` |

### Batch 3 — library, show and appearance
| ID | Feature | Status | Upstream evidence |
|---|---|---|---|
| N12 | Library unplayed badges (off / count / dot) | **Implemented B3** (monochrome badge) | `podcastBadgeType` |
| N13 | Library layout and sort remembered across launches; sort by date added, release date, recently played, custom drag order | **Implemented B3** (large/small grid/list; name, latest release, recently played, date followed, custom order with up/down) | `podcasts/PodcastsOptionsDialog.kt`, `podcastsSortType`, `podcastGridLayout` | 3 |
| N14 | Show archived episodes by default | **Implemented B3** (global default + per-show chip) | `showArchivedDefault` |
| N15 | Suggested folders (auto-group followed shows) | **Implemented B3** (on-device, by shared category; upstream uses a server) | `podcasts/view/folders/SuggestedFolders*` |
| N16 | Auto-archive "include starred" and inactive-show rules | Already implemented (Retention: include liked, archive inactive) | `autoArchiveIncludesStarred`, `autoArchiveInactive` |
| P20 | Show website, podroll (`podcast:podroll`) and network links | **Implemented B3** (website, funding, podroll and publisher-network entries with feed URLs; GUID-only networks need a resolver) | `PodcastFragment.kt` |
| L11 | Episode artwork vs show artwork, per screen | **Implemented B3** (Home, player, Up Next, lists) | `artworkConfiguration` |
| L12 | Refresh all artwork | **Implemented B3** | `AppearanceSettingsPage.kt` |
| L13 | Dark mode / follow system, alternate app icons | **Implemented B7**: monochrome System/Light/Dark theme; Settings → Appearance → App icon switches between four launcher aliases (Brink, Black, White, Graphite) | `AndroidManifest.xml` activity-aliases, `BrinkAppIcons` |
| L14 | Widget dynamic colour, dark Up Next | **Implemented B7**: dark Up Next; opt-in "Wallpaper colours for widgets" (Android 12+, off by default so the baseline stays monochrome) | `BrinkWidgetColors`, `BrinkPlayerWidgetProvider` |
| L15 | Translations and adaptive tablet/foldable layouts | **Partial B7 + 10 November**: tablet/landscape layouts; per-app language selection; 603 extracted UI strings plus shell labels and 19 partial translated locale variants. Brink-specific and dynamic copy retains English fallback | `BrinkLayout` in `BrinkApp.kt` |

### Batch 4 — storage, data and files
| ID | Feature | Status | Upstream evidence |
|---|---|---|---|
| L01 | Choose download storage (internal/SD) and move downloads | **Implemented B7**: new downloads go to the chosen volume; "Move existing downloads" downloads each saved episode again into the new location (DownloadManager owns file paths), in bounded pages, skipping Up Next and the playing episode | `BrinkDownloads.relocate` |
| L03 | Background refresh on/off and "notify on refresh" | **Implemented B4** (background refresh switch and opt-in ordinary silent refresh-progress notification; no foreground-service requirement) | `backgroundRefreshPodcasts`, `notifyRefreshPodcast` |
| L04 | Warn before streaming on mobile data | **Implemented B4** (Stream / Download / Cancel) | `warnOnMeteredNetwork` |
| L06 | OPML import from URL | **Implemented B4** | `OnboardingImportOpmlUrl.kt` |
| N17 | "Import from another app" guided migration (Apple Podcasts, Castbox, Spotify-style OPML guidance) | **Implemented B4** (instructions for 9 sources, file or link import) | `onboarding/import/OnboardingImportFrom.kt` |
| L08 | Local file rename, custom artwork, file sort | **Implemented B4** (rename, artwork ≤5 MB copied privately, 6 sorts, delete) | `cloud/AddFilePage.kt`, `cloudSortOrder` |
| N18 | Delete local file after playing | **Implemented B4 + 10 November** (background maintenance; protected private-file cleanup in 32-preview pages) | `deleteLocalFileAfterPlaying` |
| L10 | Video podcasts, PiP, audio-only toggle | **Implemented B4** (session video surface, picture-in-picture with auto-enter on Android 12+, play video as audio) | `player/view/video/*`, `audioOnly` |

### Batch 5 — transcripts, bookmarks and sharing
| ID | Feature | Status | Upstream evidence |
|---|---|---|---|
| D05 | Share transcript passage; passage to bookmark | **Implemented B5** (active paragraph; system selection keeps copy/share of any text) | `TranscriptViewModel.kt` |
| D06 | Edit transcript excerpt on a bookmark | **Implemented B5** | `BookmarkTranscriptEditPage.kt` |
| D07 | Bookmark sort per context (player / show / profile / episode) | **Implemented B5 + 10 November**: player, episode details, show and Library bookmark browsers have four independent portable sorts; old combined sort migrates additively | `*BookmarksSortType` |
| N19 | Bookmark deep-link actions (add / rename / delete / show from notification) | **Implemented B5** (headphone bookmark notification: Add a note, Delete; Bookmarks launch target) | `AddBookmarkDeepLink`, `ChangeBookmarkTitleDeepLink`, `DeleteBookmarkDeepLink` |
| D08 | Timestamped share links and inbound app links | **Implemented B5** (`brink://episode` with feed, guid/audio, start and end; publisher link with media-fragment time; inbound links open the episode with Play from, never autoplay; verified HTTPS links still need a Brink domain) | Custom scheme works locally; verified HTTPS links need a Brink domain |
| D09 | Visual share cards (show, episode) | **Implemented B5** (square, story, landscape PNG via FileProvider) | `reimagine/*` |
| D10 | Clip editor with audio/video export and aspect ratios | **Implemented B7**: range editor, preview, audio (.m4a), video (.mp4: square 720×720, story 720×1280 or landscape 1280×720 card with progress bar, H.264 at 2 fps + AAC), link and card exports | `BrinkClipVideo` |
| N20 | QR code for share links | **Implemented B5** (ZXing core, Apache 2.0; host test decodes the code) | `modules/services/qr` |

### Batch 6 — stats, integrations and companion surfaces
| ID | Feature | Status | Upstream evidence |
|---|---|---|---|
| A03 | Detailed stats and time saved (speed, silence trim, skips, auto-skip) | **Implemented B6** (measured on-device from now; last 30 days; top shows; reset) | `settings/stats/StatsViewModel.kt` |
| A04 | Yearly listening recap, computed on-device | **Implemented B6** (hours, days, episodes, top shows, biggest day; story card share) | `endofyear/*` |
| N21 | Google Engage SDK "Continue listening" clusters | **Implemented B6** (publishes up to 5 in-progress episodes; appears only after Google enrols the app) | `modules/features/engage/*` |
| N22 | In-app review prompt (Play In-App Review) | **Implemented B6** (after 5 finished episodes and 7 days, at most every 120 days; Rate Brink in About) | `modules/features/appreview/*` |
| A10 | Tasker plugin (play, pause, queue, sleep timer and more) | **Implemented B6** (play, pause, toggle, skip, sleep 15/30/60, cancel sleep, next episode, mark played, like/unlike, cycle speed, bookmark and end playback) | `modules/features/taskerplugin` |
| N23 | Voice assistant / play-from-search intent | Already implemented (MEDIA_PLAY_FROM_SEARCH and Android Auto voice) | `PlayFromSearchDeepLink`, `AssistantDeepLink` |
| A05 | Google Cast using the Default Media Receiver | **Implemented B8**: Media3 `CastPlayer` wraps the local ExoPlayer and moves Up Next and the position to and from the Cast device. Session, notification, persistence and widgets keep one player. A Cast button sits in the player top bar. Silence trim and boost are phone-only | `BrinkCast.kt` |
| A07 | Dedicated Android Automotive build | **Implemented (build)** — `:automotive` module on the shared MediaLibraryService/browse tree, `automotiveApp` media descriptor, no launcher, parked-only `APPLICATION_PREFERENCES` settings (follow podcasts, playback, downloads, licences), no sign-in. Empty-library setup resolution and all-API ordinary notification gating implemented 10 November. Car acceptance pending (docs/ANDROID_TV_AUTOMOTIVE_2026_11_09.md) | `automotive/*` |
| A06 | Wear OS app | **Partial W2, 10 November**: phone remote and actionable Up Next; paired-phone paged podcasts/folders/playlists/liked/downloads/history browser; five offline watch episodes; speed, trim, boost, sleep and volume; Tile/complication; explicit position handoff to phone. Automatic conflict-resolving sync for saved watch episodes and private-download copying are implemented with host tests; complete library replication and hardware acceptance remain open (see `docs/ANDROID_PAIRED_WATCH_2026_11_10.md`) | `wear/*`, `account/watchsync/WatchSync.kt` — see `docs/ANDROID_WEAR_OS_2026_11_09.md` |
| A08 | Android TV app | **Implemented (build)** — `:tv` module: leanback launcher + banner, Compose for TV library, search, show, episode and now playing on the shared service and BrinkViewModel; Cast inert on TV. TV acceptance pending | `tv/*` |

### Sweep 2 additions (upstream screen inventory, 9 Nov)
| ID | Feature | Status | Upstream evidence | Batch |
|---|---|---|---|---|
| N26 | Choose Discover/search region (Brink is fixed to India) | **Implemented B3** (24 storefronts or device region; also Android Auto search) | `discover/view/RegionSelectPage.kt`, `discoverCountryCode` | 3 |
| N27 | Search history (recent searches, clear all) | **Implemented B5** (20 terms, device-only) | `search/searchhistory/*` | 5 |
| N28 | Add a show to a folder from the show page | **Implemented B3** | `podcast/PodcastFolderOptionsDialog.kt`, `folders/FolderChooserPage.kt` | 3 |
| N29 | Folder sort order and folder colours | **Implemented B7**: per-folder sort; optional per-folder colour (8 colours, none by default) shown as a dot on the folder chip | `BrinkFolderColors`, `BrinkFolderEditor` | 3 |
| N13 | Library layout and sort remembered across launches; sort by date added, release date, recently played, custom drag order | **Implemented B3** (large/small grid/list; name, latest release, recently played, date followed, custom order with up/down) | `podcasts/PodcastsOptionsDialog.kt`, `podcastsSortType`, `podcastGridLayout` | 3 |
| N30 | Clear Up Next with confirmation, and mini-player long-press menu (mark played, end playback, clear Up Next) | **Implemented B2** | `player/view/dialog/ClearUpNextDialog.kt`, `MiniPlayerDialog.kt` | 2 |
| N31 | Manual playlist "Add episodes" picker inside the playlist | **Implemented B5** | `playlists/manual/AddEpisodesPage.kt` | 5 |
| N32 | Per-playlist automatic download limit | **Implemented B4** (first 5/10/20/40/100 or all matching) | `playlists/DownloadLimitPage.kt` | 4 |
| N33 | Storage usage and manual cleanup (delete played / unplayed / in-progress downloads, include starred) | **Implemented B4** (usage, free space, cleanup with include-liked, clear stream/artwork caches) | `settings/ManualCleanupPage.kt`, `StorageSettingsPage.kt` | 4 |
| N34 | Playback-issue help sheet and Help & feedback with log export | **Implemented B7**: player "Help" next to Retry, Settings → Help & feedback with tips and a diagnostics file (version, device, settings, this app's recent log with URLs removed; no podcasts or history) | `BrinkHelp.kt` | 6 |
| N35 | Smart playlist media-type rule (audio / video) | **Implemented B4 + 10 November** (declared enclosure MIME takes precedence over URL-extension inference) | `playlists/smart/MediaTypeRulePage.kt` | 4 |
| — | Blogs (follow blogs read aloud) | Source-present, rollout unverified | `profile/blogs/*` | — |

## 2. Needs a Brink backend or third-party agreement
| ID | Feature | Dependency |
|---|---|---|
| A01 | Accounts: sign-in, recovery, deletion, device approval | Brink identity service |
| A02 | Live Android/iOS sync of progress, queue, subscriptions, folders, playlists, bookmarks and history | Sync service with change log, tombstones and conflict rules |
| L07/L09 | Cloud files: upload, storage quota, cross-device playback, auto upload/download | Object storage + account |
| D01 | Global episode search | **Implemented B8**: Apple's public episode search (no key, no backend) adds "Episodes from all podcasts" under library results. Tapping one opens it through the publisher feed, like a share link | `BrinkRemoteEpisodes`, `BrinkRepository.searchEpisodes` |
| D02 | Curated lists, networks, staff picks, trending, recommendations, onboarding interests (N24) | Editorial/recommendation service |
| D03 | Read and submit show ratings | Ratings service |
| D11 | Share and receive curated podcast lists | **Backend-free portable version implemented 10 November**: selected/folder OPML sharing, incoming content-URI preview and import. Hosted/editorial list pages remain service dependent. |
| N25 | Daily reminders / recommendations notifications | **Local daily reminder implemented 10 November**, with time/permission/settings controls. Editorial recommendations still need a source. |
| — | Episode Chat, generated chapters, generated transcripts, fingerprint timing | LLM/ASR service; upstream feature-flagged |
| A09 | Sonos | **Partial B8**: "Play on Sonos" over the local network. SSDP discovery and UPnP AVTransport send the publisher HTTPS audio plus metadata and position; play/pause, ±seek, and stop-and-continue-on-phone. Plain sockets reach private LAN IPs only on port 1400, so app cleartext stays off. The official Sonos-app integration (SMAPI) still needs the Sonos partner programme and a Brink service | `BrinkSonos.kt` |
| A11 | Web / desktop player | Sync service + separate client |

## 3. Out of scope as Pocket Casts business features
Plus/Patron billing and upsells, ads, referrals and promo codes, win-back offers, marketing opt-in banners, What's New dot, crash-report/analytics toggles (only relevant if Brink adds telemetry). Free-tier gating does not apply: Brink keeps every feature available.

## 10 November continuation

Several additional groups are implemented and host-tested: publisher network/MIME, clip formats, background file cleanup, portable list sharing, complete bounded OPML imports, language resources, missing settings, Tasker actions, Automotive setup and Wear controls/browsing/handoff/surfaces. Full implementation and validation receipt: [ANDROID_ON_DEVICE_PARITY_2026_11_10.md](ANDROID_ON_DEVICE_PARITY_2026_11_10.md). The two explicit paired-watch sync/transfer gaps do not inherently require a backend; do not misclassify them as service dependencies.

## Recommended order
Batches 1 → 2 → 3 → 4 → 5 → 6, one validated packet at a time, following the handoff's verification receipt (host tests, lint, debug APK, release AAB, Pixel install). Cast, Wear OS and TV are separate projects inside batch 6. Section 2 starts only after a backend decision.

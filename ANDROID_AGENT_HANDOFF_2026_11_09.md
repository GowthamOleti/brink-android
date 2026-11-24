# Brink Android — agent handoff and expanded parity audit

Updated: 9 November 2026, Asia/Kolkata.

## Start here

Latest validated source: P11 Skip-forward episode actions (738 Android host tests); final build/device receipt is recorded below. P17 tap behavior + CI retry contract (715 Android host tests +6 shell contract tests) was the preceding checkpoint. Earlier wave sections are historical checkpoints.

- Canonical Android checkout: `/Users/gowthamoleti/Documents/brink-android`.
- Original iOS checkout: `/Users/gowthamoleti/Documents/ProjectBrink`. Do not overwrite Android from that older checkout.
- GitHub: https://github.com/GowthamOleti/brink-android
- Current working branch: `codex/android-foundation`. Read `git status` and latest commit before editing; preserve any uncommitted work. Do not reset or clean. Validated checkpoints are committed/pushed separately from ongoing packet work.
- Read the Android checkout's `AGENTS.md` before editing.
- No iOS simulator, XCUITest, automated UI suites or screenshot-driven verification. The user handles visual testing. Physical Android installation/launch is authorized.
- Pixel 7 serial: `2A231FDH2004TJ`. ADB: `/Users/gowthamoleti/Library/Android/sdk/platform-tools/adb`.
- App: `club.cred.brink/.MainActivity`; minSdk26, compileSdk37, targetSdk36. Material 3 Expressive is not Android17-only.

## Product requirements that persist

Build an exceptionally polished, reliable podcast app, fast on entry-level Android phones. Keep the main app canvas/chrome monochrome. Artwork supplies player/carousel/show colour. Keep secondary controls light/pastel; use stronger artwork colour for primary play/progress. Decorative strokes belong only on the top carousel. Adjacent actions use native M3 Expressive connected buttons; chips stay separate and horizontally scrollable. Floating mini-player/navigation overlays require live trailing scroll clearance, including Library grid and list.

Keep audio/session ownership in one service. Bound metadata windows, image sizes/caches, network concurrency and background work. Never use largeHeap, synchronous rich-body loading or whole-library JSON copies to mask performance issues. Preserve all user data. Retain mandatory MPL notices and exact adapted source distribution; independent Brink code can remain separately licensed. General branding changes do not remove source licence obligations.

## Latest user requests and implementation state

1. **Carousel drag haptic:** user rejected separate ticks, then rejected a fixed-duration sweep. Current implementation samples real card mask expansion, derives amplitude from expansion velocity/stretch, and updates short continuous look-ahead envelopes. Passive pointer observation gates feedback to actual finger contact/movement. Release cancels immediately; a 40ms no-movement watchdog cancels while holding still. Inertial snap/fling is silent. No repeated tap fallback on motors without amplitude control. Respects app toggle, system touch setting and `USAGE_TOUCH`. Subjective smoothness still requires user/device review.
   - `BrinkInboxHome.kt`, `BrinkCarouselHaptics.kt`, `BrinkSweepHaptics.kt`, manifest VIBRATE permission.
2. **Wrong podcast images:** confirmed foreign shows inherited bundled Vergecast artwork as a default, including saved records. Current fix introduces neutral `brink_podcast_placeholder.xml` and `BrinkArtworkFallback.forShow`. Only genuine seeded IDs vergecast/masters/dailybreak receive their own bundled cover. Codec lazily repairs old resource fallbacks when records are read; publisher URLs, IDs, notes and progress remain intact. Repository/import defaults and raw-header widget/Auto reads use the same ownership policy. RSS artwork relative URLs now resolve against that feed. No evidence of a cross-URL Coil cache collision was found; do not claim that was the cause.
   - `BrinkCatalogCodec.kt`, `BrinkRepository.kt`, `BrinkCatalog.kt`, `BrinkFeedParser.kt`, `BrinkSurfaceArtwork.kt`, `BrinkViewModel.kt`, new fallback helper/resource.
3. **Sheet opening lag:** no opening-time feed fetch, synchronous persistence or artificial delay was found. Shared settings sheet derived its height from its own dialog window, then changed list padding after measuring its toolbar. Current mitigation uses stable parent-relative height and seeds toolbar clearance before measuring it. Native modal gestures/motion remain. This is a geometry fix, not a proven frame-stall root cause. No frame trace captured; monitor only runs first30 seconds after startup, so absent logs do not prove smoothness.
   - `BrinkPlaybackSettingsSheet.kt`.
4. **Sheet design:** playback settings uses neutral native grouped sections. Cancel/Apply float as a connected toolbar over scroll content with measured trailing clearance. Bedtime is dark-only, keeps artwork accents and groups current timer, duration, episode/chapter endings and restart options. Adjustment controls are inline, not detached underneath the row.
5. **Artwork corners:** carousel artwork restored to previous20dp. Inbox feed card outer radius32dp minus inset12dp yields artwork radius20dp. Do not change carousel artwork to28dp again; user meant Inbox feed cards.
6. **Edge-to-edge/back:** show back is a native expressive filled-tonal icon button. Full-screen detail wrapper no longer reserves a fixed top safe-area strip. Episode/player notes/search/player details/transcript use scroll-content insets instead of padding the scroll viewport. Fixed player controls retain navigation-bar clearance. Still needs manual visual/large-text/cutout review.
7. **Inbox:** larger single-row chips exactly All, Today, Yesterday, This week, Priority. Calendar filters use device zone and locale week start. Archived releases remain excluded.
8. **Completed vs archive:** completed means listened and appears in show Completed. Archive hides active content and removes eligible download/pending queue entry while preserving progress/likes/bookmarks. Both can be true; Completed includes completed+archived entries.

## Already implemented — do not list as missing

Core service playback/recovery; bounded streaming disk cache; speed/trim levels/voice boost; show overrides; skip intervals/intro/outro; headphone skip/bookmark controls; durable Up Next with long-press reorder and bounded bulk actions; folders, manual/smart playlists; bookmarks with notes/search/sort/timestamp seek; publisher chapters/artwork and transcript selection/highlighting/seek; rich show notes/timestamp chapters; follow/priority/show notifications; archive/retention; auto-download from opted-in show/queue/playlist/follow sources, Wi-Fi/charging/storage constraints, retry/cancel/cleanup; local audio import; OPML import/export; automatic Next/Last queue rules, queue history/restore; six show sorts/five groups; publisher word clocks and active transcript search; Brink/Drive backup and recovery; MediaLibraryService car browsing/voice groundwork; compact/wide widgets; static/dynamic/pinned shortcuts.

Implemented does not mean full Pocket Casts parity or device acceptance. Android Auto (phone projection) is separate from the new standalone `:automotive` Automotive OS build; neither has real-car acceptance. `:tv` is the Android TV build. Drive snapshot backup is not live cross-device sync.

## Expanded Pocket Casts audit

Reference: Automattic/pocket-casts-android commit `154161cf16c31208406043d6fcf6c0188cb13bc8`. `git ls-remote origin HEAD` confirmed the same upstream HEAD during this audit. Local reference `/tmp/brink-pocketcasts-android-ui-ref` is sparse: use `git ls-tree` / `git show HEAD:path` for omitted files. Public source proves code exists, not that every feature flag is enabled in production.

Statuses: **Missing** = no equivalent workflow found; **Partial** = core exists with gaps; **Flagged** = upstream source feature with unverified rollout/access. This is the identified source-backed inventory, not a guarantee that every remote configuration or server feature has been enumerated.

### Playback, queue and show controls

| ID | Brink gap | Status | Upstream evidence / scope |
|---|---|---|---|
| P01 | Auto-add new episodes to Up Next per show; top/bottom insertion | Implemented in wave two | settings/AutoAddSettingsPage.kt, AutoAddSettingsViewModel.kt |
| P02 | Auto-add queue limit and limit-reached behaviour | Partial | Queue cap/Stop adding implemented in wave two; upstream Only add to top overflow setting remains |
| P03 | Date / remaining-duration Up Next sorting | Implemented | Up Next → Sort: newest/oldest/shortest/longest remaining; pending range only, stable manual ties, unknown last; duration modes source-flagged upstream |
| P04 | Queue history browser and restoring prior snapshots | Implemented in wave one | settings/history/upnext/UpNextHistoryPage.kt, UpNextHistoryDetailsPage.kt |
| P05 | Continue selecting episodes once explicit queue empties | Missing | PlaybackSettingsFragment.kt autoPlayNextEpisodeOnEmpty |
| P06 | Default episode-row Play vs Download action | Implemented, common list rows | Native Episode lists settings; state-aware downloaded/active/completed/cancel/retry rules; explicit Play remains |
| P07 | Configurable swipe action: Play Next vs Play Last | Implemented, common list rows | Leading native swipe follows saved Next/Last choice, queued rows remove; trailing archive/unarchive; gesture acceptance pending |
| P08 | Episode grouping: downloaded/unplayed/season/starred, defaults/apply-existing | Implemented in wave two | models/to/PodcastGrouping.kt; PlaybackSettingsFragment.kt206–232 |
| P09 | Show sorts by title/duration in either direction | Implemented in wave two | Six exact sorts over lightweight paged saved previews |
| P10 | Configurable player shortcut shelf/order | Missing | player/view/shelf/MenuShelfItems.kt |
| P11 | Skip-forward long-press actions: Mark played / Next episode | Implemented; final receipt below | Native persistent M3 action tooltip, overflow/accessibility entry; own-UID service ticket, transactional completion/resume/queue/ack and current-window removal |
| P12 | Configurable notification/Auto media action order/priority | Missing | settings/notification/MediaActionsPage.kt |
| P13 | Keep screen awake while listening | Implemented in wave one | PlaybackSettingsFragment.kt291–312 |
| P14 | Auto-open full player preference | Implemented in wave one | Same settings; Brink currently opens player through fixed flows |
| P15 | Speed-adjusted remaining-time preference | Implemented in wave one | PlaybackSettingsFragment.kt366–373 |
| P16 | Global intelligent-resumption preference/behaviour | Partial | PlaybackSettingsFragment.kt338–345; Brink has fixed per-show five-second rewind |
| P17 | Configurable Up Next tap-to-play behaviour | Implemented | Play Up Next on tap; off opens shared episode destination from main/player queue. User-required long-press drag stays in both modes; explicit Play/details in More |
| P18 | Whole-show Download all action | Missing | PodcastFragment.kt498; bounded selected-row download exists |
| P19 | Edit show membership in smart playlists from show settings | Missing convenience | PodcastSettingsHomePage.kt268–283; rules editor already exists |
| P20 | Ratings, network/podroll and show website navigation | Partial | PodcastFragment.kt800–836,933–935; publisher/category text exists |
| P21 | Context-specific multi-action swipe trays and wider row coverage | Partial | Common rows have full-swipe queue/archive; upstream SwipeRowActions.Factory also reveals alternate queue/share/playlist actions and special Up Next/manual-playlist/file contexts. Brink Inbox cards/Up Next custom rows retain explicit controls; trays remain |
| P22 | Up Next shuffle mode | Missing | UpNextAdapter.HeaderViewHolder toggles settings.upNextShuffle with account-tier gating; inspect UpNextQueue/PlayerViewModel ordering and restore semantics before implementing |

### Storage, files, appearance and portability

| ID | Brink gap | Status | Evidence / scope |
|---|---|---|---|
| L01 | Select custom download storage and move existing downloads | Missing | settings/StorageSettingsPage.kt194–260 |
| L02 | Explicit Fix downloads/reconciliation tool | Implemented R1 | Settings/Offline listening and Downloads/More; verified local copies only, no repair-time network/deletion |
| L03 | User background refresh policy | Partial | StorageSettingsPage.kt278–303; Brink has bounded workers but limited policy controls |
| L04 | Cellular streaming warning preference | Missing | StorageSettingsPage.kt278–303; download network constraints already exist |
| L05 | OPML subscription export/share | Implemented in wave one | settings/ExportSettingsPage.kt; import exists |
| L06 | OPML import by URL | Missing dedicated flow | ExportSettingsPage.kt; Brink imports a selected file |
| L07 | Cloud Files upload, storage usage, remote playback and cross-device library | Missing | profile/cloud/* |
| L08 | File rename/custom artwork/full file management | Partial | cloud/AddFilePage.kt, CloudFileBottomSheetFragment.kt; local audio import exists |
| L09 | Files auto-upload/download/add-to-queue and post-play cloud/local removal rules | Missing | cloud/CloudSettingsPage.kt |
| L10 | Video playback, PiP, audio-only video setting | Missing | player/view/video/*; PlaybackSettingsFragment.kt394–401 |
| L11 | Episode-artwork preference by screen | Missing | settings/EpisodeArtworkConfigurationFragment.kt |
| L12 | Refresh all publisher artwork tool | Missing | settings/AppearanceSettingsPage.kt |
| L13 | App theme override and alternate app icons | Missing customization | AppearanceSettingsPage.kt; intentionally separate from Brink monochrome design |
| L14 | Widget dynamic-colour preference and dark Up Next preference | Missing customization | AppearanceSettingsPage.kt; widgets/queue already exist |
| L15 | Broad translations and native adaptive large-screen experience | Partial/unverified | Upstream localization and device layouts; Brink largely inline English; acceptance unverified |

**Correction to earlier tracker:** user-controlled download pause/resume is NOT a confirmed Pocket Casts parity gap from inspected upstream code. It may be a useful Brink improvement, but do not claim Pocket Casts has it without evidence. Upstream stop-all/clear-errors overlaps controls Brink already has.

### Search, transcripts, bookmarks and sharing

| ID | Brink gap | Status | Evidence / scope |
|---|---|---|---|
| D01 | Global server episode search | Missing | servers/discover/GlobalServerSearch.kt; Brink episode search covers saved previews |
| D02 | Curated collections, networks and richer regional/category discovery | Partial | discover/viewmodel/DiscoverViewModel.kt, NetworksGridViewModel.kt |
| D03 | Read/submit show ratings | Missing | sync/SyncManager.kt140–142; podcast rating UI |
| D04 | Transcript find text, next/previous match | Implemented in wave one | transcripts/TranscriptViewModel.kt344–508 |
| D05 | Transcript sharing and passage-to-bookmark workflow | Partial | Same VM; selection and timed seeking already exist; some upstream access restrictions |
| D06 | Transcript excerpt editing on bookmarks | Missing | player/view/bookmark/BookmarkTranscriptEditPage.kt |
| D07 | Episode-level bookmark sort options | Partial | BookmarksSortByDialog.kt; Brink global search/sort exists, episode sheet fixed ordering |
| D08 | Timestamp/bookmark share links and incoming Brink app links | Missing | reimagine/timestamp/ShareEpisodeTimestampFragment.kt; Brink shares plain publisher/audio URLs |
| D09 | Podcast/episode visual share cards | Missing | reimagine/episode/*, podcast/* |
| D10 | Clip range editor, preview and audio/video/link export, aspect-ratio formats | Missing | reimagine/clip/ShareClipViewModel.kt; sharing/CardType.kt |
| D11 | Share/receive curated podcast lists | Missing | podcasts/view/share/ShareListCreateFragment.kt, ShareListIncomingFragment.kt |
| D12 | Actionable notifications opening specific episode/show | Implemented N1 | Strict ID-only episode target, distinct immutable PendingIntents, shared Home/details destination; no implicit playback |

### Accounts, statistics and other devices

| ID | Brink gap | Status | Evidence / scope |
|---|---|---|---|
| A01 | Brink account identity, recovery, deletion and device approval | Missing | account/*; own backend required |
| A02 | Incremental Android/iOS queue, state, subscription, folder, playlist, bookmark/history sync | Missing | repositories/sync/SyncManager.kt; Drive snapshots do not merge |
| A03 | Detailed listening/time-saved reports: speed, silence, skipping, auto-skip | Partial | settings/stats/StatsViewModel.kt; Brink total/history exist |
| A04 | Shareable annual listening recap | Missing / rollout dependent | endofyear/ui/*, playback2026/* |
| A05 | Google Cast remote playback, reconnect and queue/session ownership | Missing | repositories/chromecast/CastManagerImpl.kt |
| A06 | Wear OS standalone playback/downloads/queue/files and phone auth handoff | Partial (W1) | `android/wear`: phone remote (now playing, play/pause, skip, read-only Up Next) + up to 5 saved episodes played on the watch. No library/auth handoff, no progress write-back (needs A01/A02 sync); see `docs/ANDROID_WEAR_OS_2026_11_09.md`. Upstream wear/*, account/watchsync/WatchSync.kt |
| A07 | Dedicated Android Automotive app/settings/auth/distribution | Implemented (build), car acceptance pending | `:automotive` module: shared MediaLibraryService/browse tree, `automotiveApp` descriptor, parked-only `APPLICATION_PREFERENCES` settings, no sign-in. Empty first-run browse hint and API<33 notification gating remain; see docs/ANDROID_TV_AUTOMOTIVE_2026_11_09.md |
| A08 | Android TV client | Implemented (build), TV acceptance pending | `:tv` module: leanback launcher + banner, Compose for TV library/search/show/episode/now playing on the shared service and BrinkViewModel |
| A09 | Sonos account linking | Missing | profile/sonos/SonosAppLinkActivity.kt |
| A10 | Tasker automation integration | Missing | modules/features/taskerplugin |
| A11 | Connected web/desktop experience | Missing ecosystem | Not supplied by copying Android UI; depends on shared Brink sync service |

### Source-present capabilities with unverified production rollout

These must not be advertised as universally available Pocket Casts features solely from source inspection:

- **Episode Chat:** Q&A, summaries/starter/follow-up prompts, streamed answers, source quotes/timestamp playback, history and deletion/undo. `features/chat/ChatViewModel.kt`, `EpisodeChatAccess.kt`; `EPISODE_CHAT` / free-beta flags and account/tier rules.
- **Generated chapters:** `GeneratedChaptersAvailability.kt`; flag, subscription and user setting requirements.
- **Server-generated/synced transcripts and audio-fingerprint timing correction:** `TranscriptManagerImpl.kt`, `FingerprintTimingManager.kt`; generated content/timing-map access restrictions.
- **Listening heatmap:** `STATS_HEATMAP` is feature-flag controlled.
- **Playback2026 recap:** debug default plus remote kill switch in Feature.kt. General yearly recap implementation exists, but current-year rollout is not established here.

Hosted sync, search/catalogue, generated content and Chat require Brink-owned service equivalents. MPL client code does not grant use of Pocket Casts' private hosted APIs. Avoid copying account/billing/ads/referrals simply to tick parity boxes; prioritize user value and Brink's model.

## Recommended next work, in order

1. Validate current artwork correction, drag haptics, sheet entry, show open/back and edge-to-edge rendering manually on Pixel; measure on entry-level hardware before calling performance fixed. Add targeted timing around tap-to-audio and sheet entry if stalls persist. Do not use UI/simulator testing without user authorization.
2. Finish daily local workflows: P01/P02 auto-queue rules + P04 queue undo/history, L05 OPML export, D04 transcript search, D12 notification targets.
3. Add P08/P09 episode grouping/sorting and P12 configurable media controls; incremental storage reconciliation and data warnings. Keep ID queries paged. `BrinkBookmarksScreen.kt` still constructs a broad preview lookup; target/paginate it before scaling bookmark counts.
4. Design incremental Android/iOS sync: identity, durable change log, stable IDs, tombstones, conflict rules, offline retries and account deletion. Do not implement snapshot replacement as live sync.
5. Add Cast with explicit local/remote ownership and recovery. Then sharing/clip tools and richer stats. Video, Wear/TV and generated/AI features are later independent projects.

## Work coordination for additional agents

- Begin read-only; choose one bounded feature and publish file ownership before edits.
- Do not concurrently modify `BrinkViewModel.kt`, `BrinkApp.kt`, `BrinkScreens.kt`, the manifest or shared codecs. Assign one integration owner for these files.
- Separate workers can add isolated policy/parser tests or research a backend design without editing shared files.
- Freeze all source edits before lint. Concurrent source mutation during Kotlin/FIR lint has caused false internal crashes.
- No broad rewrite or feature removal without evidence. Existing data/restore and source-distribution tests are release requirements.

## Verification commands and receipt

Use one Gradle worker. Java: `/Applications/Android Studio.app/Contents/jbr/Contents/Home`. SDK: `/Users/gowthamoleti/Library/Android/sdk`.

```sh
cd /Users/gowthamoleti/Documents/brink-android
ANDROID_HOME='/Users/gowthamoleti/Library/Android/sdk' JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home' android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --max-workers=1 --console=plain
```

For release packaging add `:app:bundleRelease`. Debug APK is `android/app/build/outputs/apk/debug/app-debug.apk`. Install with `adb -s 2A231FDH2004TJ install -r ...` to preserve data, then `shell am start -W -n club.cred.brink/.MainActivity`.

Latest verification receipt will be appended after the current integrated checks complete. Previous baseline before this batch:460 tests passed and lint had no errors. Current log: `/tmp/brink-artwork-drag-sheet.log`. One outdated assertion expected the wrong Vergecast default; it was updated to the new neutral-placeholder contract before the rerun. Do not describe it as an unfixed product failure.

No UI, simulator, real-car or physical low-end-device acceptance has been performed in this batch. Android build/install is separate from visual and tactile verification.

## References

- Existing tracker: `docs/ANDROID_POCKET_CASTS_PARITY.md` (the pause/resume row is superseded by the correction above).
- Auto/widgets/shortcuts details: `docs/ANDROID_AUTO_WIDGETS_SHORTCUTS_2026_11_09.md`.
- Source reference: https://github.com/Automattic/pocket-casts-android/tree/154161cf16c31208406043d6fcf6c0188cb13bc8
- Pocket Casts docs: https://support.pocketcasts.com/knowledge-base/pocket-casts-sync/ ; https://support.pocketcasts.com/knowledge-base/episode-transcripts/ ; https://support.pocketcasts.com/knowledge-base/sharing-podcasts-and-episodes/ ; https://support.pocketcasts.com/knowledge-base/apps/

### Integrated receipt

- Debug build and lint: BUILD SUCCESSFUL.
- Host tests: 463; failures 0, errors 0, skipped 0.
- Lint: 0 fatal, 0 errors, 130 warnings.
- No UI verification; latest phone installation receipt follows separately.

- Pixel7: install-r succeeded; activity launch returned Status:ok. Data retained. The latest artwork/drag/sheet changes are installed.
- Phone copy: Downloads/Brink-Android-Agent-Handoff.md. Local copy is canonical for further agent work.

## Follow-up work after initial handoff

The user has now requested complete setting/feature parity. This remains an ongoing program, not a completed claim. Three local packets are being integrated: OPML export, active-transcript find/next/previous, and durable queue history. Root added playback behaviour preferences (awake/auto-open/speed-adjusted remaining) with strict additive backup/store support. These must pass the next integrated build before being reported as installed.

Transcript reading has returned to its bounded player area. Publisher nested JSON word clocks and inline VTT timestamp markers are preserved; only actual publisher word clocks enable accurate word highlighting. Sentence-only timing remains sentence-level. Visible transcript alone samples controller position every40ms. Cache-v2 refreshes previously flattened transcript data once and retains legacy reading offline. Player pills now set fill and contrast-derived ink explicitly for both toggle states; secondary artwork controls are brighter/chromatic.

**Sync architecture correction:** the iOS project already contains `Backend/sync/README.md`, a Cloudflare Worker/D1 implementation and `ProjectBrink/Service/BrinkSyncClient.swift`. Reuse these contracts. The iOS bridge currently exchanges follow/star/folder/setting/established queue data; progress/history/playlists/bookmarks/stats/files adapters remain authority gates. Do not assume accepted server namespaces mean completed iOS sync. Android must port canonical feed/entity identities, outbox/cursor/restore/account fences and the established queue format; experimental causal writes remain disabled. Missing Android configuration currently being requested: deployed sync API URL and Apple web Services ID/redirect configuration. No secrets should be supplied in chat.

## Latest validated checkpoint — wave one

- All three local packets integrated: OPML export (Profile/Library), active transcript search, and queue history/restore (Up Next/History).
- Root player behaviour preferences persisted/backed-up and wired: keep awake, auto-open player (also voice/Resume), speed-adjusted remaining time.
- Queue history restores through an own-UID custom session command; atomic main-looper pending-only edits preserve the current item and play state. Cold restore checks saved playback revision, play intent, callback request generation, restore epoch and history-clear serial. Refreshes cold Resume/launcher eligibility. Resolver reuses one progress snapshot. Metadata is bounded before any queue change, with explicit failure instead of truncation. Undo-capture failure is surfaced separately from successful queue restore.
- Exact publisher word timing is now parsed and cached-v2; old flattened caches refresh once while legacy content remains usable offline. Sentence-only timing still cannot produce exact word alignment.
- Validation: 508 tests; 0 failures / 0 errors / 0 skipped. Lint 0 errors, 130 warnings. Debug APK + unsigned release AAB built. All18 MPL-covered sources/notices match both packages byte-for-byte.
- No visual, tactile, real-car, simulator or low-end hardware acceptance performed.
- Next concrete work packets, contracts and race tests: `docs/ANDROID_PARITY_IMPLEMENTATION_PLAN.md`.
- Autonomous parity goal active at user’s explicit instruction to continue without routine involvement. Do not mark complete until the audited applicable backlog and validation are actually complete. External Android Apple web-auth setup remains unavailable; endpoint itself is healthy and known.

### Autonomous continuation checkpoint

Validated source pushed to `codex/android-foundation`: `52fd9f8` (feature commit `383f1da`). Pixel install-r and launch succeeded. GitHub CI passed: https://github.com/GowthamOleti/brink-android/actions/runs/42533315803 .

Wave-two integration history (completed in `524cae7`):
- AQ1 pure queue policy, AQ2 portable rules + device ledger/mailbox, AQ3 bounded opt-in WorkManager discovery, AQ5 native settings presentation are frozen.
- ID1 identity-safe refresh covers every saved 128-preview page with a temporary disk index, preserving canonical older GUID/audio IDs and full validators; process orphan cleanup and strict budgets included.
- G1 six sorts/five grouping modes query all lightweight previews off-main, retain 40 results per page, bind keyset cursors to catalogue/membership. G2 additive iTunes seasons preserved in full/preview records and streaming backups.
- Root display defaults use generation-based O(1) Apply to existing, per-show overrides/inherit, portable backup validation/restore. UI handles reload/retry and resets paging on query membership changes.
- Root AQ settings/backup/Application wiring complete. VM listens read-only to committed events, reloads detached snapshots with epoch/timeline/intent/revision guards; never drains the live service mailbox.
- Manual detached queue edits are operations rebased onto the latest durable snapshot, retaining newly acknowledged automatic additions rather than overwriting an older rendered queue. Detached playback startup resolves canonical saved IDs strictly with intent/timeline/queue-intent/restore/revision gates; active replacement preserves engine items directly. Missing queued records fail visibly instead of silently dropping them.
- Wave-two source committed/pushed. AQ4 service/persistence complete with immutable exact receipt acknowledgements in checkpoint AND advance; cold post-write ownership revocation rolls back the entire snapshot+ack transaction. Live metadata resolution checks library revision. Ended engine defers additions; empty sessions stay detached/paused.
- Wave-two receipt: 608 tests, 0 failures/errors/skips, lint/build and Pixel install succeeded (see detailed receipt below). CI run42536170437 is still confirmed live/in progress; do not restart just because observation time passes.
- Freeze all source edits before lint. No UI tests.

N1 packet now implemented (final package/lint validation in progress): actionable new-release notifications use a strict shared episode destination. The former notification PendingIntent requestCode0/generic intent reused identity across shows; extras alone could not fix it. Use explicit action + ID-only target + deterministic data identity, unique notification tag, one off-main preview lookup after loaded/restore gates, no autoplay. Save pending target across Activity recreation; extract Home-owned episode page into a shared destination first.

The active autonomous goal is to continue remaining parity without routine user involvement. Android Apple web-auth configuration is unavailable; user does not know it. Public sync endpoint is already known/healthy. Continue independent local features rather than blocking the whole goal.

## Latest validated checkpoint — wave two

- Automatic Up Next settings: per-show Off/Play next/Play last, global cap, first successful refresh baseline without historical backlog, periodic connected/battery-aware discovery of up to four opted-in followed shows. Mailbox ≤128 commands/256KiB; live batches ≤32. Worker never starts playback.
- Service owns live/cold merge. Snapshot and exact token acknowledgements share a transaction; failures retain applied-token ownership, and revocation after a cold write rolls back both snapshot and acknowledgement. Current item, position and manual ordering are preserved. Ended sessions defer additions; no-current queues remain detached/paused.
- Six exact show episode sorts, five groups (None/Downloaded/Unplayed/Season/Liked), default/inherited/custom settings and O(1) Apply to existing. Lightweight keyset pages retain 40 results per scan over 128-preview inputs; no rich-body loader. iTunes seasons persist in full/preview records.
- Full saved-show identity index prevents reminting older imported episode IDs outside the initial preview window. Temporary disk/metadata budgets, cancellation/source fences and orphan cleanup preserve low-memory behavior.
- Detached manual edits rebase operations on the latest saved queue. Playback replacement retains active engine items or strictly resolves the saved queue off-main, with queue-intent/play-intent/timeline/epoch/revision checks; no silent missing-ID drops.
- Portable queue rules and display settings participate in strict streaming backup validation/restore. Device ledgers/mailbox are rebaselined on normal replacement and recovery; old backups reset absent settings.
- Validation: 608 host tests, 0 failures/errors/skips. Lint 0 errors/135 warnings/1 hint (five new KTX style suggestions, explicit durable commit and transaction handling retained). Debug APK + unsigned release AAB built successfully. All18 adapted-source files and notices match both packages byte-for-byte. Final log `/tmp/brink-parity-wave-two-final.log`.
- No automated UI/simulator, tactile, real-car or physical low-end acceptance run. Keep source frozen until this checkpoint is committed. Goal remains ACTIVE; N1 actionable notifications is the next packet, and the large parity backlog remains in this file/plan.

Wave-two Pixel receipt: install-r succeeded on `2A231FDH2004TJ` (Pixel7), explicit MainActivity launch returned Status ok, process29365 present, filtered recent AndroidRuntime/BrinkPersistence/BrinkAutoQueue startup logs empty. App data retained. This is startup validation, not UI/device-stress acceptance. Handoff copied to Download after checkpoint.

## Latest validated checkpoint — N1 notification destinations

- Shared saved-ID episode details destination extracted from Home. Uses exactly one targeted local lightweight preview off-main in a consistent transaction; notes remain on-demand. Opening details never prepares/plays/enqueues or fetches a publisher feed.
- Explicit OPEN_EPISODE action, sole bounded Unicode-valid ID payload, exact digest URI, own component/package; malformed IDs/identity/extra playback/URL payloads rejected. Each episode has its own immutable PendingIntent. Per-show string notification tags eliminate Java hash collisions.
- Activity pending requests use a tested saved-state codec, preserve their consumption token/voice semantics, and do not replay consumed original intents after recreation. Requests remain pending through loading/restore/recovery; failed-library episode requests offer explicit Cancel. Missing target shows unavailable with Library action; no substitution of current episode.
- Saved visit tokens key the full-screen destination and its dismissal, so a closing older page cannot dismiss a newer notification (including the same episode tapped again).
- Notification worker reuses identity-safe saved-show refresh, header-only checks, and ordered cancellation fences. Existing periodic opt-in behaviour unchanged. A durable notification-delivery outbox is not implemented; an interruption between ledger commit and OS notification remains follow-up reliability scope.
- Validation: 624 host tests, 0 failures/errors/skips. Lint 0 errors/136 warnings/1 hint; new warning is a KTX String.toUri style suggestion. Debug APK + unsigned release AAB built. All18 adapted-source files/notices match both packages byte-for-byte. Log `/tmp/brink-notification-destination-final2.log`.
- No automated UI/simulator, notification-tap/rotation, tactile, car or physical low-end verification. No claim of completed all-feature parity.
- Next packet R1 Fix downloads: ownership/completion authority, bounded file/OS inventory, repaired-copy representation, safe explicit reconciliation; detailed contract in implementation plan. Custom storage/moves depend on this authority layer. Preserve valid files and active playback; no silent bulk deletion/redownload.

N1 integration follow-up: playback outside the visible library preview window previously left ViewModel current metadata null. `BrinkPlaybackPreviewCache` now holds at most eight lightweight, epoch/library-revision-scoped previews; rich notes/chapters are not retained. Explicit episode playback primes the cache; external service/Auto transitions resolve exactly one missing current preview off-main with item/source/cancellation fences and no per-tick retry loop. Pending queue IDs derive from the engine even while metadata is loading. Three added host tests cover preserved older-item metadata, stripped bodies, bounded retention and replacement invalidation. Manual media/notification flows remain unverified.

N1 Pixel receipt: final build install-r succeeded, MainActivity launch Status ok, process29860 present, filtered AndroidRuntime/BrinkPersistence/BrinkAutoQueue recent startup logs empty. Existing app data retained. Handoff copied to Download. This is startup evidence, not UI/notification-tap acceptance. Source checkpoint is committed/pushed on codex/android-foundation. Goal remains ACTIVE; continue R1 next without routine user involvement. CI42536170437 was still live at the last check; the new source push may supersede it through configured workflow concurrency. Do not claim a remote pass without inspecting the new run.

## R1 — verified download reconciliation

- New CopyStore/policy/inventory/repair-session worker/sheet. Entry points Settings → Offline listening → Fix downloads and Downloads → More → Fix downloads.
- Successful fresh app-owned DownloadManager row with exact expected app Podcasts hash path + bytes is completion authority. Completion broadcasts save incremental, owner/generation-bound receipts. A missing OS row can recover from an unchanged receipt (size/mtime/path); filename existence alone is insufficient. No content checksum is claimed. Untrusted/partial/modified/symlink/foreign files stay untouched, with explicit review/missing counts.
- Dedicated derived inventory SQLite cache is bounded32MiB, streamed≤32 OS rows per chunk, single app-scoped Cursor, no all-row map/cutoff. Completed inventory survives process restart; incomplete builds are rebuilt. Actual selected AND current ownership DM IDs are requeried in≤32 batches before adoption, including active rows with null local URI.
- Repair scans catalogue previews32 at a time, no rich bodies. Durable catalogue publication UUID + native installation owner + native session tombstone supplement restore epoch. Ownership/receipts/cursor/counts share one SQL transaction with pre/post cancellation/source checks. System stop preserves resumable Running; explicit cancel revokes authority; restore/recovery invalidates native nonce before replacing SQL, preventing old session resurrection.
- Recovered copies have explicit `OfflineDownload.recoveredFile` and synthetic ID−2, never submitted to DownloadManager remove/query as a real ID. Existing automatic ownership/counts are retained. Focused playback uses strict file validation. Bulk snapshots reuse small existing-inventory metadata and rotate≤32 filesystem validations, invalidated by owner/generation/restore epoch; strict lookup bypasses this cache.
- Protected delete revalidates exact receipt/path before direct file removal. Failed/changed-file deletions retain data for review. The repair worker itself does not download/delete files or change episode progress, bookmarks, likes or notes.
- Downloads rows now load their displayed page's exact preview IDs on IO in32-record chunks, rather than relying on the Home/library preview window. Old restored copies can expose their episode controls without loading rich bodies.
- Initial Mac/Robolectric platform-root alias failures were corrected with bounded canonical root caching and strict file symlink rejection; all helper/integration tests subsequently passed. No unresolved test failure is being hidden.
- Final validation passed: 688 host tests, 0 failures/errors/skips; lint 0 errors/141 warnings/1 hint; debug APK + unsigned release AAB built. All18 adapted-source files and notices match both packages byte-for-byte. Log `/tmp/brink-download-repair-final4.log`. No UI/low-end/broadcast acceptance was run.
- N1 remote CI passed: https://github.com/GowthamOleti/brink-android/actions/runs/42537334690 . Inspect the R1 commit's own run after push; do not infer remote success.

Next local options: custom storage/moves now require a journal and generalized URI authority (file-copy receipts currently bind the app Podcasts root); upstream queue sorting/media-action configuration remain unimplemented and can proceed independently. The full parity goal remains ACTIVE. Android Apple Services ID configuration remains unavailable; continue local work instead of re-asking the sleeping user.

R1 completion broadcast configuration: source manifest now exports only BrinkDownloadCompletionReceiver, protected by sender permission `android.permission.SEND_DOWNLOAD_COMPLETED_INTENTS` (not requested by Brink). The Pixel's DownloadProvider uses a separate UID and holds that signature permission; the former private receiver could exclude its broadcasts. New manifest contract test prevents reverting to an unprotected/private receiver. Receiver still resolves only known owned completed IDs and verifies actual file evidence; intent extras cannot mint a completion record. AOSP definition/uses-permission: https://android.googlesource.com/platform/packages/providers/DownloadProvider/+/refs/heads/main/AndroidManifest.xml . Actual completion-broadcast delivery and OEM behavior remain physical acceptance work; no automated UI/broadcast interaction was run.

R1 displayed-row metadata refinement includes a real loading state and retry for transient read errors, distinct from a genuinely unavailable episode. Only displayed ID pages are resolved, in32-record IO chunks; no rich-body loads from list composition.

R1 validation scope: 64 new host tests cover trusted/partial/foreign/symlink/missing-file cases, lost mapping and OS row loss, automatic ownership, protected deletion, sampled32-file checks vs strict playback lookup, 161-row paging with storage restarts, transactional cursor/count/ownership rollback, stale/native/source revocation, worker cancellation queued behind a controlled writer, inventory reuse/rebuild/budgets, metadata root aliases and receiver manifest permissions. Device RAM/slow-SD/OEM timing and actual user flows remain unverified; do not claim performance acceptance or all-feature parity from these host tests.

R1 Pixel receipt: final debug APK installed with `-r`, MainActivity explicit launch returned Status ok, process9409 present. Filtered recent AndroidRuntime/BrinkPersistence/BrinkAutoQueue logs were empty. Compiled APK manifest independently shows the completion receiver exported with SEND_DOWNLOAD_COMPLETED_INTENTS sender permission. User data retained; no repair run or UI interaction was automated. Handoff copied to Downloads after the source checkpoint. The full parity goal remains ACTIVE.


## P03 — Up Next sorting and bounded row resolution

- Up Next → Sort offers newest/oldest release date and shortest/longest remaining duration. The current item, position and play intent stay unchanged. Unknown metadata sorts last; equal keys retain the existing manual order (Brink has no historical addedDate field to invent). This is a one-shot sort, not an automatic continuously reordered queue. Upstream duration options exist behind a source feature flag; do not claim verified production rollout.
- `thirdparty/PocketCastsUpNextSort.kt` adapts pinned upstream `UpNextSortType.kt`; its MPL notice/provenance and exact bundled source are retained. All19 adapted sources must match both packages byte-for-byte.
- The service owns the operation through an own-UID MediaSession command carrying only mode+restore epoch. Sort work reads <=32 previews per IO transaction, retains ID/date/remaining-number keys and checks cancellation/source ownership while reading/comparing. No show-note/transcript bodies or feed requests.
- Date/duration sorting preserves every pending ID, including metadata-missing entries. Remaining time uses independent resume positions, with completed queued items starting their replay from zero. Pending progress changes invalidate a duration sort; current-episode ticks do not. Queue/timeline/play-intent/restore/library/history fences prevent stale writes.
- Detached saved queue + undo history commit in one SQL transaction with a post-write cancellation/ownership check that rolls back both. Saved current ID/position are retained; no-current remains detached and never autoplays. Live playback receives one pending-range `replaceMediaItems`, followed by the ordered checkpoint. A failed active checkpoint schedules a fresh-engine snapshot retry rather than replaying stale work or overwriting detached state.
- The old Up Next list flattened only currently retained show previews and silently hid IDs outside that window. It now renders ID pages of50, resolves metadata on IO in32-record chunks, offers Load more, and retains unavailable entries with explicit remove/retry. Long-press reorder and accessibility move actions remain. Very large queue engine application cost and long-session retained preview growth need device profiling; bounded row/IO loading is not a performance acceptance claim.
- Host tests exercise all four comparators, stable ties/unknowns, remaining-time/replay semantics,10,001 IDs, malformed command rejection, source replacement, newer detached writes, cancellation/post-write owner revocation rolling back queue+history, and251 unresolved saved IDs. A real Media3 ExoPlayer host test confirms pending replacement retains current item/position/playWhenReady/idle state; no prepare/network/activity/UI was used. Actual READY audio continuity and visual/large-text/low-end device acceptance remain manual.
- R1 remote CI passed: https://github.com/GowthamOleti/brink-android/actions/runs/42540338588 . This does not establish the new P03 commit's remote result.
- Next local packet: P06 default episode-row Play/Download action, followed by P07 configured Up Next swipe. Read pinned upstream settings semantics and preserve explicit episode/queue actions. External Apple web-auth remains documented unavailable; do not keep asking the user.

P03 final build receipt:704 host tests,0 failures/errors/skips; lint0 errors/141 warnings/1 hint. Debug APK and unsigned release AAB built successfully; all19 adapted-source files and notices match both packages byte-for-byte. Integrated log `/tmp/brink-queue-sort-final.log`. Sources were frozen throughout integrated lint. No UI/simulator/physical low-end acceptance was run. Parity goal remains ACTIVE.

P03 Pixel receipt: `install -r` succeeded with app data retained. Explicit MainActivity start returned Status ok and delivered to the already running top instance; process10201 present. Filtered recent AndroidRuntime/BrinkPersistence/BrinkAutoQueue error logs were empty. This is install/warm-start evidence, not manual sort/audio/UI acceptance. Handoff copied to Download after updating this receipt.


## P06/P07 — episode-list actions and native queue swipes

- Settings → Episode lists contains the saved Play/Download primary row-button choice and Next/Last queue-swipe choice. Defaults preserve Play and use Next for the new leading swipe. Values persist on the ordered writer, survive process reopen, remain global with custom show audio effects, and are additive strict portable-backup fields. Old backups retain existing defaults; malformed enum/type values are rejected before restore. Playback-sheet saved drafts preserve both fields through recreation/apply.
- Common `EpisodeRow` screens now use the pinned upstream priority rules: failed current playback retries, active/pending playback pauses, completed marks unplayed, successful downloads play, active/pending/paused transfers cancel in Download mode, and absent/failed transfers download. Non-HTTPS/local sources remain playable. Explicit menu Play/Next/Last/Download/Cancel remain. Artwork still opens the show; row body keeps its existing explicit Play flow. Top carousel/episode toolbar Play remains explicitly Play.
- Adapted `thirdparty/PocketCastsEpisodeRowActions.kt` contains pure rules from pinned upstream `PlayButtonType.kt` and queue selection in `SwipeRowActions.kt`. Provenance/MPL notice and exact source packaging retained; now20 adapted source files. Upstream special model/analytics/services are not copied into the app.
- Native M3 `SwipeToDismissBox` handles horizontal drag arbitration and its own settle motion. Leading action follows the configured queue choice; already queued rows remove and the current episode has no pending-queue action. Trailing archive uses Brink’s existing confirmation; unarchive is immediate. Local imports have no archive gesture. Both actions have accessibility alternatives. Selection/loading/restore/failed/busy/disconnected modes disable gestures. State is transient rather than saveable and a commit latch prevents recompositions from repeating a completed gesture during reset; epoch guards prevent old-library callbacks. No metadata/IO is loaded per drag frame.
- This covers shared list rows, not all upstream swipe trays. Inbox custom cards and custom Up Next drag rows retain explicit controls. Upstream reveals secondary queue/share/playlist buttons and context-specific remove/manual-list/file actions; added P21 makes this wider gap explicit. Do not call complete swipe-feature parity.
- Playback reliability fix discovered here: `togglePlayback` now pauses a pending playWhenReady intent instead of issuing another Play while buffering. Failed/ended media still takes the retry/replay path. Runtime intent is published separately from actual audible playing state; it is not exported as a saved setting/session.
- New host coverage checks rule priorities across every Android transfer phase, foreign-current failure isolation, local/non-downloadable sources, controller-independent data actions, loading/restore/busy gates, current/queued/Next/Last decisions, buffering/paused/failed/ended intent, database reopen and show inheritance, additive backup defaults and strict invalid enums. Gesture motion/RTL/back-edge/long-press accessibility acceptance remain manual; no UI/simulator tests.
- After this checkpoint continue P17 Up Next tap-to-play and P11 player long-press menu, then P12 notification/Auto action customization. P17 upstream key is `tapOnUpNextShouldPlay` (UpNextAdapter.kt126/141 and UpNextFragment.kt515/529), not the tracker’s earlier guessed name. Preserve Brink’s user-required long-press drag gesture rather than replacing it without design consideration.

Additional audit finding from the pinned UpNextAdapter: Up Next has an account-tier-gated shuffle toggle, absent from the previous inventory. Added P22; do not treat P03 date/duration one-shot sorting as shuffle parity. Next implementation must inspect how the queue preserves/reconstructs order when shuffle is disabled, and avoid randomly rewriting a large active queue or replacing current playback.

P06/P07 final receipt:714 host tests,0 failures/errors/skips; lint0 errors/141 warnings/1 hint. Debug APK + unsigned release AAB built. All20 adapted-source files and notices match both packages byte-for-byte. Full log `/tmp/brink-row-actions-final.log`. No UI/simulator/physical low-end acceptance was run. P03 CI42541934928 was confirmed still live in its build/test/lint step at the last read; inspect its result/new source run rather than inferring success. Parity goal remains ACTIVE.

P06/P07 Pixel receipt: `install -r` succeeded with existing app data retained. Explicit MainActivity start returned Status ok/delivered to the already running instance; process11788 present. Filtered recent AndroidRuntime/BrinkPersistence/BrinkAutoQueue errors empty. Handoff copied to Download. Startup evidence does not establish swipe/row-button/audio/low-end acceptance; no UI interaction was automated.


## P17 — Up Next tap preference and CI transport recovery

- Settings → Player behaviour → Play Up Next on tap. Enabled preserves existing immediate play; disabled opens the shared ID-targeted episode destination without issuing Play/prepare/network. Applies to the main Up Next screen, collection route and the full player’s Up Next panel. Player-panel details close the player and use the canonical app destination/visit token; no duplicate rich episode page implementation.
- Pending rows expose explicit Play episode and Episode details in More in either mode; artwork retains show navigation. Long-press remains drag-to-reorder in both modes as explicitly required by the user. Upstream swaps tap/long-press playback/details; Brink intentionally prioritizes the user’s drag requirement and retains the alternate action in More.
- Added strict optional boolean to persisted playback preferences, portable backup codec and saved playback-sheet draft. Older settings/backups default true. Reopen/show-inheritance tests preserve false; invalid type/null backup values fail before restoration. Queue titles now explicitly ellipsize after two lines.
- CI42542871560 failed before source tasks because Maven Central returned HTTP429 for Robolectric `nativeruntime-dist-compat:1.0.19`; the ConfigurationCacheError was a wrapper around that transport failure. Log `/tmp/brink-row-actions-ci-failure.log`. This is not a source/test pass and not a reason to disable tests/configuration cache. New `android/ci-checks.sh` retries the same complete check at most3 times only for the actual GET/HEAD429 transport exception, logs every attempt under uploaded build/reports, preserves failure exit status and defaults to20s backoff. Compile/test/lint/403 failures are not retried. Python shell contract tests use a fake Gradle process; workflow runs them before real checks.
- Final local receipt:715 Android host tests,0 failures/errors/skips;6 CI shell contract tests pass; lint0 errors/141 warnings/1 hint. Debug APK + unsigned release AAB built successfully. All20 MPL-adapted source files and notices match both archives byte-for-byte. Log `/tmp/brink-upnext-tap-final2.log`. An initial compile caught a second CollectionScreen caller in Player.kt; all callers are now wired and the full corrected build passed. No UI/simulator/low-end acceptance was run.
- Next implement P11 using the detailed service-ownership contract appended to the implementation plan. Upstream trigger is Skip forward long press, not Play/Pause. Do not route Next episode through MediaController.seekToNext: Brink intentionally forwards that command to headphone/Auto skip behavior. Goal remains ACTIVE.

P17 Pixel receipt: `install -r` succeeded, retaining existing app data. Explicit MainActivity start returned Status ok/delivered to the existing top instance; process15170 present. Filtered recent AndroidRuntime/BrinkPersistence/BrinkAutoQueue error logs empty. Handoff copied to Download. This is install/warm-start evidence; preference navigation, drag, physical audio, UI and low-end acceptance remain manual.


## P11 — Skip-forward episode actions

- Hold Skip forward to open native M3 episode actions. The native persistent action tooltip contains Mark played and conditional Next episode; the control group’s overflow and a custom accessibility action also open it. Native TooltipBox owns the long-press gesture rather than adding a competing clickable. Inspected Material3 1.5.0-rc01 `internal/BasicTooltip.kt`: it observes Initial pointer events and consumes the release after a recognized hold. Actual gesture/accessibility/device acceptance remains manual.
- Menu opening is an immediate own-UID session command with expected episode ID + restore epoch, no catalog/disk/network lookup. Service retains one UUID ticket bound to current/next IDs, epoch, timeline/play/seek/transition/request/library versions. Opening a newer menu replaces it; execute is single-use and rejects stale-away/back sessions and malformed/extra payloads. Action command contains only ticket+enum. No portable/persistent capability or source URLs.
- Mark played records completion then consumes the current engine window. Next saves its resume without completing it. Both resolve only the next lightweight preview/show intro on the ordered writer, replay a completed next item from zero/intro, preserve every remaining pending ID, and atomically commit progress, next playback snapshot and exactly captured auto-queue receipts. Ownership/cancellation checks before and after writes roll back the whole transaction. Compound progress uses one decode/write/revision, including next replay, instead of repeated full resume-map decode/encoding.
- Service pauses under the advancing checkpoint gate, applies via underlying ExoPlayer rather than the headphone/Auto forwarding commands, removes all past windows plus current, then seeks the retained next MediaItem. Completing the last item cannot resurrect a past window. Paused intent stays paused; pending play resumes only if no newer pause/session/timer superseded it. A rejected action resumes its internal pause after independent seek/queue edits, but never after user Pause, newer item transition or restore. Work cancelled while queued checks coroutine/source ownership before SQL mutation. UI transient progress shows loading until the menu handshake actually fails, not a premature error.
- Explicit Mark played tells the existing sleep controller about one completed episode before native removal; duplicate native transition does not double-count. Manual Next preserves episode-count timer behavior. Chapter/time controller handling remains active. Retention continues through existing progress listeners and configured rules; no unrequested unconditional deletion/archive.
- New host tests cover ticket replacement/single use/all source fences, strict request/reply decoding, Next/completed/no-next/missing-next outcomes, resume/replay/show intro,251 unresolved tail IDs retained, real SQLite rollback/source revocation/cancellation, delayed ordered writer, exact mailbox token acknowledgement/rollback/epoch, one compound progress revision, timer counting and real Media3 engine prefix removal/current/pending validation without prepare/network. No UI/service lifecycle/READY audio/OEM/low-end acceptance was automated.
- These files implement Brink’s Media3/M3 architecture independently from upstream’s Room/playback manager/M2 sheet. Upstream behavior was inspected at the pinned revision; existing MPL adaptations/notices/source distribution remain intact (20 exact source files).
- Next P12: configurable notification/Auto media actions. Inspected pinned MediaActionsPage/ViewModel: custom-action visibility, ordered five actions with first3 prioritized, and next/previous-track skip-buttons preference. Preview lists Archive, Mark played, Next episode, Speed, Star; verify the authoritative Settings.MediaNotificationControls enum and playback handler before implementing. Brink currently publishes default Media3 actions, no custom CommandButton/media preferences. Keep ticket commands own-UID; any new trusted Auto action commands need a separate explicit allow policy and must not grant queue-history/restore/menu authority to remote callers.

P11 final local receipt:738 host tests,0 failures/errors/skips; lint0 errors/141 warnings/1 hint. Debug APK + unsigned release AAB built. All20 MPL-adapted sources and notices match both archives byte-for-byte. Final log `/tmp/brink-player-menu-final2.log`. Sources were frozen throughout each integrated lint run; second run verifies the one-decode progress refinement and honest initial loading state. Existing six shell CI retry contracts were unchanged in this batch. No UI/simulator/physical low-end acceptance was run. Goal remains ACTIVE.

P11 Pixel receipt: `install -r` succeeded with existing data retained. Explicit MainActivity start returned Status ok/delivered to the already running instance; process15915 present. Filtered recent AndroidRuntime/BrinkPersistence/BrinkAutoQueue errors empty. Handoff copied to Download. Startup evidence does not establish long-press/actions/audio/low-end acceptance. Remote CI42543682422 (preceding P17 source) was verified live in the build/test/lint step at01:20UTC, job128923978529, started01:05UTC; not a pass or a terminal failure. New source push may supersede it through configured concurrency. Inspect the new commit’s run without restarting solely due elapsed time.

## B1 — Pocket Casts full-parity Batch 1 (playback and queue)

Full re-sweep and batch order: `docs/ANDROID_POCKET_CASTS_FULL_PARITY_GAPS_2026_11_09.md` (adds N-series gaps from upstream `Settings.kt`, deep links and feature modules).

- **P05 Autoplay** (`BrinkPlaybackContinuity.kt`): explicit plays record a source (show page → show, Downloads, Liked, open manual/smart playlist; Home/Search/Up Next/episode page → none; bookmark seeks keep the previous source). On STATE_ENDED with Up Next empty, the service waits for the completion commit, then picks the first unplayed, unarchived episode after the finished one in that list (show uses exact display sort/grouping with the finished episode kept in its unplayed/downloaded group; wraps to first). Guards: timeline/play-intent/restore/library generation, end-of-episode sleep stop serial captured before `sleepTimer.onEnded()`, playWhenReady at end. Default on, as upstream.
- **P22 Shuffle**: Up Next header toggle. On each automatic advance (and when enabled) one random pending row is moved to the top, so the visible next item is the real next item. Deviation from upstream (which picks invisibly at finish) is deliberate for queue transparency; enabling captures queue history first.
- **P16 Intelligent resumption**: 10/15/30 s rewind after 5 min/1 h/24 h pauses; device-local pause marker survives process death; applies only when position still matches the pause; combines with per-show resume rewind (larger rewind wins).
- **N05 Play over notifications**: Never = Media3 focus with speech (pause on duck); Duck = Media3 focus with neutral content (volume lowered); Always = Media3 focus off plus `BrinkAlwaysPlayFocus` (willPauseWhenDucked, ignores can-duck, pauses/resumes for transient loss, 1 s debounced abandon).
- **N04 Seek accuracy**: `BrinkExtractors` always enables constant-bitrate seeking (upstream default) and adds MP3 index seeking when on; applies to the next media source created.
- **N02 Follow shows you play** (VM, in-app plays only), **N03 Cache whole episode while streaming** (unique WorkManager job reading through Brink's own caching source; capped at 3/4 of the 32/128 MB stream cache; Wi-Fi unless mobile-data downloads are on), **N06 Save Up Next as playlist** (Up Next order sheet).
- **P02 Only add to top**: Automatic Up Next → "When the limit is reached". Play-next releases displace the newest automatic Play-last row first, then existing rows from the end (never the batch anchor); Play-last releases still stop. Merge reports `removedIds`; live drain removes them, cold drain writes the merged snapshot. Optional `limitBehaviour` rules field; older files decode as Stop adding. Fixed `setLimit` previously rebuilding settings from scratch.
- **N01 Chapter skipping**: checkboxes in the player chapter sheet; at least one chapter stays selected. Device-local store (300 most recently edited episodes). Service loads chapters only for episodes with deselected chapters and checks every 300 ms while playing; final deselected chapter jumps to the end once duration is known.
- **P18 Download all** (show menu; newest 100 unplayed remote episodes through the existing bulk path), **P19 smart playlist membership** in Show settings (all-shows rules convert to explicit followed shows minus this one; folder rules are read-only; never widens to all shows).
- Playback sheet Apply now merges only the fields it edits onto the latest saved settings (prevents overwriting shuffle and other switches changed while the sheet was open). Sheet draft saver carries the new fields.

Tests: `BrinkPlaybackContinuityTest` (13) and `BrinkAutoQueueLimitBehaviourTest` (7) pass. Full receipt below. No UI, simulator, physical audio-focus, Bluetooth, car or entry-level device acceptance was performed; focus behaviour with calls/navigation prompts and shuffle/autoplay listening flows need manual checks.

B1 final receipt: 758 host tests, 0 failures/errors/skips; lint 0 errors / 149 warnings / 1 hint (8 new: ApplySharedPref on worker-thread `commit()` consistent with existing stores, UseKtx, one existing-pattern ConfigurationScreenWidthHeight). Debug APK and unsigned release AAB built (`:app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease --max-workers=1`, sources frozen during lint). Pixel 7 `install -r` succeeded with data retained; MainActivity start Status ok; process present; filtered AndroidRuntime/BrinkPlayback/BrinkPersistence/BrinkAutoQueue errors empty. Install/start evidence only — no listening, focus, shuffle, autoplay, chapter-skip or low-end acceptance. Next: Batch 2 (P10 player shelf, P12 media actions, N07–N09, N11, P21).

## B2 — Pocket Casts full-parity Batch 2 (player, notification and media controls)

- **P10 Player shelf** (`BrinkPlayer.kt`): shortcuts render in the saved `shelf` order (Like, Bookmark, Transcript, Chapters, Up Next, Notes, Download by default; Share, Go to show and Mark as played available). A More chip opens "Player shortcuts": hidden shortcuts as actions, show/hide switches and up/down reorder buttons (no drag handle, TalkBack-friendly), Reset to default.
- **P12/N07 Media actions** (`BrinkMediaControls.kt`, `BrinkServiceCommands.kt`, service): `setMediaButtonPreferences` with skip back/forward in the back/forward slots, or Previous plus Next episode when "Skip buttons" is off. Custom actions follow the saved order: Speed (cycles 1→1.2→1.5→1.8→2→1×, honouring per-show custom playback), Mark as played and Next episode (both via the existing single-use player-menu ticket), Archive (advance to next, then archive the old episode; hidden without a next episode because the current episode is never archived in place), Like. Buttons rebuild only when inputs change. Media action commands are offered to every accepted controller; queue-history, sort, player-menu and episode commands stay own-UID.
- **N08** hides the paused media notification through `onUpdateNotification`; **N09** strips artwork from session metadata (notification, lock screen, car) from the next metadata update; app UI artwork is unaffected.
- **N11 New-episode actions** (`BrinkEpisodeNotificationActions.kt`): up to three of Play, Play next, Play last, Archive, Download. Explicit immutable broadcasts to a non-exported receiver; Download writes directly; others use the own-UID `BrinkEpisodeCommands` service command (Play keeps Up Next and resume/intro rules; queue edits handle live and detached queues; Archive never touches the playing episode). Sound/vibration open the Android channel settings (Android 8+ owns them).
- **N30** Clear Up Next (Up Next order sheet and mini-player menu, confirmation, queue-history copy) and a mini-player long-press menu: Mark as played, End playback (service stops and dismisses the current episode, keeping Up Next as a detached queue), Clear Up Next, Open Up Next. `PocketMiniPlayer` (MPL file) gained an optional `onLongPress`; sources are bundled automatically.
- **P21 Swipe trays** (`BrinkEpisodeSwipe.kt` rebuilt on `anchoredDraggable`): partial swipe opens a two-button tray, full swipe runs the first action, RTL mirrored, every action also an accessibility action. Episode rows: leading configured queue action + the alternate; trailing Archive/Unarchive + Share. Up Next rows: Move to top; Remove + Move to bottom (disabled while dragging).
- Service-side like/speed edits bump `externalEditRevision`; the view model's existing poll reloads likes and show settings so later saves cannot overwrite them.

Tests: `BrinkMediaControlsTest` (7) and `BrinkServiceCommandsTest` (2) pass. Not verified on device: notification/lock-screen/Auto button rendering per Android version, hidden-paused-notification service lifetime, notification action delivery from background, tray gestures and feel. Visual swipe/sheet review is the user's.

B2 final receipt: 767 host tests, 0 failures/errors/skips; lint 0 errors / 155 warnings / 1 hint; debug APK and unsigned release AAB built with `--max-workers=1`. This run included concurrent, completed edits from the "Material 3 Expressive dynamic fonts API" session (BrinkPlayerControls, BrinkExtras, BrinkDriveScreen, BrinkTypography, BrinkExpressiveShapes, Google Sans Flex font, widget layouts); sources were unchanged from start to end of the run. Pixel 7 `install -r` succeeded with data retained; MainActivity Status ok; process present; filtered AndroidRuntime/BrinkPlayback/BrinkPersistence/BrinkAutoQueue errors empty. Install/start evidence only. Next: Batch 3 (library, show and appearance: N12–N16, N26, N28, N29, N13, P20, L11–L15).

## B3 — Pocket Casts full-parity Batch 3 (library, show pages and appearance)

- **Library settings** (`BrinkLibrarySettings.kt`): one small `librarySettings` record in brink-native plus a strict optional `librarySettings` backup section (unknown shows dropped on restore, invalid enums rejected). Holds layout (large/small grid, list), sort (name, latest release, recently played, date followed, custom), unplayed badges (off/count/newest dot; monochrome ink badge), custom order, per-folder sort, follow dates (recorded from now; older follows sort by name), show-archived default, episode-artwork surfaces, theme, dark Up Next and region.
- **Library UI**: layout/badges menu, sort menu with per-folder override and "Use library order", custom-order sheet (top/up/down buttons, new follows join the end), Suggested folders (on-device grouping of unfiled followed shows by shared category; upstream uses a server). `PocketPodcastGrid` (MPL) gained `minCellSize`.
- **Show page**: Website and Support (Podcasting 2.0 funding) pills; "Recommended by this show" from `podcast:podroll` entries that carry a feed URL (feedGuid-only entries need a directory service); tapping opens the show without following via `openFeed`. "Show archived" chip on the Episodes filter (archived kept alongside unplayed). Show menu "Add to folder…" sheet (one folder per show, move, remove, create).
- **Feed/catalog**: `Show.link`, `fundingUrl`, `podroll` (https only, ≤50, de-duplicated) parsed from channel `<link>`, `podcast:funding`, `podcast:podroll/remoteItem`; `podcast:publisher` remote items are ignored. Header codec writes them only when present; backup validation checks them.
- **Region**: repository reads the storefront for search, Discover and Android Auto search; cache keys include it; changing it clears the directory cache and reloads Discover. Default is the device region (India when the device has none), replacing the fixed `in`.
- **Appearance**: monochrome System/Light/Dark theme (`LocalBrinkDarkTheme` replaces direct system reads), episode artwork per surface through `brinkEpisodeArtwork()` (Home, player and mini-player, Up Next, lists/pages), Refresh all artwork (clears Coil memory/disk caches, refreshes widgets, re-keys covers), Dark Up Next for the player's Up Next panel.
- **Not adopted, by design**: folder colours and widget wallpaper colour (conflict with the monochrome baseline in AGENTS.md); alternate app icons await icon artwork and a launcher-alias decision (switching the launcher component would remove existing home-screen icons once).

Tests: `BrinkLibrarySettingsTest` (9) passes alongside feed parser, backup and catalog suites. Full receipt below. Visual review of grids, badges, menus and sheets is the user's.

B3 final receipt: 776 host tests, 0 failures/errors/skips; lint 0 errors / 158 warnings / 1 hint; debug APK and unsigned release AAB built (`--max-workers=1`, sources unchanged during the run; other sessions idle). Pixel 7 `install -r` succeeded with data retained; MainActivity Status ok; process present; filtered AndroidRuntime/BrinkPlayback/BrinkPersistence/BrinkAutoQueue errors empty. Install/start evidence only. Next: Batch 4 (storage, data and files: L01, L03, L04, L06, N17, L08, N18, N32, N33, N35, L10).

## B4 — Pocket Casts full-parity Batch 4 (storage, data and files)

- **Storage** (`BrinkStorageSettings.kt`): usage summary (recorded download bytes, stream cache, artwork cache, free space; computed off the main thread), Manual cleanup (Played / Unplayed / In progress, include liked) through the existing paged, protected `manage()` path with new `DeleteUnplayed`/`DeleteInProgress` actions and `keepLiked`; Clear streaming cache (`BrinkAudioCache.clear`, locked spans kept); Clear artwork cache.
- **Download location (L01, partial)**: "Save new downloads to" Phone storage / SD card, shown only when a removable volume is mounted. DownloadManager writes to Brink's app folder on the card. Existing downloads are not moved; SD copies have no recovery receipt (receipts trust the primary podcasts root only), so they degrade to normal DownloadManager tracking. Moving existing copies needs receipt/repair trust-root work and is still open.
- **Data**: Background refresh switch gates feed refresh in the release-alert, automatic Up Next and automatic-download workers (queue/playlist downloads and manual refresh still run). Warn before streaming on mobile data (explicit plays of non-downloaded remote episodes; Stream / Download / Cancel). Play video as audio disables the video track in the service.
- **Import**: OPML from a link (bounded fetch, same parser and 100-feed subscribe loop as file import, now shared as `followFeeds`, which also records follow dates); Import from another app guide (instructions only, nine sources).
- **Files**: episode page for imported files offers Rename, Change artwork (copied privately, ≤5 MB) and Delete (only Brink's private audio/artwork files are removed; the playing file is kept; queued copies leave Up Next). Files sort (newest/oldest added, title A–Z/Z–A, shortest/longest) via new smart-engine title sorts; new imports record their added time. Delete files after playing runs from the view-model poll while Brink is open. `replaceLocalFiles` can remove the last file (mergeShows cannot).
- **Playlists**: per-playlist automatic download limit (first 5/10/20/40/100, or all matching as before); smart playlists rank the whole catalogue for limited playlists. Smart playlist Media type rule (audio/video, inferred from the media URL extension).
- **Video (L10)**: player shows a `SurfaceView` attached through the MediaController when the current item has a video track (no new dependency); picture-in-picture (`supportsPictureInPicture`, config changes handled in-activity, auto-enter on Android 12+, `onUserLeaveHint` below) renders only the video.

Not adopted: refresh-progress notification (would need a data-sync foreground service). Tests: `BrinkStorageDataTest` (5) passes with smart, download and library suites. Not verified on device: SD card destination, PiP entry/exit, video surface across rotation/PiP, manual cleanup on large libraries.

B4 final receipt: 781 host tests, 0 failures/errors/skips; lint 0 errors / 164 warnings / 1 hint; debug APK and unsigned release AAB built (`--max-workers=1`, sources unchanged during the run; other sessions idle; the performance-audit session only added `docs/PERFORMANCE_AUDIT_2026_11_09.md`). Pixel 7 `install -r` succeeded with data retained; MainActivity Status ok; process present; filtered AndroidRuntime/BrinkPlayback/BrinkPersistence/BrinkAutoQueue errors empty. Install/start evidence only. Next: Batch 5 (transcripts, bookmarks and sharing: D05–D10, N19, N20, N27, N31).

## B5 — Pocket Casts full-parity Batch 5 (transcripts, bookmarks and sharing)

- **Bookmarks**: optional `excerpt` (transcript passage) on `Bookmark`, persisted only when present, validated in backups (≤20,000 chars). Bookmark passage / Share passage in the transcript header act on the paragraph being read (system text selection still provides copy/share of any text). Episode bookmark sheet edits the note and excerpt and has its own remembered sort; the Bookmarks screen sort is remembered separately (`librarySettings.bookmarkSortLibrary/Episode`). Headphone bookmarks post a quiet notification (Add a note opens Bookmarks; Delete removes that exact bookmark via a non-exported receiver).
- **Links** (`BrinkSharing.kt`): `brink://episode?feed&guid&audio&t&end`; share text = optional quote, title/show, time or range, publisher page (or audio with `#t=` media fragment) and the Brink link. MainActivity VIEW filter for `brink://episode`; strict parser (https feed, bounded IDs/times, unknown parameters or malformed times reject the link). Inbound links resolve in the library or the publisher feed without following, then open the episode page with "Play from" — never autoplay. `Link` and `Bookmarks` launch targets round-trip through saved state. Verified HTTPS app links still need a Brink domain.
- **Share sheet** (`BrinkShareUi.kt`, episode page + player Share): episode link, link at current time, share cards (square/story/landscape PNG with artwork; cache/shares via a FileProvider limited to that folder, six newest kept), QR codes (ZXing core 3.5.3, Apache 2.0, notice in assets/licenses/zxing and the open-source screen), clip editor.
- **Clips** (`BrinkClips.kt`): up to five minutes, ±1/10 s adjusters, preview (plays the range once, pauses at the end), export as .m4a with platform MediaExtractor/MediaCodec/MediaMuxer from the downloaded copy or the stream, or as a range link or card. Video clip export is not implemented.
- **Search history**: last 20 distinct terms, newest first, device-only (not in backups); tap to search, remove one, Clear all.
- **Playlists**: manual playlist "Add episodes" picker (search followed shows and files, multi-select up to 100, existing bulk add path).
- Coordination: the "Performance audit and simplification" session concurrently moved live playback position into `BrinkViewModel.playbackPosition` / `LocalBrinkPlaybackPosition` and changed BrinkStorage/BrinkProgress checkpointing; Batch 5 code reads position through that API.

Tests: `BrinkSharingTest` (9) includes a QR encode→decode round trip; the inbound parser test caught and fixed a malformed-time bug. Not verified on device: clip transcoding across codecs/streams, share sheet targets, notification actions, link opening from other apps.

B5 final receipt: 795 host tests, 0 failures/errors/skips (includes the performance session's BrinkStorageTransactionMemoTest and its storage/progress changes); lint 0 errors / 172 warnings / 1 hint; debug APK and unsigned release AAB built (`--max-workers=1`, sources unchanged during the run with the performance session paused by agreement). Pixel 7 `install -r` succeeded with data retained; MainActivity Status ok; process present; filtered AndroidRuntime/BrinkPlayback/BrinkPersistence/BrinkAutoQueue errors empty. Install/start evidence only. Next: Batch 6 (stats/recap, Engage, in-app review, Tasker, voice, Cast, Automotive, Wear OS, TV).

## B6 — Pocket Casts full-parity Batch 6 (stats, recap and integrations)

- **Listening stats** (`BrinkListeningStats.kt`): separate `BrinkListeningStatsRecorder` (Player.Listener; 5 s sampler that runs only while playing; seeks and transitions close intervals; buffered writes to the `brink-stats` family every 30 s or on pause, on the persistence worker). Records wall-clock listening, speed savings (wall × (speed − 1)), trimmed silence (media beyond wall × speed, jitter-filtered and capped), forward skips and intro/outro auto-skips (`markAutoSkip()` hooks before those two seeks). Daily buckets (400 days), per-year show totals and per-year distinct-episode counts (5-byte hashes, ≤1000/year; current and previous year only). Not backed up. Service changes: four one-line hooks, agreed with the performance session; checkpoint/ticker untouched.
- **Stats UI** (`BrinkStatsScreen.kt`): Profile → listening row opens totals, time saved breakdown, 30-day bars, top shows this year, Reset stats; loaded on demand (no polling, nothing ticking in BrinkState). **Recap**: hours, days, episodes, top 5 shows, biggest day, story-format card share.
- **Integrations** (`BrinkIntegrations.kt`): Engage continuation cluster (≤5 recent unfinished episodes with brink:// links; published on MainActivity stop and on Engage republish broadcasts; visible only after Google enrolment). Play in-app review (≥5 finished episodes, ≥7 days installed, ≤ once per 120 days) and About → Rate Brink. Tasker/Locale plugin (edit activity + fire receiver; playback controls and sleep timer only). Voice play-from-search already existed.
- Dependencies added: `com.google.android.play:review-ktx:2.0.2`, `com.google.android.engage:engage-core:1.5.9`.
- **Separate projects, not started here**: Google Cast (remote player ownership in the service), Wear OS app, Android TV app, dedicated Android Automotive build, N34 playback-issue help and log export.

Tests: `BrinkStatsIntegrationsTest` (6). Not verified on device: stats accuracy during real listening, Engage publishing (needs enrolment), review flow (needs a Play-installed build), Tasker plugin discovery and firing.

B6 final receipt: 801 host tests, 0 failures/errors/skips; lint 0 errors / 184 warnings / 1 hint; debug APK and unsigned release AAB built (`--max-workers=1`, sources unchanged during the run; other sessions idle). Pixel install NOT done: the Pixel 7 (2A231FDH2004TJ) was disconnected from adb at install time. Install the debug APK manually once it is reconnected.

## Settings and Profile — Pocket Casts layout

- **Settings** (`SettingsScreen` in BrinkScreens.kt): top-level category list in Pocket Casts order — General, Notifications, Appearance, Storage & data use, Auto archive, Auto download, Auto add to Up Next, Headphone controls, Import & export, Privacy, Advanced, About (Plus, developer and beta entries do not apply). Each opens its own page with a back row; system Back returns to the list. Every existing setting is kept; regrouped as upstream: playback/episode lists/player/continuous playback/display defaults/library/haptics under General; storage, data use, Fix downloads and mobile-data downloads under Storage; seek accuracy and whole-episode caching under Advanced; OPML import/export, other-app guide, Library Backup and Restore under Import & export; headphone previous/next and bookmark sound get their own page (previous/next open the playback sheet's controls); Privacy states what Brink stores. `BrinkStorageSettingsSection` and `BrinkAppearanceSettingsSection` take `parts` so pages render only their part.
- **Profile** (`ProfileScreen` in BrinkExtras.kt): centred avatar and name, a Podcasts · Days listened · Saved strip (stats loaded on demand; tapping opens Stats), rows for Stats, Downloads, Files, Liked, Bookmarks and Listening history (open the matching collections), and Refresh now with the last refresh time (`lastRefreshAt`, persisted). Interests and the App section remain; import/export/backup/restore and privacy moved to Settings.
- Test: `BrinkSettingsLayoutTest` (2). Visual review is the user's.

Settings/Profile + Batch 6 final receipt: 803 host tests, 0 failures/errors/skips; lint 0 errors / 185 warnings / 1 hint; debug APK and unsigned release AAB built (`--max-workers=1`, sources unchanged during the run; the performance session paused by agreement). Pixel install not done: the Pixel 7 is still disconnected from adb. Remaining separate projects: Google Cast, Wear OS, Android TV, dedicated Android Automotive build, N34 help/log export, and everything that needs a Brink backend.

Performance follow-up (from the performance session's review of Batch 5/6): share sheet and clip editor read the live playback position once per page instead of every tick (no per-second QR re-encode); Engage publishing deduplicates by a minute-rounded signature, caches "unavailable" for 24 h and runs on IO instead of the persistence writer; listening stats memoise the decoded record and flush every 2 minutes or on stop; the review prompt checks once per process; share and recap cards are JPEG 90 and skip Coil's memory cache. Receipt: 803 host tests, lint 0 errors / 185 warnings, debug APK and release AAB built; Pixel still disconnected, so not installed.

## B7 — remaining on-device parity

- **N34 Help & feedback** (`BrinkHelp.kt`): player Help sheet next to Retry and Settings → Help & feedback. Diagnostics are a text file shared through the FileProvider. It contains version, device, settings, counts and this process's last 400 logcat lines with URLs scrubbed. Feed URLs, titles, notes and history are excluded.
- **L13 app icons**: MainActivity has no launcher filter. Four `activity-alias` entries carry it (Default enabled). `BrinkAppIcons.apply` enables the chosen alias before disabling the others, with DONT_KILL_APP. A test checks that each enum alias exists and that exactly one is enabled by default.
- **L14 widget wallpaper colours**: device-local `widgetDynamicColor` in brink-native, Android 12+, off by default. It tints the root, play button and text with `system_accent1_*`.
- **N29 folder colours**: `BrinkLibrarySettings.folderColors` (folder id → palette index), strictly validated and backed up with library settings. Shown as a dot on the folder chip; chosen in the folder editor for existing folders.
- **L01 move downloads**: `BrinkDownloads.relocate(limit=16)` re-requests saved, DownloadManager-owned rows whose file is outside the target folder. Each request releases the old row, so that episode streams until its new copy completes. Up Next, the current episode and recovered (-2) copies are skipped. Automatic ownership is preserved. The cursor is `management:relocate`.
- **D10 video clips**: `BrinkClipVideo` exports the audio clip first (existing AAC path). It converts the square card once to YUV420 and feeds `getInputImage` frames at 2 fps, redrawing only the progress-bar rows. It then muxes H.264 + the AAC samples into .mp4 and fails clearly on encoders without image input.
- **L15 tablets**: `BrinkLayout`. List destinations, the player and the floating chrome cap at 760/640/640 dp. Home and Library use the full width. Phones are unaffected. Translations are still open (string extraction first).
- Perf follow-ups from the peer session: lint NewApi on `longVersionCode` (now `PackageInfoCompat`), and the transcript sticky header now reads live position only on click.
- Simulator/UI verification not run. Pixel install pending device reconnection.

## B8 — Cast, global episode search and Sonos

- **A05 Cast** (`BrinkCast.kt`): `media3-cast` 1.11.1 plus `DefaultCastOptionsProvider`, declared in manifest meta-data with an R8 keep rule. In `BrinkPlaybackService`, `engine: Player` is `CastPlayer.Builder().setLocalPlayer(localEngine).setRemotePlayer(RemoteCastPlayer with BrinkCastItemConverter)`. If the Cast framework can't load, it falls back to the plain ExoPlayer. ExoPlayer-only calls use `localEngine`: skipSilence, the analytics listener and `BrinkAlwaysPlayFocus`. The converter infers a MIME type and never throws during a transfer. The player top bar uses Media3's Compose `MediaRouteButton` inside an AppCompat `ContextThemeWrapper`, because the activity theme is framework Material. `appcompat` is declared explicitly; it was already on the runtime classpath.
- **D01 episode search**: `BrinkRemoteEpisodes` parses `itunes.apple.com/search?entity=podcastEpisode` (25 rows; no descriptions kept) and drops rows without an HTTPS feed or a guid/audio. Results are cached in a second `BrinkDirectoryCache` and fetched in parallel with show search; a failure there never hides show results. `openRemoteEpisode` goes through `resolveLink`.
- **A09 Sonos (local)**: `BrinkSonos` uses an SSDP M-SEARCH for ZonePlayer, with a multicast lock and `CHANGE_WIFI_MULTICAST_STATE`. It reads the room name, then sends AVTransport SetAVTransportURI with DIDL-Lite, Seek, Play, Pause, Stop and GetPositionInfo. Only private IPv4 literals on port 1400 are contacted, over raw sockets, with a 256 KB response cap. Grouped non-coordinator errors (800/701) map to a readable message. Session state is a separate `StateFlow` (`model.sonos`), not `BrinkState`. Stopping seeks the phone to the speaker's position.
- Not verified on hardware: Cast transfer to a real Chromecast, a picker dialog crash check, Sonos on a real speaker. Simulator/UI verification not run.


## W1 — Wear OS remote and saved episodes (A06, partial)

- New modules: `:wear` (`android/wear`, Wear OS 3+, same applicationId `club.cred.brink`, versionCode 100001) and `:wear:protocol` (`android/wear/protocol`, pure Kotlin wire format shared with the phone). Full design, limits and the manual test list: `docs/ANDROID_WEAR_OS_2026_11_09.md`.
- Phone side is additive: `BrinkWearRemote.kt` (`BrinkWearRemoteService` WearableListenerService on `/brink/wear/v1/`), `BrinkPlayerWidgets.liveSnapshot()`, `BrinkWidgetIntents.intent()`, a manifest service entry, the `brink_phone_remote` capability and `play-services-wearable` 20.0.1. Watch commands go through the existing widget receiver into the single MediaSession; there is no new player, queue authority or remote-caller permission. The phone reads only the session record plus up to 10 lightweight queued previews per watch request.
- Watch: remote screen and read-only Up Next polled only while the app is visible. "Save to watch" downloads the HTTPS enclosure over Wi-Fi/LTE (bounded: 5 episodes, 400 MiB each, 1.2 GiB total, 256 MiB free kept, Range resume, bounded retries). Local Media3 playback requires Bluetooth output. Monochrome Wear M3 chrome.
- Not done, by design: library/subscription handoff, sign-in, and syncing watch progress back to the phone. These need the A01/A02 sync service; snapshot Drive backups must not be used as sync. Also not done: playing a chosen Up Next item on the phone (needs a service-owned command), tiles/complications, copying phone downloads to the watch. CI (`ci-checks.sh`) still runs only `:app`; run the `:wear` tasks locally.
- Rebased onto the Batch 1–8 commit `7a5bbac`. The A06 row in `docs/ANDROID_POCKET_CASTS_FULL_PARITY_GAPS_2026_11_09.md` now matches the row above. The phone bridge reads widget state and sends commands through the widget receiver, so it follows whichever engine the service exposes: local ExoPlayer, or CastPlayer while casting.
- No watch hardware, pairing, Bluetooth audio, emulator or UI verification was run.
- W1 local receipt: `:app` 745 host tests (738 + 7 new), 0 failures/errors/skips; app lint 0 errors / 141 warnings (unchanged). Phone debug APK and unsigned release AAB built. `:wear` 20 host tests and `:wear:protocol` 8, all passing; wear lint 0 errors / 7 warnings (dependency-version and catalog style). Wear debug APK and release AAB built. The first wear lint run failed on a missing Media3 `@OptIn(UnstableApi)` for `setSuppressPlaybackOnUnsuitableOutput`; that was fixed before the passing run. No Pixel install was done in this packet.
- W1 receipt after rebasing onto `7a5bbac`: `:app` 840 host tests (including the 7 `BrinkWearRemoteTest`s), 0 failures/errors/skips; app lint 0 errors / 203 warnings. Phone debug APK and release AAB built. `:wear` 20 tests and `:wear:protocol` 8, all passing; wear lint 0 errors / 7 warnings; wear APK and AAB up to date. No hardware or UI verification.

## A07/A08 — Android Automotive OS and Android TV builds

- New Gradle app modules `:automotive` and `:tv` (same `applicationId`, form-factor versionCodes `10_000_000+`/`20_000_000+` phone). They compile `app/src/main` sources/res/assets verbatim and own their manifests, so car and TV run the same `BrinkPlaybackService` MediaLibraryService, `BrinkAutoBrowseRepository` browse tree, persistence, downloads and `BrinkViewModel`. No phone source files were edited. Each mirrors the MPL exact-source bundling task. Design, Google car app quality check and known gaps: `docs/ANDROID_TV_AUTOMOTIVE_2026_11_09.md`.
- Automotive: automotive feature required, `com.android.automotive` → `automotive_app_desc` (media), `appCategory=audio`, no launcher activity, parked-only `APPLICATION_PREFERENCES` settings (add/follow podcasts via search/Discover, unfollow/refresh, skip intervals, speed, trim, boost, mobile-data downloads, read-only licences). No account; browse works from first start. Known gaps: no in-browse empty-library hint on a fresh car (needs a service/callback session-error resolution intent; deferred because the uncommitted Batch 1–6 work edits those files), and show-update notifications are only blocked on API 33+ (no POST_NOTIFICATIONS).
- TV: leanback required, touchscreen not required, 320×180 monochrome banner, `LEANBACK_LAUNCHER` `BrinkTvActivity` with Compose for TV (`androidx.tv:tv-material:1.1.0`): Home/library, Search/Discover, artwork-coloured Show with paged episodes, Episode with on-demand notes (focusable paragraphs), Now playing with D-pad seek bar. Private `activity-alias` `club.cred.brink.MainActivity` → TV activity, so shared session/notification/shortcut PendingIntents land in the TV UI.
- Built on `18ecaf5` before Batch 1–6 was committed (user said start without it). After merging, re-check new phone manifest components and `BrinkApplication.onCreate` additions for car/TV, and rerun the form-factor builds. Hand-over note in the shared side-session notes folder includes the replacement A07/A08 rows for `docs/ANDROID_POCKET_CASTS_FULL_PARITY_GAPS_2026_11_09.md`, which does not exist on this branch.
- Receipt (`android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease :automotive:assembleDebug :automotive:bundleRelease :tv:assembleDebug :tv:bundleRelease --max-workers=1`, Studio JBR): BUILD SUCCESSFUL. 741 host tests, 0 failures/errors/skips (738 + 3 new `BrinkFormFactorManifestTest`). Phone lint 0 errors/141 warnings/1 hint (unchanged). `:automotive:lintDebug` 0 errors/137 warnings, `:tv:lintDebug` 0 errors/138 warnings; new-file warnings are only exported service/provider (same as phone), Gradle/TOML style and TV landscape orientation. Phone debug APK + release AAB, `automotive-debug.apk` / `automotive-release.aab`, `tv-debug.apk` / `tv-release.aab` built (release AABs unsigned, as for the phone). `aapt2 dump badging` confirms automotive feature/no launcher and TV leanback-launchable activity with banner.
- No simulator, emulator, TV, car, voice or low-end-device acceptance was run; the user tests on real devices.

### A07/A08 rebased onto 7a5bbac (Batches 1–8)

- Rebase conflict: only this handoff (both sides appended sections; both kept). No source conflicts: the modules add files only.
- Reconciled with the merged phone code: both module scripts mirror `:app`'s new dependencies (Credential Manager/googleid, ZXing, Play review, Engage, media3-cast, appcompat), `BuildConfig.GOOGLE_WEB_CLIENT_ID` and R8 release (`isMinifyEnabled`/`isShrinkResources`, shared `proguard-rules.pro`); both manifests declare the new non-exported episode/bookmark notification action receivers. Car settings passes the new `playbackPosition` state to `BrinkTheme`; TV Now playing reads `model.playbackPosition`; TV handles the new L04 `streamWarning` (Stream/Download/Cancel screen) instead of silently not playing on metered networks, and show-page plays pass `BrinkAutoPlaySource.Show` so P05 autoplay continues through the show. Licence screens list ZXing.
- Deliberately absent on car/TV: Cast options meta-data (`BrinkCast` falls back to the local player, so neither device is a Cast sender), `.shares` FileProvider, launcher icon aliases, Engage receiver, Tasker, `brink://episode` VIEW filter, Sonos multicast permission, `POST_NOTIFICATIONS`. Per-module `lint.xml` ignores `NotificationPermission` only for shared `BrinkEpisodeNotificationActions.kt` (notifications are dropped on API 33+, never crash; car quality IN-1).
- Receipt: `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease` plus `assembleDebug`/`bundleRelease`/`lintDebug` for `:automotive` and `:tv` (`--max-workers=1`, Studio JBR). 836 host tests, 0 failures/errors/skips. Lint: app 0 errors/203 warnings/1 hint; automotive 0 errors/202 warnings/1 hint; tv 0 errors/205 warnings/1 hint (new-file warnings remain exported service/provider, Gradle/TOML style, TV landscape). Debug APKs and R8 release AABs built for all three; `aapt2` confirms automotive feature with no launcher, TV leanback launcher with banner. The module lint first failed on the NotificationPermission error above, then passed after the scoped lint.xml; other tasks in that run succeeded unchanged.
- No simulator/emulator/TV/car/voice/low-end acceptance.


## 10 November — Home releases and bookmark continuation

- User explicitly requested new-release-only top cards, an optimized one-card state, colour fading with the slide and continued all-feature Pocket Casts integration.
- `BrinkInboxPolicy.carousel`: newest episode per followed show, last 7 days only, max 8, deterministic date/ID order. Exclude future/unknown dates and started/played/archived latest releases; do not replace those with a show's older episodes. Home ages the window once per minute.
- `BrinkInboxHome`: single-card branch is static/centered and constructs no carousel, drag observation, haptic loop or compression blur. Multiple cards keep native Material hero motion. `BrinkHomeBackdropState` observes live card expansion in drawing and blends artwork colours rather than animating after the current-item threshold. Neutral/unloaded art fades to the monochrome canvas; vertical scroll and status contrast share the blend.
- `BrinkBookmarkQueries` + `BrinkViewModel.bookmarkPage`: cancellable IO scans of saved bookmark IDs and durable lightweight previews, 40 retained result entries plus a 32-preview read cache and sort-key-only paging cursors. Rich episode bodies are rejected, and restore/catalogue generation changes fail the read. Global orphans retain editable notes/excerpts; show queries never assign an orphan to a guessed show.
- Show pages expose Bookmarks beside episode filters. A new additive, strictly validated `bookmarkSortShow` library setting is backed up. Global/show lists now search and edit transcript excerpts. Share actions in lists/player use the bookmark's saved timestamp and passage; private notes are omitted, local/non-HTTPS/credentialed URL sources cannot share. Distinct player-versus-episode page entry/sort contexts remain open, as do sync/generated titles/fingerprint correction. Do not describe full parity as complete.
- Final receipt (Studio JBR): `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease :automotive:compileDebugKotlin :tv:compileDebugKotlin --max-workers=1` passed. **863 host tests, 0 failures/errors/skips**. App lint **0 errors, 199 warnings, 1 hint**. Debug APK + unsigned release AAB built; Automotive/TV shared-source debug compilation passed. Full companion packaging/lint was not rerun.
- No simulator, emulator, UI suite, screenshots, installation/launch or physical low-end-device validation. Manual checks and implementation details: `docs/ANDROID_HOME_BOOKMARKS_2026_11_10.md`.
- Pre-existing uncommitted Google account/onboarding/Drive/build/README changes were preserved; they are not part of this packet.


## 10 November — backend-free continuation across feature groups

See [the implementation receipt](docs/ANDROID_ON_DEVICE_PARITY_2026_11_10.md) for the current scope and validation. Added four independent bookmark contexts, publisher network/MIME metadata, three clip formats, background local-file cleanup, missing local preferences and daily reminders, OPML list sharing/receiving and all accepted-feed imports with durable per-subscription checkpoints, partial language resources/per-app locale selection, more Tasker actions, Automotive setup, and watch effects/sleep/Tile/complication/paired browsing/explicit handoff. Earlier statements that Wear Up Next is read-only or that language extraction has not started are superseded. Automatic paired-watch progress/library sync, private download transfer, full translation coverage and manual device acceptance remain open; backend/partner features are still separate.

Final continuation receipt: **916 passing host tests** (881 phone, 24 watch, 11 protocol); all four target lint tasks passed with zero errors; phone/watch debug APK and release AAB plus Automotive/TV debug APK builds passed. Exact MPL source delivery verified inside phone APK/AAB and Automotive/TV APKs. Simulator/UI and physical low-end device checks were not run.

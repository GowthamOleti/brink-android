# Android UI and listening integration — 8 November 2026

Brink keeps its native Compose application, durable library and Media3 service. Pocket Casts Android supplies adapted UI, queue gesture policy, note timestamp linking, download/bookmark policy and audio processing. This is an integration into Brink, not a claim that Pocket Casts' account, sync or complete product architecture has been imported.

## User-facing changes

| Before | After |
| --- | --- |
| Fixed-width Home rail with episode actions | Native Material hero carousel: larger responsive card that wraps its content, with complete square cover inset equally by 16dp on its top/left/right and 16dp below the action group, episode title, episode description and connected Play/Queue/Download group aligned with the artwork’s 16dp side insets; compressed side cards progressively blur on devices with sufficient memory |
| Inconsistent Home sections | Carousel, Continue listening and complete day-grouped Inbox, with 32dp major-section spacing |
| Separate Search landing and input steps | Toolbar Search opens the native full-screen input immediately; query results use off-main indexed ranking |
| Previous artwork/palette could linger during navigation | Identity-keyed Coil requests and palette state, bounded successful-colour cache, neutral loading state and asynchronous sized fallback decoding |
| Raster placeholders synchronously decoded 1400–3000px covers | Coil decodes and downsamples both bundled and remote artwork off main; bundled art is density-independent |
| Opaque top viewport reservation | Page content draws and scrolls behind transparent system bars and a translucent toolbar scrim; initial list insets protect controls |
| Content obscured by bottom controls, especially the Library grid | The viewport extends behind the floating navbar and mini-player. Lists and the Library grid add their measured combined height, including system navigation, only to trailing scroll-content padding; the last items can scroll fully above the controls. The inset reads Scaffold’s live measurement and grows/shrinks when the mini-player appears/disappears; Library grid and list layouts both consume that same value without caching it. Home, Up Next, show lists, collections, downloads, bookmarks, playlists, profile, settings and backup use the same source. Bookmark row spacing stays independent of that trailing inset |
| Show titles inherited app text colour during palette loading | Each show page applies its own matching background and foreground in a Surface; Scaffold content colour follows the same palette |
| Bottom navigation and mini-player had different shapes | Both use native floating toolbar containers with matching width and corner radius; mini-player height is bounded at 72dp |
| Separate player buttons near the bottom | Expressive native button group, raised from the bottom, with fixed transport positions and one scrolling action-chip row separated from the seek bar |
| Play/More and other adjacent actions were unrelated controls | Shared native expressive groups, including show header, episode rows and episode-detail toolbar |
| Queue used separate up/down rows | Native Material list with long-press reordering, bounded auto-scroll, local drag previews and a single timeline move on drop; accessible move actions remain |
| Plain episode descriptions | Native rich HTML notes, lists/formatting/links and validated timestamp seeking; parsing runs off main |
| Generic downloads/bookmarks collections | Dedicated filtered download states with retry/cancel/remove; searchable/sortable bookmarks with exact-position playback and note editing |

The global interface is monochrome, with bundled Google Sans Flex throughout (variable optical size per type tier; emphasized styles fully rounded). Show pages retain the full dominant artwork colour. Carousel cards use a lightly toned artwork pastel with a subtle stroke; player surfaces use a softer, moderately saturated version. The play control uses a deeper accent while secondary controls stay light and soft, with subtle outlines and automatically contrasting black/white icons and independent readable progress strokes. No fixed mint loading tint is used. The show-page background image is removed. Show/player cover shadows use Material elevation levels. The Android adaptive logo uses the actual six SVG bars and orange gradient from the iOS `AppIcon.icon` source. News, the greeting and the empty-queue Home banner are removed.

## Source and licensing

Upstream: https://github.com/Automattic/pocket-casts-android/tree/154161cf16c31208406043d6fcf6c0188cb13bc8

`android/pocketcasts-ui-source-manifest.json` records original paths, revision, SHA-256 hashes and adapted file scope. All MPL adaptations live in `android/app/src/main/java/club/cred/brink/thirdparty/`. The build bundles every exact compiled adaptation into APK/AAB assets; Settings → Open source licenses discovers and exports these files, notices and the complete MPL 2.0 text. Root LICENSE identifies the exception to Brink's MIT code.

Google Sans Flex (variable: wght, opsz, wdth, ROND, slnt) comes from the official Google Fonts repository and has its own OFL/trademark notices and `android/google-sans-source-manifest.json`. Compose Material 3 is pinned to `1.5.0-rc01`; carousel, progress, search, lists, button groups, floating toolbars, sheets and motion use native APIs.

## Loading and performance contracts

- Cached show episodes remain visible during refresh. Empty states wait until a request finishes; valid empty responses receive the same short freshness window as populated feeds.
- Automatic show loading waits 250ms for navigation to settle, deduplicates active work, reuses successful results for two minutes and cancels on departure. Cancellation disconnects the publisher connection. Explicit refresh bypasses freshness.
- Show lists present 40-episode windows and reveal more near the end, with an accessible manual Load more action. This pages the saved feed library; it does not invent publisher archive endpoints.
- Search uses a bounded three-minute transient directory cache, latest-request publication gates, Latin accent folding with Indic marks preserved and stable provider relevance. Prefix queries do not rewrite the durable catalog. A selected show is promoted separately.
- Publisher feeds parse directly from a byte-limited HTTP stream through SAX, with bounded text capture and indexed identity matching; no full feed String or DOM is built. Catalog parsing/encoding, search indexing, HTML notes and image work run off main. Playback episode lookup uses an index rather than a full-library scan every 500ms.
- A single process-wide writer orders accepted UI changes and service checkpoints. Main captures player state; storage, JSON and atomic completion/queue advancement run on the worker. Restore epochs reject old queued writes without dropping actions during ordinary feed refreshes. Export/Drive snapshots queue behind accepted mutations.
- Preference readers see committed immutable snapshots while a catalog transaction is active. Pending values, including newly opened preference families, remain private until commit; rollback restores the committed view.
- Startup playback restore belongs to the service. Startup and explicit recovery plans carry revision/timeline ownership checks. Final service writes remain queued through shutdown.
- One shared Coil loader caps decoded artwork at the smaller of 1/16 of the normal heap and 8MiB on constrained devices (24MiB otherwise); its disk cache is bounded at 32/64MiB. Android low-RAM classification or a heap class at or below 128MiB disables decorative carousel blur, player glow, morphing loaders and continuous wave motion; the seek track remains wavy and features remain available. Sized decoding stays off main, and no `largeHeap` flag is used. Transient page state is retained for a bounded set of recent destinations. No automatic user-data pruning was added.

The catalog uses individual full episode records, lightweight preview records, small show headers and 128-ID pages. Legacy JSON migrates through a chunked SQLite Reader, one episode at a time, in a transaction; the original legacy inputs remain available for recovery. Lists retain previews (500-character descriptions, no rich notes or chapter arrays), and selected episode details hydrate on demand. Summary saves preserve rich records. Recovery snapshots copy rows inside SQLite rather than creating a Java catalog string. Backup export/import and Drive transfers use files, streaming JSON and a separate validation database. Size/record limits reject safely before restore; they never silently prune the saved library.

## Audio behaviour

The renderer installs the adapted Pocket Casts Low silence processor and Sonic chain, including skipped-frame accounting and source-time conversion. The existing boolean maps to Low/Off. The additional bounded iOS-derived quiet-speech threshold is conservative; processing does not access storage or allocate per-sample analysis objects.

Voice boost uses a session-bound 10dB LoudnessEnhancer with a clamped Equalizer fallback and explicit handle cleanup. Android's effects are not the same DSP graph as iOS' Audio Units. Native sound quality and device effect support require listening on the phone.

## Validation and manual acceptance

The coordinated verification command is:

```sh
JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home' android/gradlew -p android \
  :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease --console=plain
```

Host tests cover storage/rollback/concurrent readers, ordered writer/restore admission, queue moves, request cancellation and caching, search normalization/ranking, feed notes/paging, download ownership/statuses, bookmark times and PCM conservation/quiet speech/seek/EOF/effect cleanup. APK/AAB source, license and font bytes are checked against the current files.

No iOS simulator, XCUITest or automated UI suite is run. Visual spacing, long-press drag gestures, status-bar readability, rapid show navigation and native audio quality remain manual phone acceptance. Build/test results do not establish a frame-time benchmark or Google Drive account authorization.

## Internal Material catalog

Run `node android/design-catalog/verify.mjs` to check the 101 studies, eight families, 42 demo types and bundled font/license. Serve `android/design-catalog/dist` locally; its README contains the command. The studies have stable IDs, filters, light/dark palettes and API references. Browser studies are illustrative; Compose is authoritative for native layout, gestures, physics and haptics.


## Final player and state pass

The seek track and mini-player use native wavy progress. Controls use the same pastel artwork family as the background rather than an unrelated secondary swatch; contrast policy tests cover both control fills and foreground ink. The player header shows the podcast name, with a separate show cover only when its normalized artwork identity differs from the episode cover. Back/share use native circular buttons. The large artwork has a GPU glow and Material shadow.

The current chapter title replaces the episode-title slot when publisher chapters exist, with a regular circular elapsed-progress ring around the next arrow; the previous arrow has no progress ring. Chapter names use black/white foreground ink, and chapter artwork is supported in both the player and sheet. Chapters opens a native bottom sheet. Transcript is an inline replacement for the artwork/title area, with paragraph prose, publisher-timed active text at 100% opacity, other text at 30%, no highlight box, top/bottom fades, tap-to-seek, follow-playback and manual-scroll handling. No word-level timing is invented when the publisher supplies only cue timestamps.

Search/show/playback failures have inline retry states; cancellations and stale requests cannot publish errors. Explicit bookmark/note timestamps take precedence over completed-episode replay defaults. A Media3 source resolver chooses the latest owned, readable downloaded copy when an existing queue item opens, retaining byte ranges and media identity. Already-open streams are not replaced mid-read.

The updated coordinated checks are recorded below after the final build. The physical Pixel migration produced 33 show records and 8,089 full/preview episode pairs, retained every original episode ID, and passed SQLite integrity checking. A startup main-thread wait in download ownership initialization was found on-device and moved to IO before loaded state is published. All eight MPL adaptation sources, notices/licenses and Google Sans bytes were verified in both packages. The local catalog verifier passed its 101-study inventory. No simulator or automated UI suite was run; phone installation/launch is separate from manual visual/audio acceptance.

## Entry-level Android acceptance

Low-memory phones are a release requirement, recorded in root `AGENTS.md`. Host tests check small-heap image budgets, large legacy migration, streamed backup limits and rollback. Pixel checks do not establish entry-level-device performance. Before release, manually validate a physical Android low-RAM device with a 64–128MiB app heap: cold migration/start, repeated show opening/closing, long list scrolling, playback alongside a feed refresh, background resume, and backup failure/recovery. Record peak Java heap, stalls and fatal logs with a large library; do not claim this device matrix has passed until it is measured.

## Pastel surfaces and scroll-responsive chrome

Home uses the iOS HSB-conditioned top-edge gradient, fading into the canvas and extending behind transparent status-bar chrome. A lighter pastel wash serves light mode. Existing hero palette samples drive it; scrolling only moves the gradient layer, and status-icon changes publish only contrast-threshold transitions. Palette and prefix-height caches are bounded.

The bottom controls collapse after deliberate vertical user scrolling and expand on upward scrolling, navigation changes, compact navigation taps, keyboard navigation or touch exploration. Compact playback retains artwork, episode title, play/pause and forward controls. Expanded playback retains progress and queue. Artwork circles are concentric with each capsule. Material spatial/effects springs drive placement and opacity; the outer control height changes only at transition boundaries, keeping live bottom scroll padding correct without rebuilding whole pages every animation frame.

Haze 2.1.0 supplies source-backed GPU backdrop blur for small floating capsules. The experimental full-SDK-37.2 native backend is not enabled. Only page content is a blur source; buttons remain sharp. There is no shared full-screen blur buffer. Android versions below 31, constrained devices, power saver, disabled system blur, memory pressure and other-window dialogs use opaque Material surfaces. The source is unregistered when blur is disabled. Apache license and provenance notices are bundled and visible in Open source licenses.

These changes require manual phone acceptance for scroll direction changes, rapid interrupted collapse/expand, last-row clearance in Library grid/list layouts, large fonts, TalkBack, landscape, Home status-bar readability, and blur fallbacks. No simulator or automated UI suite is run.

## Show controls and final list pass

Follow transitions to a connected tick/notifications/settings/priority group. Show settings persist independently and are included in validated backups: custom speed, trim silence, voice boost, skip intervals, intro/outro skipping, resume rewind, episode ordering and played visibility. Priority favours the show in the Home carousel. MediaSession/Bluetooth skip actions use the same intervals as on-screen controls. Restore completion refreshes the service's cached show overrides.

Episode alerts require Android permission and a followed, opted-in show. An hourly WorkManager task selects at most four feeds serially, uses conditional HTTP validators, baselines existing history, and persists bounded release deduplication before posting. Android may defer work. Large timestamp ties are saturated to avoid repeated alerts with a bounded ledger. Alert execution is subject to manual background/permission acceptance; host tests cover release selection and metadata preservation.

Show descriptions open a native bottom sheet. Episode play/more controls are connected and vertically centred; list dividers are lighter. Up Next uses native rows with long-press reordering and discreet overflow actions; accessibility moves remain. Top refresh controls are removed, and Profile/Settings share a frosted connected group. Expanded and compact mini-player controls are connected, retain 48dp targets and have trailing padding.

Final integrated verification: **260 host tests passed; lint zero errors (69 warnings); debug APK and unsigned release AAB succeeded**. All bundled adaptation source, license and font bytes matched the compiled packages. The final APK was installed with data retained and launched on the physical Pixel 7. Startup log inspection reported no fatal, OOM or ANR messages in the observed launch. No simulator or automated UI suite was run; visual, gesture, native audio, background-alert and physical low-end-device acceptance remain manual.

Carousel refinement: lighter artwork-family pastel cards with a 1dp subtle outline. Secondary player controls use a lighter tonal fill and native filled shapes; the primary play/pause accent stays distinct. Profile and Settings use individually frosted connected segments with a visible gap, rather than a shared pill background.

Palette follow-up: neutral typography no longer suppresses a meaningful artwork hue. Successful visible-image loads notify only mounted consumers of that artwork, letting a previously failed palette request retry from Coil; cached valid palettes avoid redundant sampling. Truly monochrome covers remain neutral, and full dominant show backgrounds retain their original sampled source. Regression checks cover hue selection and keyed retry delivery. Latest integrated checks: 263 host tests passed; build and lint passed; updated APK installed on Pixel. Visual checks remain manual.


Current refinement: unfollowed show actions use a connected tonal play-icon/Follow group; following removes Play latest and reveals the four show controls. Only carousel cards retain added decorative outlines. Primary playback/progress use the saturated artwork hue; secondary actions remain light pastels. Progress has real timestamp-based chapter breaks with cached, pixel-thinned drawing. Compact transport has 8dp vertical padding without reducing 48dp touch targets; chrome reservation follows its new height. Blur is reconsidered on foreground resume after memory pressure, while constrained-device, power and system gates remain in force. Integrated verification: 266 host tests passed, lint zero errors/69 warnings, debug APK and release AAB built; exact adapted source assets matched both packages. Visual acceptance remains manual.


Offline reliability integration adds three MPL-covered adaptations: cached media-length validation, load-error classification/backoff and automatic candidate selection. Media3 provides the bounded read-through cache; Android DownloadManager retains durable transfer ownership. Full scope, low-end limits and manual acceptance: [Android offline reliability](ANDROID_OFFLINE_RELIABILITY_2026_11_09.md). This integrates selected engineering code, not the Pocket Casts account/server/download stack.


Collection integration adds MPL-covered folder membership/order, smart-rule predicates and ordered bulk-selection policies. Queries retain bounded previews off-main; collections persist separately from episode bodies and participate in validated backup/recovery. See [Android collections and bulk actions](ANDROID_COLLECTIONS_AND_BULK_2026_11_09.md).

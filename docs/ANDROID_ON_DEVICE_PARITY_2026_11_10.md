# Backend-free Pocket Casts implementation — 10 November 2026

This receipt extends the existing parity work across several feature groups. Reference: Automattic/pocket-casts-android revision `154161cf16c31208406043d6fcf6c0188cb13bc8`, including the complete `Settings.kt` setting inventory and Wear player/library screens. Source presence alone does not establish production rollout of experimental features.

## Implemented

| Area | Result |
|---|---|
| Home | The top carousel contains only the latest new release per followed show within seven days, excluding started, completed and archived releases. Consuming the latest release does not promote older backlog. A single card uses a static layout. The backdrop blends artwork colours with native carousel expansion throughout a slide. See the separate Home/bookmarks receipt. |
| Bookmarks | Independent player, episode, show and Library sorts, with migration from the previous combined episode/player setting. Episode details now opens its own bookmark browser. Show bookmark search uses bounded durable preview pages. |
| Publisher metadata | RSS/Atom/MediaRSS enclosure MIME types persist through full records, previews and backup; declared type overrides file-extension guesses in playback, Cast and playlist filtering. `podcast:publisher` network references with feed URLs open from the show page. |
| Clips | Square 720×720, story 720×1280 and landscape 1280×720 card/video exports. Render directly at the selected dimensions; PCM buffering is bounded during audio export. |
| Imported audio | Optional automatic Up Next insertion. Opt-in played-file cleanup now runs in background retention maintenance, 32 previews at a time, protecting current/queued/bookmarked episodes, private-file ownership and symlink boundaries. Unrelated rich records are preserved. |
| Library/settings | Hide played podcasts; detailed-stat recording switch that preserves playback history and saved stats; separate car played-episode visibility. All are additive portable settings with strict backup decoding. |
| Notifications | Optional silent refresh progress, opt-in daily local listening reminder with time chooser, timezone/clock reconciliation, notification permission checks and Automotive notification gating on every supported API. WorkManager delivery is approximate. No recommendation service is implied. |
| Portable lists | Select and share up to 100 shows or a folder as an OPML list through the system sheet. Receive content-URI OPML lists with a preview and explicit import action. No personal progress, bookmarks or account information is included. |
| Large imports | Process all accepted OPML feeds up to the parser's 10,000-feed budget. Commit one subscription before fetching the next; skip existing follows, report progress and failures, support Stop, and preserve completed subscriptions. After process death, reselecting the file retries unfinished/unavailable entries. The import itself is not a persistent background job. |
| Languages | Android per-app locale selection, with a local fallback on older phones; 603 extracted UI strings plus shell labels. Shared translations adapted from the pinned upstream source for 19 locale variants; Brink-specific/dynamic copy still falls back to English. These are partial translations, not complete language parity. |
| Tasker | Added next episode, mark played, like/unlike, cycle speed, bookmark and end playback to the existing transport/sleep actions. Uses the single service, own-UID episode commands, restore fences, bounded controller connections and timeout cleanup. |
| Automotive | Empty-library setup error with a parked Settings resolution; played-episode visibility preference; shared ordinary notification gating. Car acceptance still requires a real host/device. |
| Watch playback | Persisted speed, finer 0.1× adjustment, silence trimming, optional platform volume boost, volume controls, service-owned minute/end-of-episode sleep timer, played/unplayed controls, and correct replay completion reset. Hardware audio effects are best-effort. |
| Watch handoff | Save the current phone episode at its observed position. Explicit Continue on phone sends a strict saved ID and bounded position, pauses local watch playback and reuses service-owned phone playback. No arbitrary URI or silent progress merge is accepted. |
| Watch Up Next | Explicit Play on phone validates the expected current episode and actual pending queue before dispatch. Capability negotiation hides actions on older phone builds; stale requests fail without retargeting. |
| Watch library | Paired-phone browsing of podcasts, folders, manual/smart playlists, liked episodes, downloads, history and files. Reuses the bounded local browse tree, returns four rows per page, and preserves continuation access beyond the first window. Save publisher-HTTPS episodes directly to the existing offline watch library. No artwork or rich descriptions cross the Data Layer. |
| Watch surfaces | Native saved-episode Tile and short/long-text complication. Both open the watch library without autoplay, network requests, bitmaps or continuous polling. First index reads run off main. |

## Data and performance boundaries

- Shared settings remain strict additive version-1 records. Existing backups and separate bookmark orders migrate without a whole-library rewrite.
- Phone/watch messages remain versioned, payload-bounded and same-package/same-signature authenticated by the Wear Data Layer. Existing v1 transport frames are unchanged; new browse/handoff frames have separate kinds and paths.
- Watch browser pages carry four small rows, one outstanding request and correlation identity. Late responses cannot replace a newer request. Saved watch storage remains capped at five episodes with its existing byte/free-space limits.
- The watch browse tree reads at most 128 lightweight episode previews per source window. Smart filters sort within that window, with explicit continuation; this is not a globally materialized watch library.
- Oversized canonical IDs are excluded from new actionable watch rows rather than silently targeting a truncated prefix. The phone retains access to them.
- No `largeHeap`, simulator, UI automation or app installation is used for this work. Physical low-memory-device memory/scrolling, media codecs, actual Wear output/effects, Cast, notifications, Automotive and TV interaction remain manual validation.

## Source and licensing

`android/localization-source-manifest.json` records the pinned upstream language resources and hashes. Exact adapted MPL XML sources are included with the existing source bundle in phone, Automotive and TV packages and exposed in Open source licences. New Brink copy uses the existing English fallback. The translated resources carry MPL notices; the code does not import Pocket Casts account credentials or hosted/private services.

## Verification

Host tests passed: **881 phone, 24 watch, 11 protocol (916 total), zero failures/errors/skips**. These cover MIME parsing and preview round trips, publisher references, strict settings/defaults/migration, DST reminder scheduling, cleanup paging/ownership/protection, OPML escaping, clip geometry, handoff arguments, saved watch progress/replay, stale queued actions, bounded/correlated browse frames traversal of all 140 episodes across browse continuations, locale/shortcut fallback, empty-feed visibility and the pre-Android-13 Automotive notification gate.

Final integrated run passed in **5m 54s**. Debug APKs built for phone, watch, Automotive and TV; unsigned release AABs built for phone and watch. Lint: **zero errors** in all four targets; phone 208 warnings/one hint, watch 16 warnings, Automotive 213 warnings/one hint, TV 216 warnings/one hint. Warnings are tracked separately from acceptance; no lint baseline was added. The ordinary-notification checks retain the Automotive runtime exclusion, tested on Android 9; their narrowly scoped annotations explain why that target omits the phone permission.

All **39** adapted Kotlin and translated XML source files were verified byte-for-byte in the phone APK/AAB and Automotive/TV APKs. `git diff --check` passed. No simulator/UI tests, installation, screenshots or physical low-memory-device validation ran. Reproduce with Java from Android Studio's bundled JBR and `--max-workers=1`:

```text
:app:testDebugUnitTest :wear:testDebugUnitTest :wear:protocol:test
:app:lintDebug :app:assembleDebug :app:bundleRelease
:wear:lintDebug :wear:assembleDebug :wear:bundleRelease
:automotive:lintDebug :automotive:assembleDebug
:tv:lintDebug :tv:assembleDebug
```

## Explicit remaining scope

Backend/partner dependencies remain for Pocket Casts-compatible accounts and cloud synchronization, ratings, hosted/editorial lists, staff picks, generated content, cloud files and official Sonos partner integration. Public directory search, portable OPML lists, local reminders, publisher network references and LAN Sonos remain available without those services.

Automatic paired sync for the five saved watch episodes and private phone-download transfer are now implemented; see [the paired-watch receipt](ANDROID_PAIRED_WATCH_2026_11_10.md) for conflict handling, persistence and transfer limits. The full phone subscription/playlist library is browsed through paged requests rather than replicated. Complete translations and manual form-factor acceptance remain open. This receipt does not claim literal all-feature or device acceptance parity.

The paired-device follow-on supersedes the earlier test total: **948 passing host tests**
(894 phone, 36 watch, 18 protocol), zero failures/errors/skips. All four debug lint tasks
have zero errors; all four debug APKs and unsigned phone/Wear release AABs build. Exact
MPL source packaging and matching phone/watch debug certificates were verified.

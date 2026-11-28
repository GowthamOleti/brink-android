# Brink for Android

Native Jetpack Compose app using the official Material 3 Expressive theme and components, with system-aware haptics. Open this directory in Android Studio.

## Implemented

- Onboarding with a local profile and interests.
- iOS-aligned main destinations: Home, Up Next, Library, and Search. Profile and Settings are available from the toolbar.
- Live podcast directory search and charts, RSS/Atom subscriptions, feed refresh, and cached catalog fallback.
- Show pages with remote artwork, follow controls, episode lists, and filters.
- Media3 background playback and system media controls, audio focus, headphone disconnect handling, persistent mini player, full player, seek, skip, speed, silence trimming, voice boost, and service-owned sleep timer.
- Android-managed downloads that continue outside the app, retry/cancel/removal, progress states, and local playback after completion.
- Up Next with play-next, add-later, removal, and reordering.
- Device-local follows, likes, played state, timestamp bookmarks with notes, editable playlists with ordering and playback, listening history, statistics, and resume positions.
- Publisher transcripts (JSON, VTT, SRT, plain text), transcript search and seeking, inline and external JSON chapters.
- Import subscriptions from OPML and audio from Android's file picker.
- Portable library backup/restore with format, type, reference, and URL validation before changes. Backups include catalog, subscriptions, likes, playlists, queue, bookmarks, progress, profile, saved news, and preferences. Downloaded and imported audio files are separate and are not embedded in the backup.
- Google Drive authorization, backup discovery, manual backup/restore, optional daily WorkManager backups, Wi-Fi-only scheduling, last-success/error status, and account disconnection. Restore is also available from the welcome screen.
- System dark mode, monochrome surfaces with artwork-derived show, carousel and player colours, haptic preference, playback preferences, and mobile-data download preference.

All app controls are native Material 3 components. No WebView wrapper is used.

## Network and platform boundaries

Podcast metadata/audio/transcripts are supplied by publishers; availability varies by show. A transcript or chapter panel reports when the publisher provides none. The bundled 36 episodes provide a starter/offline metadata catalog; live search and refreshed feeds enrich that same durable catalog.

Google Drive replaces iCloud for Android recovery snapshots. Library storage remains local so listening and browsing saved data work offline. Drive is a backup store, not a shared podcast-content backend or a live cross-device sync database. The existing Brink Worker still accepts Apple identity tokens; Google Drive authorization does not authenticate against it. Google Play billing, push delivery registration, AI-generated transcripts/summaries, and platform-specific iOS features remain separate work. Complete iOS feature parity and production readiness are not yet verified.

## Google Drive setup

The implementation uses Google's AuthorizationClient and Drive REST v3. It requests only `https://www.googleapis.com/auth/drive.appdata`, stores snapshots in the hidden `appDataFolder`, and identifies the selected account using `about.get`. OAuth access tokens stay in memory; only the selected email, scheduling preferences, and backup status are stored locally. These account settings are excluded from Android system backup and device transfer, so another phone must explicitly reconnect. No Firebase project, service-account key, client secret, or server refresh-token store is needed for this client-side flow.

Before testing account access:

1. Select the Google Cloud project that will own Brink's Android OAuth configuration, and enable the Google Drive API.
2. Configure OAuth branding, audience/test users, support contact, homepage, privacy policy, and requested app-data scope.
3. Register an **Android OAuth client** with package **`club.cred.brink`** and this machine's debug certificate SHA-1: **`30:FB:3E:44:91:4B:D4:C7:5E:BD:A0:6D:51:78:D2:16:AA:8B:99:F4`**. Confirm the current certificate with `./gradlew :app:signingReport` on other development machines.
4. Register the production Play App Signing SHA-1 before distributing a Play build. Release signing accepts an externally supplied upload keystore; see the production setup guide. No production key is configured on this machine. Keep Android clients for the same app in the intended Google Cloud project so users can recover their app data across builds.
5. Complete required consent/publication review for the chosen distribution audience. Brink’s testing profile and debug Android client are now configured in project `future-mystery-447509-g1`, with Drive enabled. See [current Google production setup](../docs/ANDROID_GOOGLE_PRODUCTION_SETUP.md) for the public client identifiers, signing configuration and remaining release blockers.

### Brink+ and iPhone library migration

During onboarding, choose **Sign in with Apple** to check Brink+ with the Apple
Account you use to sign in to Brink on iPhone. If access has yet to be linked,
open **Profile → Use Brink+ on Android** on iPhone, then check access on Android.
The same account controls are available in Android Profile → Account.

To bring over a library, export it from **Library Backup** in Brink on iPhone.
Choose **Import iPhone backup** during Android onboarding or in Library Backup,
select the `.brinkbackup` file, and confirm the preview. The import adds followed
shows, likes, Up Next, folders, manual playlists, bookmarks, played history and
resume positions, and fills unset playback speed and skip preferences. Existing
Android episode IDs and saved progress are preserved. Downloads can be fetched
again. Smart playlist rules, platform-specific settings, and imported audio
files require separate setup. OPML is still available for subscriptions alone.

### Sign in with Google

Sign-in is the first onboarding page and is optional. It is also on Profile and Library Backup. Brink has no backend, so sign-in uses the same on-device `AuthorizationClient` as Drive. It requests `openid email profile` with Google's account chooser. Then it reads the name, email and avatar from Google's userinfo endpoint. The access token is discarded. Only the profile is kept, on this phone and excluded from Android system backup. Drive consent is asked for separately, for the signed-in account, when backup is connected. Signing in with a different account than the connected Drive account is refused. Signing out forgets the account, stops automatic backups and revokes Brink's Google grant. The local library and Drive snapshots are kept.

This needs no Web client ID, ID token or server, only the Android OAuth client described below. Until that client is registered for the build's package and signing SHA-1, Google returns `DEVELOPER_ERROR`. The app shows that as a setup message.

See [Google authorization setup](https://developer.android.com/identity/authorization), [private app storage](https://developers.google.com/workspace/drive/api/guides/appdata), and [Drive account lookup scopes](https://developers.google.com/workspace/drive/api/reference/rest/v3/about/get).

### Backup and restore behavior

Connecting discovers existing recovery points and never automatically uploads the starter library. Back up now creates an immutable JSON snapshot, verifies Drive's size and MD5 transfer checksum, and then attempts to retain the latest three snapshots. Cleanup failures retain extra recovery points. Downloads also verify size/checksum, enforce a 20 MB limit, and validate the complete library document before restoration writes. MD5 detects transfer corruption; it is not an authenticity signature. This is ordinary private Google Drive storage, with no app-managed end-to-end encryption.

Backups contain publisher catalog metadata, subscriptions, likes, queue ordering, playlists, timestamp bookmarks and notes, history/resume positions, listening totals, profile/interests, saved news, appearance/haptics, playback effects/speed, and the mobile-data download preference. Audio downloads and imported audio bytes are excluded. Imported audio already on the restoring phone remains accessible in Files. File exports use the same portable format. iOS backup documents are not accepted by this Android format.

A Drive restore asks for confirmation and **replaces** the local library/profile/preferences. This differs from iOS's additive file restore. Export a file copy before replacing an existing library. Drive snapshots do not reconcile concurrent edits, restore paid entitlements, or transfer iCloud data. Multiple active phones can each contribute snapshots; this does not constitute live sync.

Automatic backups are opt-in, default to unmetered networks, and run approximately daily subject to battery/network conditions and Android scheduling. Workers reacquire authorization without opening UI. If consent is needed, Library Backup reports that the account must reconnect. Disconnect revokes the app's Google access and cancels scheduled backups while preserving local data and existing cloud snapshots.

## Remaining work before release

| Area | Current implementation | Remaining completion evidence/work |
| --- | --- | --- |
| Material 3 Expressive UX | Native Compose theme, controls, haptics, player, and iOS-aligned core navigation | Manual review of each iOS journey, accessibility, compact/large screens, gestures, and interruption handling |
| Google Drive recovery | Account selection, snapshots, confirmed restore, background scheduling | Configure OAuth; verify real-account consent, revocation, quota failure, and new-phone recovery |
| Local library and playback | Persistent follows, queue, bookmarks, playlists, progress, downloads, and Media3 service | Manual offline, process-death, audio-focus, lock-screen, and Bluetooth checks |
| iOS parity | Core listening, library, search, and profile journeys implemented | Detailed parity audit of advanced iOS experiences; additive restore, short clips, walking experiences, and supported Android equivalents |
| Services and distribution | Public podcast sources and Drive storage | Android access to protected Brink services, AI features, purchases/push if shipped, production signing, Play release metadata/privacy declarations |

The repository can build an Android development APK; it should not yet be described as a finished production Android release.

## Build

Install Android SDK Platform **37.0** and Build Tools **36.0.0**. The project uses Gradle **9.3.1**, AGP **9.1.1**, and Kotlin **2.4.21**. Material 3 Expressive and Compose require SDK 37 and AGP 9.1 or newer. Set Android Studio's **Gradle JDK** or `JAVA_HOME` to JDK **21** (used for development); this wrapper also supports the installed Studio Java 25 runtime.

The installed Android Studio runtime works for this checkout: set `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"` on this Mac. The old temporary JDK 21 path is incomplete and should not be used.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Material 3 is pinned to `1.5.0-rc01` for the Expressive APIs. The Compose compiler plugin matches Kotlin; AGP's built-in Kotlin and new DSL are disabled to retain that explicitly versioned compiler pair. The wrapper verifies its official distribution SHA-256. Coil renders remote artwork.

## Android 17

The phone and tablet, Android TV, Wear OS, and Android Automotive OS builds target API 37. All four builds share the Media3 `1.12.0-rc01` version. Its Android 17 Cast integration uses the system Output Switcher on the phone. Grant local network access for private feeds or media from the phone’s Sonos picker or Settings → Storage & data usage, the TV’s About screen, the watch’s Settings, or the car’s parked Playback settings. [Android local network permissions](https://developer.android.com/privacy-and-security/local-network-permission) · [Media3 release notes](https://developer.android.com/jetpack/androidx/releases/media3)

On supported Android 17 devices, Continue On can open the current podcast episode in Brink on another device using the saved episode ID and an explicit **Play from** button. The episode must be available in the receiving Brink library. This carries the position without transferring a feed URL or media file. Timed sleep timers use a system countdown notification where notifications are allowed, with Live Update promotion decided by Android. Listening reminders reschedule when the time zone offset changes. [Cross-device handoff](https://developer.android.com/develop/better-together/continue-on/enable-support) · [MetricStyle and Live Updates](https://developer.android.com/develop/ui/views/notifications/metric-style)

On Android 16 and later, Brink uses Jetpack AppFunctions `1.0.0` for on-device episode search, current episode, Up Next, downloads, bookmarks, pause and skips, playback prompts, and timed sleep controls. Episode lookup reads small catalog windows. Starting playback from a background assistant request opens the episode through a notification so the user can play from Brink. The system mediates AppFunction discovery and invocation. Gemini access requires developer-preview enrollment, linking the Play app in Google Connected Console, and submitting the matching bundle. [AppFunctions](https://developer.android.com/ai/appfunctions) · [Connected Apps setup](https://developer.android.com/ai/appfunctions/create-manage-connected-apps)

An opt-in debug build with `-PbrinkPlatformProfiling=true` registers Android 17 memory anomaly, out-of-memory, and excessive CPU profiling triggers. Result paths appear under the `BrinkPlatformProfiling` log tag. Profiles stay on the device. Android 17 QPR2 per-process memory budgets require separate working-set measurements on entry-level hardware before choosing a release budget. Widget artwork is bounded, with a resource-icon fallback if the host rejects a bitmap update. [Android 17 memory changes](https://developer.android.com/about/versions/17/behavior-changes-all#app-memory-limits) · [App memory budgets](https://developer.android.com/topic/performance/memory/app-memory-budgets)

## Continuous integration

The [Android checks workflow](../.github/workflows/android.yml) runs on Android changes, root agent-instruction changes, workflow changes, and manual dispatch. It uses JDK 21, SDK Platform 37, Build Tools 36.0.0, and the checked-in Gradle wrapper. Third-party actions are pinned to commit hashes; Gradle uses the open-source GitHub cache provider and validates the wrapper.

CI runs `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:bundleRelease`. Test and lint reports are retained for 14 days even when checks fail. Successful runs retain the debug APK and unsigned release AAB for seven days. The release bundle is a compilation check; production signing, Play distribution, Google account access, and device behavior require separate verification.

The workflow does not install or launch the app, use an emulator/simulator, run UI suites, or require signing credentials. Device and UI acceptance remains manual. Repository administrators can require the **Android build and checks** status check in branch protection after its first workflow run.

## Verification

Verification for the Google Drive implementation (2026-11-02): `:app:assembleDebug`, `:app:testDebugUnitTest` (33 tests, zero failures/errors), and `:app:lintDebug` passed using the installed Android Studio Java runtime. Lint reports warnings and no errors. Unit tests cover malformed backups, excluded local-audio references, preference validation, corrupted downloads, upload verification, failed uploads preserving recovery points, private-folder uploads, and retention ordering. `:app:signingReport` identified the debug certificate above and confirmed no release signing configuration.

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. Real Google account authorization and Drive network operations remain unverified until OAuth is configured. No app installation/launch, emulator, simulator, screenshots, or automated UI suites were used. The user will perform device/UI verification manually.

## Persistence foundation update 8 November 2026

The library catalog, preferences, profile, progress and playback snapshot now share a versioned SQLite transaction boundary. Existing preferences/catalog files migrate once and remain untouched as migration inputs. The media service persists the active episode and remaining queue without the activity. Resume positions are separate from the 500-entry recent-history display; marking an episode unplayed resets its resume, while clearing recent history preserves saved positions.

File and Google Drive restores now both validate and present a replacement preview before writes. A committed replacement retains one previous-library recovery point, available from Library Backup. SQLite rolls back an interrupted replacement; failed restores rebuild the retained paused timeline. Imported audio bytes stay on this device. Restores remain replacement-based and Android-only. DownloadManager IDs are tied to a device-only installation token, so system-transferred databases cannot claim another installation's files.

See [implementation and validation](../docs/ANDROID_PERSISTENCE_IMPLEMENTATION_2026_11_08.md) for contracts, coverage and remaining device acceptance.

## Android UI update 8 November 2026

The shell now has Home, Up Next, Library and Search; News and its onboarding prompts are removed. The app uses a monochrome Material 3 Expressive theme. The mini/full player use pastel artwork colours with matching controls and darker readable progress. The full player has fixed transport/speed/timer controls, one horizontal action row, separately scrolling episode details, and a split landscape layout. Transcript/chapter/queue/playlist destinations use the full available viewport. The empty-queue banner is removed from Home.

Selected Pocket Casts Android UI components are adapted under MPL 2.0 at revision `154161cf16c31208406043d6fcf6c0188cb13bc8`. Settings → Open source licenses includes notices, license and exact adapted source with file export. Provenance and packaging: [Android UI integration](../docs/ANDROID_POCKET_CASTS_UI_INTEGRATION.md).


## Native UI and performance integration

Home now uses the native hero carousel and iOS Inbox hierarchy. Floating navigation/mini-player toolbars match and compact together on user scroll; native search opens directly into input. Show pages use full dominant artwork colours, asynchronous artwork, paged episode presentation and grouped list controls. Rich notes preserve HTML and timestamp links. Up Next supports long-press reordering with one move on drop; Downloads and Bookmarks have dedicated stateful screens. The launcher icon is the iOS lattice mark, generated for Android by `brand/launcher_icon.py`: adaptive background/foreground/monochrome layers inside the 66 dp safe zone, the Black/White/Graphite alternates, the Wear icon, the TV banner, the `ic_stat_brink` notification icon (Media3 included) and the 512 px `app/src/main/ic_launcher-playstore.png`. Edit the script and re-run it; don't hand-edit the generated XML.

Search/loading, the ordered background persistence writer and adapted audio chain incorporate the iOS performance review findings. See [source scope, contracts, licensing and manual acceptance](../docs/ANDROID_POCKET_CASTS_UI_INTEGRATION.md). The [internal Material catalog](design-catalog/README.md) contains 101 illustrative component studies.

Latest verification (8 November 2026): debug APK, **266 JVM/host tests** (zero failures/errors), lint (zero errors, 69 warnings) and unsigned release AAB passed. Both packages contain exact current MPL source and license assets and the bundled Google Sans font. Native gestures, typography/layout, transcript/chapter presentation and audio quality remain manual phone checks.

Playback-start refinement: the streaming start/seek buffer is 250ms of playout with a separate 2s recovery buffer; ongoing audio buffering is 15–30s. Local URI playback starts at 100ms with a 1–10s buffer. Canonical publisher URIs remain unchanged when a download resolves at open time. Playback checks only that episode's download row rather than scanning all downloaded files. Debug builds log request-to-audio advancement without episode or URL data. Host checks cover startup, stall recovery and speed-adjusted buffering; publisher network latency and physical tap-to-audio acceptance remain unmeasured. 268 host tests passed; debug build and lint passed.

## Offline listening update

Playback now uses bounded on-disk streaming cache with network fallback, low-memory buffer targets and Pocket Casts retry classification. Show settings offer automatic new-release downloads; Settings → Offline listening offers Up Next downloads, Wi-Fi policy, per-show limits and opt-in played-auto-download cleanup. Defaults do no automatic downloading or deletion. Manual copies and saved moments are protected. See [implementation, limits and manual acceptance](../docs/ANDROID_OFFLINE_RELIABILITY_2026_11_09.md).

## Collections update

Bulk episode actions, smart playlists and show folders are implemented with bounded selection/query work and transactional backup support. See [collection behaviour, limits and acceptance](../docs/ANDROID_COLLECTIONS_AND_BULK_2026_11_09.md).


10 November backend-free continuation: four bookmark contexts, declared media MIME/publisher links, clip aspect ratios, background file cleanup, portable OPML lists and incremental full imports, partial per-app languages, local reminders/settings, more Tasker actions, Automotive setup and expanded Wear playback/browsing/handoff/Tile/complication support. See [implementation and verification receipt](../docs/ANDROID_ON_DEVICE_PARITY_2026_11_10.md). 916 host tests and all four target lint/build checks passed; real low-memory-device and UI acceptance remain manual.

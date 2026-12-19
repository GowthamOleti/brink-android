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
- Player → More actions → Ask Brink uses the readable transcript. Supported phones can generate answers with Gemini Nano after the model is available. Other phones show matching excerpts and highlights. Questions and responses stay in memory while the sheet is open. Only the previous turn is used for follow-ups. Summaries sample up to six passages. A timestamp jumps to the source cue without changing pause intent. Ask Brink sends no questions or excerpts to a backend. Obtaining the transcript and downloading the optional model can require a connection.
- Brink+ cloud transcripts use Brink Studio’s prepared catalog. Android checks SHA-256 digests against the download or contiguous Media3 cache fragments. For edited MP3s, frame locators identify candidate sections and verified sections follow the local playback clock. Unverified text remains readable without highlighting or seeking. Verification neither uploads audio nor fetches missing audio ranges.
- Import subscriptions from OPML and audio from Android's file picker.
- Portable library backup/restore with format, type, reference, and URL validation before changes. Audio bytes stay separate from the portable library file.
- Google sign-in with automatic Drive recovery on a fresh phone, versioned backups, and opt-in backup of imported audio. Phone builds configured for Brink Google sync also synchronize the library between devices.
- System dark mode, monochrome surfaces with artwork-derived show, carousel and player colours, haptic preference, playback preferences, and mobile-data download preference.

All app controls are native Material 3 components. No WebView wrapper is used.

## Network and platform boundaries

Podcast metadata/audio/transcripts are supplied by publishers; availability varies by show. A transcript or chapter panel reports when the publisher provides none. The bundled 36 episodes provide a starter/offline metadata catalog; live search and refreshed feeds enrich that same durable catalog.

Library storage remains local so listening and browsing saved data work offline. Google Drive holds Android recovery versions and explicitly backed up imported audio. The Brink Worker verifies Google identity separately and coordinates the latest Android library generation. Google Play billing, AI-generated transcripts/summaries, and platform-specific iOS features remain separate work. Complete iOS feature parity and production readiness are not yet verified.

## Google Drive setup

The implementation uses Google's AuthorizationClient and Drive REST v3. It requests only `https://www.googleapis.com/auth/drive.appdata`, stores snapshots in the hidden `appDataFolder`, and identifies the selected account using `about.get`. OAuth access tokens stay in memory; only the selected email, scheduling preferences, and backup status are stored locally. These account settings are excluded from Android system backup and device transfer, so another phone must explicitly reconnect. No Firebase project, service-account key, client secret, or server refresh-token store is needed for this client-side flow.

Before testing account access:

1. Select the Google Cloud project that will own Brink's Android OAuth configuration, and enable the Google Drive API.
2. Configure OAuth branding, audience/test users, support contact, homepage, privacy policy, and requested app-data scope.
3. Register an **Android OAuth client** with package **`club.cred.brink`** and this machine's debug certificate SHA-1: **`30:FB:3E:44:91:4B:D4:C7:5E:BD:A0:6D:51:78:D2:16:AA:8B:99:F4`**. Confirm the current certificate with `./gradlew :app:signingReport` on other development machines.
4. Register the production Play App Signing SHA-1 before distributing a Play build. Release signing accepts an externally supplied upload keystore; see the production setup guide. No production key is configured on this machine. Keep Android clients for the same app in the intended Google Cloud project so users can recover their app data across builds.
5. Complete required consent/publication review for the chosen distribution audience. Brink’s testing profile and debug Android client are now configured in project `future-mystery-447509-g1`, with Drive enabled. See [current Google production setup](../docs/ANDROID_GOOGLE_PRODUCTION_SETUP.md) for the public client identifiers, signing configuration and remaining release blockers.

### Brink+ locks

Phone builds with Brink's Play Billing key lock these features behind Brink+. Tapping a locked control opens the paywall with that feature's headline:

- listening stats
- automatic downloads (global, per show and playlist)
- creating or editing smart playlists
- on-device transcription
- trim silence and voice boost
- skipping ads and chapters
- alternate app icons

Listening, publisher transcripts, speed and every "turn off" path stay free. Settings that were made before Brink+ locked keep running. A Play purchase or iPhone Brink+ (Apple sign-in) unlocks them. `BrinkPlusAccess` caches the last confirmed answer from each store in `brink-plus.xml`, which is excluded from backups. A failed check never locks a subscriber.

Builds without the key (dev, TV, Automotive, XR) lock nothing. Add `-Pbrink.previewPlusLocks=true` to a dev build to check the locks and entry points. Its paywall reports that purchases are unavailable in this build.

### Brink+ and iPhone library migration

In Brink on iPhone, open **Profile → Move to Android** and sign in with Apple.
Brink prepares a private library copy available for seven days and checks the
existing App Store purchase. On Android, sign in with the same Apple Account
during onboarding or under **Profile → Account**. Choose **Import from iPhone**
and confirm the preview. The same sign-in checks for linked Brink+ access. For
purchase-only recovery, use **Profile → Use Brink+ on Android** on the iPhone.

The import adds followed shows, likes, Up Next, folders, manual playlists,
bookmarks, played history, resume positions and total listening time. It fills
unset playback speed and skip preferences and preserves existing Android
episode IDs and progress. Downloaded episodes can be downloaded again. Smart
playlist rules, platform-specific settings and imported audio files require
separate setup. For an offline transfer, export a `.brinkbackup` from iPhone
and choose **Import iPhone backup** on Android. OPML remains available for
subscriptions alone.

### Google sign-in and library sync

Builds configured with a Web OAuth client ID (`brinkGoogleSyncClientId`) sign in
with Credential Manager and a Worker-verified Google ID token. Builds without one
(every local debug and `benchmark` build) sign in on the device instead: Google's
AuthorizationClient grants `openid email profile` to the Android OAuth client for
the installed package and signing SHA-1, and Brink reads the profile from Google's
userinfo endpoint. That identity only names the account on the phone and
preselects it for Drive; it creates no sync session, so cross-device library sync
stays off, while Drive backup, restore and fresh-install recovery work.
After sign-in, Brink checks the selected account for a saved library. Google may
prompt for access to Brink’s private app folder in Drive. Brink restores an empty
library automatically and shows a preview before replacing a populated library.
Manage recurring backups and saved versions from Library Backup. The build and
Worker require a matching Web OAuth
client in the same Cloud project:

1. Configure the existing Brink sync Worker with the Web client ID in
   `GOOGLE_SYNC_CLIENT_IDS`. Apply the additive `0005_google_sync.sql` migration
   from the Worker repository and deploy the matching Worker.
2. Build the phone app with `-PbrinkGoogleSyncClientId=<web-client-id>`. This public
   client ID must match the Worker audience. Keep the Android OAuth client for
   the actual installed signing certificate and Drive API enabled.
3. Verify sign-in, the Drive grant, a second Android install, offline conflicts,
   account switching, token expiration, and a transfer with imported audio
   against the configured environment.

Brink stores its device session in Android Keystore-encrypted storage outside
Android backup. The Worker stores the current Drive generation and publication
receipts. Android checks for changes when open and schedules background sync for
local edits. It merges independent edits using the last synced generation and
publishes only if the cloud version it read is still current. Playback and
device-local edits remain available offline. If both phones change the same
field, the applying phone's edit generally takes precedence and recovery
versions remain available. Apple sign-in and iOS library synchronization use
their existing account and storage paths.

New Apple sign-in is hidden in the phone UI by default. Existing sessions and
account management are available, and iPhone backup files can still be imported.
To test the Apple sign-in UI on a phone build, use `-Pbrink.appleSignIn=true`.

Phone builds sync by default. Google sign-in asks for Drive permission once and then
connects everything: live library sync, automatic Drive backups (on unless the listener
turns them off) and restore. On a new phone or after a reinstall, signing in brings the
library back. A phone that already has data, such as shows followed during onboarding,
merges the account's library into it instead of asking which to keep; the copy saved
before the restore can undo it. Sync sessions last 30 days, and the app renews them
quietly in their last week. **Library Backup** still lists saved Drive versions by date
and source for **Back up now** and manual restore. `-Pbrink.libraryCloudAutomation=false`
builds a phone app with manual Drive backup only.

### New-episode push

Phone builds get new-episode alerts from the Brink notifications worker that serves the iPhone app
(`ProjectBrink/Backend/notifications`, "Android devices (FCM)" in its README). The phone registers an
anonymous device id and its FCM token, then uploads the feeds of followed shows, which alert by default; turning a show's bell off removes it. Member and
password feeds are left out (`BrinkLinkedPrivacy`, `BrinkFeedCredentials`) and stay on the hourly on-device
check. A push carries only the feed that changed: `BrinkPushAlerts` refreshes that show through
`BrinkShowUpdates.check`, so the alert, its buttons and its ledger are the same as the hourly pass and
neither can alert twice. The hourly pass remains the fallback. TV, Automotive and Wear OS reuse the Firebase configuration for remote playback wake only. XR does not use Firebase.

Setup:

1. Add Firebase to the Cloud project, register `club.cred.brink` and `com.brinkpod.app`, and save the
   downloaded file as `android/app/google-services.json`. The Gradle plugin is applied only when the file
   exists; without it the app builds, registers nowhere and uses the hourly check alone.
2. On the worker, set `FCM_PROJECT_ID`, `FCM_CLIENT_EMAIL` and `FCM_PRIVATE_KEY_PEM` from a Firebase
   service-account key, then deploy it. Keep this key outside the repository. Only the notifications Worker needs it.
3. Build the phone, TV, Automotive and watch clients with the same Firebase configuration. Open each
   installed client once while signed in. In Devices, a registered peer should show Standby when its
   last active screen or player closes. Test Wake device and Wake and play on a real pair.
   Check both high-priority delivery and notification fallback. No polling fallback is used for handoff.

### Backup and restore behavior

Versioned library files remain in private Drive app storage. Brink verifies the
file's size and transfer checksum and retains recent verified generations per
installation. A user can also export a portable library file or restore a chosen
older version. Library versions include the catalog, follows, likes, folders,
playlists, bookmarks, Up Next, history, resume points, detailed listening
statistics, profile, saved news, and portable preferences. Local download
copies, active timers, and device-specific undo history are installation data.

**Back up imported audio** is off until the user enables it in Library Backup.
Audio is streamed separately from the library, reused across versions by content,
and SHA-256 verified before restore. Portable exports omit audio bytes. Versions
without the feature remain readable. Disabling new audio uploads keeps previously
verified blobs available to recovery versions. Local artwork picked for an
imported file is device-specific. Library snapshots currently have a 20 MiB limit,
and a single imported audio file can be up to 2 GiB. Google Drive storage limits
and connection scheduling also apply. Offline edits survive reinstall only after
another device or the cloud has received them.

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

Install Android SDK Platform **37.1** and Build Tools **36.0.0**. The project uses Gradle **9.9.4**, AGP **9.5.3**, and Kotlin **2.5.0**. Set Android Studio's **Gradle JDK** or `JAVA_HOME` to JDK **21** (used for development). The wrapper also supports the installed Studio Java 25 runtime.

The installed Android Studio runtime works for this checkout: set `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"` on this Mac. The old temporary JDK 21 path is incomplete and should not be used.

```sh
./gradlew :app:assembleBenchmark :app:testDebugUnitTest :app:lintDebug
```

For everyday use on a phone, install the `dev` build rather than `debug`. A debuggable app can't be compiled ahead of time, so a debug install runs from the APK: about 1 s to cold start and 12–35% janky Inbox frames on a Pixel 7. `dev` uses the same code and signing but isn't debuggable. It cold starts in about 0.2 s, and Inbox scrolling is under 1% janky once compiled, about 2% before. It installs over debug and keeps the library. Use `debug` only for the debugger, Layout Inspector or `run-as`.

From this directory, use one command for phone updates on macOS or Linux. Set `ANDROID_SERIAL` to the phone shown by `adb devices`. The script skips overlapping requests, installs in place and compiles the profile. For a local APK without a phone update, run `./gradlew :app:assembleDev`.

```sh
ANDROID_SERIAL="YOUR_PHONE_SERIAL" ./install-dev.py
```

The script runs these steps with the selected device.

```sh
./gradlew :app:installDev
adb shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n club.cred.brink/androidx.profileinstaller.ProfileInstallReceiver
adb shell cmd package compile -f -m speed-profile club.cred.brink
```

Use `app/build/outputs/apk/benchmark/app-benchmark.apk` from a single build for design checks across phones and emulators. The APK includes the shared phone and tablet UI with release optimizations. Its local debug signature allows an in-place update of a Brink install signed with the same key. Version labels can match across builds, so compare the APK's SHA-256 checksum when checking whether two devices have the same package.

For first-launch performance checks, sideload the APK and its matching Baseline Profile together so Android compiles startup and scroll paths at install time. This command uses the profile for Android 12 and later. For Android 9–11, use the `baselineProfiles/1` path listed in `output-metadata.json`. [Android Baseline Profile installation](https://developer.android.com/topic/performance/baselineprofiles/manually-create-measure)

```sh
adb -s DEVICE_SERIAL install-multiple -r \
  app/build/outputs/apk/benchmark/app-benchmark.apk \
  app/build/outputs/apk/benchmark/baselineProfiles/0/app-benchmark.dm
```

Material 3 is pinned to `1.5.0` for the Expressive APIs, and Compose `1.13.0` provides progressive blur. The Compose compiler plugin matches Kotlin. AGP's built-in Kotlin and new DSL are disabled to retain that versioned compiler pair. The wrapper verifies its official distribution SHA-256. Coil renders remote artwork.

## Android 17

The phone and tablet, Android TV, Wear OS, and Android Automotive OS builds target API 37. All four builds share the Media3 `1.12.0-rc01` version. Its Android 17 Cast integration uses the system Output Switcher on the phone. Grant local network access for private feeds or media from the phone’s Settings → Storage & data usage, the TV’s Settings tab, the watch’s Settings, or the car’s parked Playback settings. [Android local network permissions](https://developer.android.com/privacy-and-security/local-network-permission) · [Media3 release notes](https://developer.android.com/jetpack/androidx/releases/media3)

On supported Android 17 devices, Continue On can open the current podcast episode in Brink on another device using the saved episode ID and an explicit **Play from** button. The episode must be available in the receiving Brink library. This carries the position without transferring a feed URL or media file. Timed sleep timers use a system countdown notification where notifications are allowed, with Live Update promotion decided by Android. Listening reminders reschedule when the time zone offset changes. [Cross-device handoff](https://developer.android.com/develop/better-together/continue-on/enable-support) · [MetricStyle and Live Updates](https://developer.android.com/develop/ui/views/notifications/metric-style)

On Android 16 and later, Brink uses Jetpack AppFunctions `1.0.0` for 21 on-device actions. Search supports episode titles and the latest dated release per matching podcast. Both searches use the local catalog and exclude local files. Continue with a nonzero `nextOffset` even after an empty page. Resolve ambiguous matches before using a returned ID.

Examples for Gemini once linked include “Queue the latest episode of The Daily next in Brink”, “What’s playing in Brink and how far in am I?”, “Skip to 12 minutes 30 seconds”, “Set speed to 1.5×”, “Remove that episode from Up Next”, “Bookmark this moment” and “Stop at the end of this chapter”. Seeking takes absolute media seconds. Speed changes are temporary. Sleep timers support minutes, episodes and chapters, plus status and cancellation.

Run `./gradlew :app:packageDebugAppFunctions` to inspect the generated action index at `app/build/generated/app-function-assets/debug/brink_app_functions.xml`. Starting playback from a background assistant request opens the episode through a notification so the user can play from Brink. The system mediates AppFunction discovery and invocation. Gemini access requires developer-preview enrollment, linking the Play app in Google Connected Console, and submitting the matching bundle. [AppFunctions](https://developer.android.com/ai/appfunctions) · [Connected Apps setup](https://developer.android.com/ai/appfunctions/create-manage-connected-apps)

An opt-in debug build with `-PbrinkPlatformProfiling=true` registers Android 17 memory anomaly, out-of-memory, and excessive CPU profiling triggers. Result paths appear under the `BrinkPlatformProfiling` log tag. Profiles stay on the device. Android 17 QPR2 per-process memory budgets require separate working-set measurements on entry-level hardware before choosing a release budget. Widget artwork is bounded, with a resource-icon fallback if the host rejects a bitmap update. [Android 17 memory changes](https://developer.android.com/about/versions/17/behavior-changes-all#app-memory-limits) · [App memory budgets](https://developer.android.com/topic/performance/memory/app-memory-budgets)

## Android Auto and Android Automotive OS

Library → New episodes offers one recent unplayed episode per followed show from the last 14 days. Each page ranks a batch of up to 32 shows by release date. It uses local indexes and reads up to four previews per show. Parked Automotive settings also offer topic shortcuts in Add podcasts. In the car, a voice request that names both a show and an episode can pick that episode from the first 128 previews.

Up Next separates the current episode from pending ones on hosts that show group titles. On hosts with browse actions, pending episodes offer Remove from Up Next and Play next. Removing an episode keeps its audio and listening progress.

In Android Auto and Android Automotive OS, open Library → Continue listening. Brink sorts unfinished episodes by the last time you listened, even after you clear listening history. The current episode stays in Up Next. Where the host displays subtitles, known durations show time left using the playback speed when Adjust remaining time is enabled.

## Wear OS

Discover offers topic searches and the regional chart. Show pages display saved positions and can hide finished episodes on the current page.

Sign in to the same Brink Google account on each device. Up Next → Across devices shows the shared queue in pages. Open a public episode to play it next, add it last or remove it. These edits work offline and upload after reconnecting. Drive permission is optional. Android Auto controls the phone, while Android Automotive OS and TV use their own account sessions.

On this watch prioritizes ready downloads. Queue actions on standalone downloads also update the account queue when signed in. Phone-only copies and private files stay local. Playback advances through offline downloads first. A stream can continue through the shared queue, while downloaded playback stops before a stream. Sleep timers still take priority. On your phone lets you control the paired phone queue or save copies on the watch.

Wear OS Home offers one-tap Resume for the latest unfinished episode on the first page of watch history, excluding the current watch player. If none qualifies, Home offers the most recently added unfinished phone download that is ready and free of sync conflicts. The timestamp is the saved position. Playback uses the downloaded file when available and otherwise streams on the watch.

## Android TV and Google TV

`:tv` builds Brink for Android TV and Google TV (`./gradlew :tv:assembleDebug`). It compiles the phone sources and runs the same `BrinkViewModel`, playback service and persistence, with its own Compose for TV screens in `tv/src/main/java/club/cred/brink/tv`. Pill tabs across the top lead to Home, Library, Up Next, Search and Settings, and focusing a tab opens it. Podcast, episode and player pages open over a tab, and Back returns to the card you left.

- **Home:** the focused card's artwork fills the top of the screen behind its title. Below it are rows for Now playing, Continue listening, Up Next, new episodes from the last 14 days, and your podcasts. On Continue listening, Up Next and New episodes, press Select for details or hold Select to play directly. On first run it offers Google sign-in and popular podcasts.
- **Search and browsing:** choose a topic or enter a query, then switch between podcast and episode results. Show pages can filter for in-progress, liked, completed and archived episodes.
- **Up Next:** use the play button to start a queued episode or select the row for details. Sort by date, remaining time or show, or shuffle. Long-press picks it up so Up and Down move it, and Select or Back puts it down.
- **Player:** skip and play controls, a seek bar the D-pad skips along, speed and sleep timer menus, and a chapter list that opens at the current chapter. The timer can stop after a chapter or episode. Video podcasts can play full screen, with controls that hide after five seconds.
- **Sync:** Settings signs in with Google through Credential Manager, using the same Web client ID (`brinkGoogleSyncClientId`) as the phone. Library sync and Drive restore then work as on the phone, including the replace-library prompt.
- **Watch Next:** in-progress episodes go to the home screen's Watch Next row (`BrinkTvWatchNext`). Entries open the episode page with Resume focused and never start playback. A row you remove stays removed until you listen to that episode again. Google TV's Continue watching row officially supports only video entities through the Engage SDK, so whether podcast episodes appear there is up to the launcher.
- **Voice:** `MEDIA_PLAY_FROM_SEARCH` ("play … on Brink") plays the best match and opens the player. `SEARCH` and the remote's search key open Search with the text filled in. `brink://episode` links open the episode page.

TV page text is English only. Shared messages, sync status and the restore prompt use the phone's translated strings. Artwork is decoded at bounded sizes, at half size on constrained TVs, and Home's shelves hold at most 24 previews each.

## Android XR

`:xr` builds Brink for Android XR headsets (`./gradlew :xr:assembleDebug`). Like TV and Automotive it compiles the phone sources, resources and assets, but it runs the phone UI itself: `MainActivity` and `BrinkApp`. The manifest requires `android.software.xr.api.spatial`, so only XR devices get it, and opens in Full Space (`XR_ACTIVITY_START_MODE_FULL_SPACE_MANAGED`).

The layout follows [Material's XR guidance](https://m3.material.io/foundations/xr/design/overview). In Full Space the app sits in a movable, resizable spatial panel that launches at 1024 × 720 dp. The navigation rail becomes a pill orbiter 24 dp outside the panel's start edge, with a 56 dp space toggle above it. The mini-player becomes a pill orbiter under the panel, so it never covers the page. In Home Space Brink is a window beside other apps, and the same rail stays inline with the toggle back to Full Space. App state survives each switch. Shared code sees this only through `LocalBrinkSpatialChrome`, which is null on every other build, and `brinkWindowHost`, which is a pass-through outside `:xr`.

It uses Jetpack XR Compose `1.0.0-rc01` with SceneCore pinned to `1.0.0`, because SceneCore rc01 leaks. The rail and toggle reuse Material XR tokens. The XR build has no paywall, widgets, Tasker plugin, Wear bridge, App Functions or Cast. The space toggle has localized screen reader labels. [Jetpack Compose for XR](https://developer.android.com/develop/xr/jetpack-xr-sdk/ui-compose)

## Continuous integration

The [Android checks workflow](../.github/workflows/android.yml) runs on Android changes, root agent-instruction changes, workflow changes, and manual dispatch. It uses JDK 21, SDK Platform 37.1, Build Tools 36.0.0, and the checked-in Gradle wrapper. Third-party actions are pinned to commit hashes. Gradle uses the open-source GitHub cache provider and validates the wrapper.

CI checks launch localization in its own job and runs the Gradle checks in parallel through `ci-checks.sh`:
- `checks`: `:app:testDebugUnitTest` and `:app:lintDebug`.
- `benchmark`: `:app:assembleBenchmark`.
- `release`: `:app:bundleRelease`.
- `form-factors`: TV, Automotive and Wear debug builds and lint, plus TV and Wear JVM tests. TV and Automotive compile the phone sources.
- `tv-release`, `automotive-release` and `wear-release`: separate unsigned companion bundles.

The original combined phone job took about 33 minutes, past the 30-minute limit. `bash ci-checks.sh` with no argument runs every phone check in one Gradle run. Test and lint reports are retained for 14 days even when checks fail. Successful runs retain the optimized test APK and the unsigned phone and companion bundles for seven days. Production signing, Play distribution, Google account access, and device behavior require separate verification.

Device and UI acceptance is manual. In branch protection, the **Android launch localization** check tracks locale coverage independently of the Android Gradle matrix checks.

## Verification

Verification for the Google Drive implementation (2026-11-02): `:app:assembleDebug`, `:app:testDebugUnitTest` (33 tests, zero failures/errors), and `:app:lintDebug` passed using the installed Android Studio Java runtime. Lint reports warnings and no errors. Unit tests cover malformed backups, excluded local-audio references, preference validation, corrupted downloads, upload verification, failed uploads preserving recovery points, private-folder uploads, and retention ordering. `:app:signingReport` identified the debug certificate above and confirmed no release signing configuration.

Real Google account authorization and Drive network operations remain unverified until OAuth is configured. No app installation/launch, emulator, simulator, screenshots, or automated UI suites were used. The user will perform device/UI verification manually.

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

### Link an iPhone library

In **Library Backup**, sign in to Google, select **Sync with iPhone**, sign
in with Apple, and link the two accounts. On iPhone, open **Account → Sync
with Android** and confirm that same Apple account. The Worker must have the
Apple browser sign-in configuration, Google OAuth audience and linked-library
migration deployed.

The shared library carries follows, likes, manual folders and playlists,
bookmarks, Up Next and playback resume positions. It uses both
devices’ existing libraries as initial input. The phones apply changes on
their next sync pass. iPhone also checks on foreground return or **Sync now**.
Full played history, detailed stats, smart rules, platform settings and imported
audio remain in the existing platform storage and recovery systems.

# Brink Android — Android Automotive OS and Android TV builds (A07, A08)

Updated: 9 November 2026.

## Structure

Two new Gradle application modules sit next to `:app`:

| Module | Output | Store track |
|---|---|---|
| `:automotive` | `automotive/build/outputs/apk/debug/automotive-debug.apk`, `automotive/build/outputs/bundle/release/automotive-release.aab` | Play Automotive OS track, same listing |
| `:tv` | `tv/build/outputs/apk/debug/tv-debug.apk`, `tv/build/outputs/bundle/release/tv-release.aab` | Play Android TV track, same listing |

Both modules compile `../app/src/main/java`, `res` and `assets` verbatim, plus their own sources and resources. This was chosen over moving the phone code into a library module, because that move would rewrite every phone file while other sessions have uncommitted edits to them. As a result:

- Car and TV run the **same** `BrinkPlaybackService` MediaLibraryService, `BrinkAutoLibraryCallback`, `BrinkAutoBrowseRepository` browse tree, persistence, downloads, `BrinkApplication` and `BrinkViewModel` as the phone. No playback or data logic is duplicated.
- Each module owns its manifest. The manifest alone decides which shared components exist on that device. Neither declares the phone `MainActivity`, widgets or launcher shortcuts. Shortcut and widget code already tolerates their absence (`RuntimeException` guard, null `AppWidgetManager`).
- Phone, TV and Automotive use `club.cred.brink` in development and `com.brinkpod.app` for Play builds. Set the shared version in [`android/gradle.properties`](../android/gradle.properties). Automotive adds 10,000,000 to the phone version code and TV adds 20,000,000.
- Each module repeats `:app`'s MPL source-bundling task over the same `thirdparty/*.kt`, so car and TV packages ship the exact adapted sources and notices, as the phone does.
- A new phone host test, `BrinkFormFactorManifestTest`, fails if either manifest drifts from the phone's `BrinkPlaybackService` intent filters. It also fails if the TV loses its leanback launcher, banner or alias, or if the car gains a launcher activity, loses the automotive feature, the `automotiveApp` descriptor or the `APPLICATION_PREFERENCES` settings entry, or marks settings distraction-optimized.
- **Rebased onto `7a5bbac` (Batches 1–8).** The modules mirror `:app`'s dependencies (Credential Manager/googleid, ZXing, Play review, Engage, media3-cast, appcompat), its `BuildConfig.GOOGLE_WEB_CLIENT_ID` field and its R8 release settings (`isMinifyEnabled`/`isShrinkResources`, shared `proguard-rules.pro`). **When `:app` gains a dependency or BuildConfig field, add it to both module scripts.** Both manifests declare the new non-exported `BrinkEpisodeNotificationActionReceiver` and `BrinkBookmarkActionReceiver`. Deliberately not declared on car/TV: the Cast `OPTIONS_PROVIDER` meta-data (`BrinkCast` then fails initialisation and keeps the local player, so neither device acts as a Cast sender), the `.shares` FileProvider (sharing is phone-UI only), launcher icon aliases, Engage receiver, Tasker plugin, the `brink://episode` VIEW filter and Sonos multicast permission. Licence screens now list ZXing. Car settings and TV adopt the new `playbackPosition` theme/state API; TV shows the L04 mobile-data streaming warning and passes the show as the P05 autoplay source. `POST_NOTIFICATIONS` stays undeclared; a per-module `lint.xml` ignores `NotificationPermission` only for `BrinkEpisodeNotificationActions.kt`.

## Android Automotive OS (A07)

Manifest (`automotive/src/main/AndroidManifest.xml`):
- `android.hardware.type.automotive` is required. Wi-Fi, portrait, landscape and touchscreen are not required. `android:appCategory="audio"`. `com.android.automotive` meta-data points at the shared `@xml/automotive_app_desc` (`<uses name="media"/>`).
- The shared service is declared with the phone's three browse/session intent filters, plus the artwork provider and the protected download-completion receiver.
- There is no launcher activity, because the car's media center launches media apps.
- `BrinkCarSettingsActivity` is exported for `android.intent.action.APPLICATION_PREFERENCES`, which the media center opens from its settings button. It is deliberately not distraction optimized, so the car blocks it while driving.
- minSdk is 28, the first Automotive OS release. At minSdk 28 AGP stores dex files uncompressed in the APK, so the debug APK is ~88 MB versus ~32 MB for TV. The classes are identical, and Play's delivery compression applies to the AAB.

The shared media service serves Up Next, Podcasts, Playlists and Library to the car media center. Listeners can use the whole car library as a guest. The controller policy checks the identity of the system media center and `com.google.android.carassistant`.

Parked settings reuse `BrinkViewModel` and Brink’s Material 3 Expressive styling. Settings use a scrollable rail on wide screens and a single navigation pane on compact screens.
- **Add podcasts** includes search, Discover and import from an HTTPS OPML link. Follow saves the show and refreshes its feed for the car browse tree.
- **Your podcasts:** unfollow, and refresh all.
- **Library sync** connects the existing Google identity and Drive authorization flows. Configure the Automotive build with `brinkGoogleSyncClientId` or `BRINK_GOOGLE_SYNC_CLIENT_ID` and the same release signing identity as the phone. This flow requires a head unit with Google Play services and a working credential provider.
- **Playback** includes skip intervals, speed, trim silence, volume boost and played-episode visibility.
- **Downloads:** mobile-data toggle.
- **About:** version and read-only licence and adapted-source viewer. There is no "Save a copy", because cars have no document picker; the phone screen's export would throw `ActivityNotFoundException` there.

### Check against Google's car app quality guidelines

Source: https://developer.android.com/docs/quality-guidelines/car-app-quality, read 9 Nov 2026. Media-applicable rows only.

| ID | Requirement (paraphrased) | Brink status |
|---|---|---|
| PC-1 | Only car-intended functionality | Meets: browse/playback through the media center, settings only |
| EP-1 / EP-2 | Works as described; restores prior state on relaunch | Service restore plan and `onPlaybackResumption` are shared with Android Auto. Car acceptance not run |
| EP-4 | Play listing has Automotive OS screenshots | **Store task for the user** |
| AR-1 | Activity UI not covered by system bars or cutouts | Settings uses `safeDrawingPadding` |
| PE-1 | Own activities only for parked setup, settings or sign-in | Meets: the only activity is parked-only settings |
| SA-1 / IU-1 / ST-1 | No animation, images or auto-scrolling text while driving | No app activity while driving. Settings' artwork thumbnails and spinners appear only while parked |
| AD-1 / NA-1 | No ads | None |
| IN-1 | Only driver-relevant notifications | No `POST_NOTIFICATIONS` declared, so new-episode notifications cannot post on API 33+ cars. **Gap:** API 28–32 cars could still post them if show notifications were restored from a backup. Gate `BrinkShowUpdates` on `FEATURE_AUTOMOTIVE` in a follow-up |
| VC-1 | Gemini / Assistant voice commands | Meets in code: shared `onAddMediaItems` search-query path plus carassistant/GSA trust. Voice acceptance not run |
| DR-1/2/3 | Buttons <2 s, launch <10 s, content <10 s | Not measured. Browse pages are bounded (≤49 rows, 96 KiB) |
| VD-1/2/3 | Contrast, white icon sets, system-tintable colours | Default Media3 actions; monochrome app icon; white vector root-tab icons (`brink_car_tab_*`, 5 Dec) |
| GB-1 | Disabled elements are non-functional | No disabled custom actions |
| MA-1 | No autoplay without user action | Shared service only resumes on an explicit play/resume request |
| LS-U1/U3 | Ultrawide layouts and touch targets | Two-pane settings, ≥76 dp targets. Not tested on the Automotive Ultrawide profile |
| DL-2 (Tier 1) | Deep links | Not implemented |

**Known gap, first-run empty state.** On a fresh car with no restored backup, Podcasts and Up Next are empty until the driver adds shows in settings while parked. The media center shows the settings button, but no in-browse message points to it. The recommended fix needs `BrinkPlaybackService` or `BrinkAutoLibraryCallback`, which the uncommitted Batch 1–6 work also edits: when the library is empty on `FEATURE_AUTOMOTIVE`, publish a non-fatal session error ("Add podcasts in Brink settings") whose resolution `PendingIntent` opens `BrinkCarSettingsActivity`, using `MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT` / `..._INTENT_COMPAT`. Android Backup restore (same package, `allowBackup=true`) can also bring a phone library onto a car signed into the same Google account. That path is untested.

### 5 December car completion pass

Applies to both projected Android Auto and Automotive OS, through the shared browse callback:
- **Root tab icons.** Up Next, Podcasts, Playlists and Library publish white vector `android.resource` icons that the host tints. Podcasts asks for a grid of show artwork; the others are lists.
- **Download badges.** Each returned page (browse and search) marks episodes as downloaded or downloading (`EXTRAS_KEY_DOWNLOAD_STATUS`). It makes at most one DownloadManager query for that page's owned transfers. Wear and the bounded browse scans don't pay that cost.
- **Empty library on projected Android Auto.** When nothing is followed, queued, imported or in a playlist, the Auto root returns `ERROR_SESSION_SETUP_REQUIRED`, "Open Brink on your phone and follow a podcast to see it here". It offers no resolution activity, because Auto doesn't allow phone UI on the car screen. Automotive keeps its parked settings resolution.
- **Automotive manifest.** `android.hardware.fingerprint` is declared not required, because androidx.biometric merges `USE_FINGERPRINT`. This stops Play from filtering head units without a sensor.

Not changed: explicit badges (feeds don't record `itunes:explicit` yet) and DL-2 deep links (Tier 1 only). Desktop Head Unit, Automotive emulator, voice and real-car acceptance are still manual.

## Android TV (A08)

Manifest (`tv/src/main/AndroidManifest.xml`):
- `android.software.leanback` is required. Touchscreen, faketouch and microphone are not required.
- The application and activity both have `android:banner="@drawable/brink_tv_banner"`: 320×180 px xhdpi, white Google Sans "Brink" on black.
- `BrinkTvActivity` is `MAIN` + `LEANBACK_LAUNCHER`, landscape, `singleTask`.
- The service, artwork provider and download receiver are declared as on the car.
- A private `activity-alias` named `club.cred.brink.MainActivity` targets `BrinkTvActivity`. The shared session activity, shortcut and episode-notification PendingIntents all address that component name. On TV they open Now playing, the requested show or the episode via the existing `BrinkExternalLaunchIntents` parser.

Screens (`tv/src/main/java/club/cred/brink/tv/`, Compose for TV `androidx.tv:tv-material:1.1.0`):
- **Home / library:** a Now playing / Continue listening card, an Up Next row (≤12 in-memory previews), and a grid of followed shows. Search and About are in the header. The empty library shows a prompt to search.
- **Search:** online search plus Discover. Selecting a show opens it through `openShow`, so the show is saved before Follow.
- **Show:** a full artwork-colour page (`rememberShowColors`), Follow toggle, and paged episodes through the phone's `rememberBrinkShowEpisodes` (≤40 previews per page, "Load more"). The feed refresh is tied to page visibility, as on the phone.
- **Episode:** Play/Resume/Pause (saturated accent), Play next/last or remove from Up Next, mark played, and open the show. Notes load once off-main through `episodeDetails` and are reduced to ≤80 plain paragraphs. Each paragraph is a focus stop so the D-pad can scroll them.
- **Now playing:** artwork-tinted player surface (`rememberPlayerColors`), title and show, a focusable seek bar where D-pad left/right skips by the configured intervals, skip back/play-pause/skip forward, a speed cycle, error retry and the next three in Up Next. Remote media keys reach the shared MediaSession.
- **About:** read-only licence and adapted-source viewer, with no export.
- Overscan-safe 48/27 dp margins. Focus shows as scale plus an ink border, or inverted fills on actions. The chrome is the dark monochrome canvas; colour comes only from show and player artwork. Back pops the in-app stack; at Home it exits.

Low-memory notes: everything is read from the VM's existing bounded state and paged show queries, Coil uses `BrinkApplication`'s device-profiled caches, and no rich notes stay in list state. Known limits: Home focus resets to the first card after returning from a screen, and the back stack is not restored after process death.

## Verification

See the handoff receipt. No simulator, emulator, TV or car device run was performed. The user tests on real devices.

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
- `applicationId` is `club.cred.brink` for all three, as Play requires for form-factor tracks in one listing. versionCodes are `10_000_000 + phone` (car) and `20_000_000 + phone` (TV). **When the phone `versionCode` or `versionName` changes, update `phoneVersionCode`/`phoneVersionName` in both module scripts.**
- Each module repeats `:app`'s MPL source-bundling task over the same `thirdparty/*.kt`, so car and TV packages ship the exact adapted sources and notices, as the phone does.
- A new phone host test, `BrinkFormFactorManifestTest`, fails if either manifest drifts from the phone's `BrinkPlaybackService` intent filters. It also fails if the TV loses its leanback launcher, banner or alias, or if the car gains a launcher activity, loses the automotive feature, the `automotiveApp` descriptor or the `APPLICATION_PREFERENCES` settings entry, or marks settings distraction-optimized.
- **Merge caveat:** these modules were built on `18ecaf5`, before Batches 1–6 were committed. Once that work is merged, they compile its sources automatically. Re-check any *new* phone manifest components it adds (FileProvider share paths, notification action receivers, Tasker, Engage) and declare the ones car/TV code paths can reach. Also confirm that anything newly started from `BrinkApplication.onCreate` is safe on car/TV.

## Android Automotive OS (A07)

Manifest (`automotive/src/main/AndroidManifest.xml`):
- `android.hardware.type.automotive` is required. Wi-Fi, portrait, landscape and touchscreen are not required. `android:appCategory="audio"`. `com.android.automotive` meta-data points at the shared `@xml/automotive_app_desc` (`<uses name="media"/>`).
- The shared service is declared with the phone's three browse/session intent filters, plus the artwork provider and the protected download-completion receiver.
- There is no launcher activity, because the car's media center launches media apps.
- `BrinkCarSettingsActivity` is exported for `android.intent.action.APPLICATION_PREFERENCES`, which the media center opens from its settings button. It is deliberately not distraction optimized, so the car blocks it while driving.
- minSdk is 28, the first Automotive OS release. At minSdk 28 AGP stores dex files uncompressed in the APK, so the debug APK is ~88 MB versus ~32 MB for TV. The classes are identical, and Play's delivery compression applies to the AAB.

Sign-in-free startup: there is no Brink account. The browse root (Up Next, Podcasts, Playlists, Library) is served by the existing callback as soon as the service starts. The controller policy already trusts the system media center (`isTrusted`) and `com.google.android.carassistant` (release key).

Parked settings (`BrinkCarSettingsActivity`, Compose M3, monochrome, 88 dp rows / ≥76 dp targets, two-pane landscape, safe-drawing insets) reuses `BrinkViewModel`:
- **Add podcasts:** online search plus Discover. Follow saves the show into the shared catalogue (`openShow`), follows it, and runs an independent feed refresh so the car browse tree fills in.
- **Your podcasts:** unfollow, and refresh all.
- **Playback:** skip back/forward intervals, speed, trim silence, volume boost.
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
| VD-1/2/3 | Contrast, white icon sets, system-tintable colours | Default Media3 actions only; monochrome app icon |
| GB-1 | Disabled elements are non-functional | No disabled custom actions |
| MA-1 | No autoplay without user action | Shared service only resumes on an explicit play/resume request |
| LS-U1/U3 | Ultrawide layouts and touch targets | Two-pane settings, ≥76 dp targets. Not tested on the Automotive Ultrawide profile |
| DL-2 (Tier 1) | Deep links | Not implemented |

**Known gap, first-run empty state.** On a fresh car with no restored backup, Podcasts and Up Next are empty until the driver adds shows in settings while parked. The media center shows the settings button, but no in-browse message points to it. The recommended fix needs `BrinkPlaybackService` or `BrinkAutoLibraryCallback`, which the uncommitted Batch 1–6 work also edits: when the library is empty on `FEATURE_AUTOMOTIVE`, publish a non-fatal session error ("Add podcasts in Brink settings") whose resolution `PendingIntent` opens `BrinkCarSettingsActivity`, using `MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT` / `..._INTENT_COMPAT`. Android Backup restore (same package, `allowBackup=true`) can also bring a phone library onto a car signed into the same Google account. That path is untested.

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

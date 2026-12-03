# Brink Wear OS — first version (Pocket Casts parity A06)

Updated: 9 November 2026. Status: **Partial**. The phone remote and saved-episode playback exist and pass host tests. Watch hardware, Bluetooth audio and real pairing have not been tested yet.

## What it does

1. **Phone remote.** Shows what is playing on the phone, with play/pause, skip back and skip forward. Shows the first 10 Up Next episodes and the total pending count. It controls the phone's single `BrinkPlaybackService` MediaSession. Wear OS's built-in media controls also show the phone session automatically; Brink's watch app adds Up Next and saving.
2. **Saved episodes on the watch.** Tap an Up Next episode to save it. The watch downloads the publisher's HTTPS enclosure itself over Wi‑Fi or LTE (never the Bluetooth proxy) and plays it from app-private storage through its own Media3 `MediaSessionService`. Playback needs Bluetooth headphones: Media3's `setSuppressPlaybackOnUnsuitableOutput` opens the system output switcher instead of playing through the speaker.

## Architecture

| Piece | Where | Notes |
|---|---|---|
| Wire protocol | `android/wear/protocol` (`:wear:protocol`, pure Kotlin JVM) | Versioned binary frames. Paths `/brink/wear/v1/{state-request,state,command}`. Commands are `Play`, `Pause`, `SkipBack`, `SkipForward`. The state carries ≤10 Up Next items, ≤48 KiB worst case (Data Layer limit ≈100 KB). Decoding is strict: magic, version, kind, enum, field-length and trailing-byte checks, HTTPS-only audio URLs. Both apps compile the same source. |
| Phone bridge | `android/app/.../BrinkWearRemote.kt` | `BrinkWearRemoteService` (`WearableListenerService`, manifest filter `wear://*/brink/wear/v1/`). It reads the same small state the widgets use: live service state when published, otherwise the saved session record, plus ≤10 lightweight queued previews. No rich bodies, no whole-library reads, no feed fetch. Commands are sent as explicit broadcasts to the existing `BrinkWidgetActionReceiver`, so the watch shares the widget's controller gate, 8 s timeout and own-MediaSession path. No second player, queue or command authority is added. Explicit Play/Pause only toggles when it changes the phone's state, so a stale watch screen cannot invert playback. Local-file and plain-HTTP episodes are never offered to the watch. |
| Phone changes outside the bridge | `BrinkPlayerWidgetProvider.kt` (`liveSnapshot()`), `BrinkWidgetActions.kt` (`BrinkWidgetIntents.intent`), manifest service, `res/values/wear.xml` capability `brink_phone_remote`, `play-services-wearable` 20.0.1 | All additive. Existing widget behaviour is unchanged. |
| Watch app | `android/wear` (`:wear`, applicationId `club.cred.brink`, minSdk 30, versionCode 100001) | Same package and signing key as the phone are required by the Data Layer. The version code range keeps watch and phone builds from colliding in one Play listing. `standalone=false`: Up Next and new downloads need the phone; saved episodes then play without it. |
| Watch remote client | `BrinkPhoneRemote.kt` | Finds the phone by capability (nearby first). It polls only while the activity is started: every 5 s while playing, 10 s when idle, 15 s with no phone, and 0.7 s after a command. Position is projected locally from the snapshot, capped at 60 s, and the screen shows "Reconnecting…" once data is 20 s old. |
| Watch library | `BrinkWatchLibrary.kt` | At most 5 episodes, 400 MiB per episode, 1.2 GiB in total, and 256 MiB of free space always kept. The index is written to a temp file, fsynced, then renamed into place; a corrupt index is moved aside, never deleted. File names are SHA-256 stems, so an episode ID can never become a path. |
| Downloads | `BrinkWatchDownloads.kt`, `BrinkWatchTransfer.kt` | One serial WorkManager worker (`APPEND_OR_REPLACE`, connected and storage-not-low constraints). It requests Wi‑Fi or cellular via `ConnectivityManager.requestNetwork` with a 30 s timeout and binds the connection to that network. It resumes with `Range` from the `.part` file and restarts cleanly if the server ignores Range. It follows up to 8 redirects, HTTPS only, and enforces size caps for both announced and unknown lengths. Retries are bounded (5); too-large and no-space files fail immediately with a readable reason. Cancelling or removing an episode stops its transfer. |
| Watch playback | `BrinkWatchPlaybackService.kt`, `BrinkLocalPlayer.kt` | Controllers can only name a saved episode ID (`onAddMediaItems` resolves it to the private file), so no controller can inject a URI. Position is saved every 15 s while playing, on pause and on item change. Finishing an episode marks it played; replaying starts from zero. Skips are 10 s back and 30 s forward. |
| UI | `BrinkWatchActivity.kt`, `BrinkWatchTheme.kt` | Wear Compose Material 3 1.7.1 with `SwipeDismissableNavHost`. Screens: Home, Phone, Up Next, On watch, Episode, Watch player. Monochrome: black canvas, white primary controls, neutral grey tonal surfaces; only the platform error colour is left as default. The launcher icon reuses the phone's. |

## Limits, documented instead of invented

- **No library handoff or sync.** Brink has no live sync backend (Drive backups are snapshots and do not merge). The watch does not get the phone's library, subscriptions, folders, playlists or downloads, and it does not sign in. A06's upstream "phone auth handoff" (`account/watchsync/WatchSync.kt`) needs the Brink account and sync service in handoff items A01/A02 first.
- **Watch listening progress stays on the watch.** Positions and "played" marks made on the watch are not sent back to the phone. A safe write-back needs the same durable change log and conflict rules as A02. A one-way Data Layer write would race the phone's ordered writer and restore epochs.
- **Up Next on the watch is read-only, apart from saving.** It cannot reorder, remove, or play a chosen item on the phone. Playing a specific queued item has to go through a service-owned command (as P11/P03 do), not a raw `seekTo`; that is a follow-up.
- **The phone's existing downloads are not copied over.** The watch fetches publisher audio itself. Copying a phone file over `ChannelClient` is a possible follow-up but would hold Bluetooth bandwidth for minutes.
- **No tiles, complications, ongoing activity, ambient mode, speed, sleep timer or chapters on the watch yet.**
- **A failed watch command shows on the launcher widget.** It goes through the widget receiver, so the widget briefly shows its "tap play to retry" state, which matches the phone's real state.
- **CI:** since 2026-12-03, `android/ci-checks.sh form-factors` builds `:wear` and runs `:wear:testDebugUnitTest` and `:wear:protocol:test` in its own CI job, alongside TV and Automotive.

## Verification

```sh
cd /Users/gowthamoleti/Documents/brink-android
ANDROID_HOME='/Users/gowthamoleti/Library/Android/sdk' JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home' android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease :wear:assembleDebug :wear:testDebugUnitTest :wear:lintDebug :wear:bundleRelease :wear:protocol:test --max-workers=1 --console=plain
```

Host tests cover:
- the protocol: round trips, worst-case size, surrogate-safe truncation, HTTPS filtering, malformed frames and projection;
- the phone mapping: bounded Up Next, local/HTTP filtering, explicit Play/Pause, a corrupt saved snapshot, and the manifest path;
- the watch library: bounds, reopen and resume, a corrupt index, removal, completion and the codec;
- transfers: fresh, resumed, ignored Range, mismatched Range, 416, size caps with and without a length, no space, cancellation, short bodies, 404, Content-Range parsing and retry bounds;
- presentation labels, poll cadence and staleness.

**Manual acceptance still needed on hardware** (the user tests on real devices; no emulator or UI suites were run):
- pair a Wear OS 3+ watch with the phone;
- install both debug builds signed with the same key;
- check the remote's state and controls while playing and paused, and after a phone process death;
- save over Wi‑Fi;
- play with Bluetooth headphones, and with no headphones (the output switcher should appear);
- reboot during a download and check it resumes;
- remove an episode while it is playing.


## 10 November — backend-free continuation across feature groups

See [the implementation receipt](ANDROID_ON_DEVICE_PARITY_2026_11_10.md) for the current scope and validation. Added four independent bookmark contexts, publisher network/MIME metadata, three clip formats, background local-file cleanup, missing local preferences and daily reminders, OPML list sharing/receiving and all accepted-feed imports with durable per-subscription checkpoints, partial language resources/per-app locale selection, more Tasker actions, Automotive setup, and watch effects/sleep/Tile/complication/paired browsing/explicit handoff. Earlier statements that Wear Up Next is read-only or that language extraction has not started are superseded. Automatic paired sync for saved watch episodes and private phone-download transfer are now implemented; see [the paired-watch receipt](ANDROID_PAIRED_WATCH_2026_11_10.md). Full translation coverage and manual device acceptance remain open; backend/partner features are still separate.

Final continuation receipt: **916 passing host tests** (881 phone, 24 watch, 11 protocol); all four target lint tasks passed with zero errors; phone/watch debug APK and release AAB plus Automotive/TV debug APK builds passed. Exact MPL source delivery verified inside phone APK/AAB and Automotive/TV APKs. Simulator/UI and physical low-end device checks were not run.

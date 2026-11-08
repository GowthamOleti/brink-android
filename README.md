# Brink for Android

Native Kotlin, Jetpack Compose, Material 3 Expressive and Media3 podcast app.

## Build and checks

Install Android Studio, JDK 21 and Android SDK 37 with build tools 36.0.0. Set `ANDROID_HOME` or create an ignored `android/local.properties` with your SDK path.

```sh
cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease --max-workers=1
```

Minimum Android API 26. The release bundle is unsigned; release credentials are not included.

## Implemented

- Background playback, durable Up Next and resume, chapters, chapter artwork and publisher transcripts.
- Bounded streaming disk cache, offline downloads, opt-in automatic downloads and safe cleanup.
- Bulk episode actions, rule-based smart playlists and show folders.
- Monochrome app canvas with artwork colours, floating controls and Material 3 Expressive components.
- Validated file/Google Drive recovery backups, migration tests and Android CI.
- Internal [Material component catalog](android/design-catalog/README.md).

See [Android development notes](android/README.md), [offline reliability](docs/ANDROID_OFFLINE_RELIABILITY_2026_11_09.md) and [Pocket Casts integration/provenance](docs/ANDROID_POCKET_CASTS_UI_INTEGRATION.md).

## Third-party code

Selected Pocket Casts Android files are adapted under MPL 2.0. Exact adapted source, notices and license are bundled with the app and exportable from Settings → Open source licenses. Provenance is recorded in [the source manifest](android/pocketcasts-ui-source-manifest.json). Google Sans and Haze licenses are included alongside them.

UI, audio quality, extended background listening and physical low-end-device acceptance are manual checks. This repository contains the Android app and its supporting documentation.

Latest local verification: 389 host tests passed; lint zero errors (101 warnings); debug APK and unsigned release AAB built. All 17 Pocket Casts adapted-source files and notices match both packages.

Playback and bedtime implementation notes: [details](docs/ANDROID_POCKET_CASTS_PLAYBACK_2026_11_09.md). Remaining feature coverage: [Pocket Casts parity tracker](docs/ANDROID_POCKET_CASTS_PARITY.md).

Archive, retention and download management: [implementation and validation](docs/ANDROID_ARCHIVE_AND_DOWNLOAD_MANAGEMENT_2026_11_09.md).

# Android persistence implementation

Implemented 8 November 2026 against the existing Android app. Scope: transactional library persistence, background queue ownership, independent resume records, safe replacement restore and Android CI. Related: [audit](ANDROID_IOS_PARITY_AUDIT_2026_11_08.md) and [release plan](ANDROID_FIRST_RELEASE_PLAN.md).

## Changes

`BrinkStorage` introduces SQLite schema version 1 with a shared transaction boundary for catalog, local profile/preferences, progress, download metadata and playback state. A small typed `SharedPreferences` adapter preserves existing callers while making their writes participate in the same transaction. This uses Android's built-in SQLite API rather than introducing Room and an unrelated whole-app rewrite in the first batch. The existing JSON payloads remain behind the store boundary; this is not a normalized relational model or a performance overhaul.

Migration imports existing preferences and `catalog-v2.json` once, inside database creation, and retains the original inputs. Subsequent opens use the database. Catalog reads preserve damaged bytes and use a last-good snapshot when available; an unrecoverable catalog blocks ordinary library mutations and routes to recovery instead of silently loading starter content. Large records use bounded SQLite text reads to avoid a single oversized CursorWindow row.

`BrinkPlaybackStore` records current episode, remaining ordered queue and playback position. The service restores a paused timeline without preparing or streaming. Its checkpoints no longer depend on an activity. Automatic transitions atomically record the prior episode's completion and the new current/remaining queue. The ViewModel observes active playback and can edit only a detached queue before playback starts. It no longer rewrites an active queue from stale preference state.

`BrinkProgressPolicy` separates permanent per-episode resume positions from the latest 500 history entries. Legacy history seeds the resume map. Replay and marking an episode unplayed reset its anchor and completion state. Clearing recent history retains independent resumes/completion while resetting the displayed listening total. Progress decoding fails closed on malformed data rather than treating it as an empty store.

Both file import and Drive download now stage a validated replacement preview. Confirmation is required before any library replacement. A restore saves one previous-library recovery point and updates the catalog, profile/preferences, progress and playback snapshot in one SQLite transaction. A failed/interrupted transaction rolls back. Success and failure both rebuild playback paused from committed state. Library Backup exposes recovery of the previous library, also behind confirmation. Recovery validates catalog/progress/playback before committing, and keeps the replaced generation as the next recovery point.

Portable backups retain format version 1 with optional resume and playback sections; legacy backups remain readable. Legacy current-item reconstruction excludes episode IDs absent from the restored catalog, including excluded local-audio history. Imported media bytes remain device-local. DownloadManager IDs are tied to an installation token stored in the existing system-backup-excluded preferences; a transferred database invalidates IDs from a different installation without discarding the network-policy preference. Drive credentials remain outside the library database.

## CI

[Android checks](../.github/workflows/android.yml) runs for Android/workflow/root-instruction changes and manual dispatch. It uses JDK 21, SDK 37 and Build Tools 36.0.0, validates the wrapper and runs debug compilation, JVM tests, lint and unsigned release-bundle generation. Actions are pinned to commit SHAs. Reports are retained on failure; development artifacts are retained on success. No signing secrets, publishing, emulator or UI suites are involved.

The workflow was validated locally as YAML; its equivalent Gradle commands passed locally. A hosted GitHub Actions execution has not been triggered or observed in this task.

## Verification

Final command:

```sh
JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home' \
  android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease
```

Result: successful. **58 tests across nine suites, zero failures/errors. Lint: 59 warnings, zero errors.** Warnings include existing toolchain/dependency/API/style notices and deliberate synchronous persistence suggestions; they are not represented as a warning-free result. The release AAB is unsigned and is not a distributable production release.

New host-side tests exercise typed migration with retained legacy inputs, reopening without reimport, exceptions after each replacement boundary, transaction rollback and listener isolation, recovery/recovery-validation rollback, damaged catalog handling, large Unicode records, more than 500 durable resumes, marking unplayed/replay, device-specific download identity, background transition persistence/rollback, detached queue ownership and old/new backup playback reconstruction. Robolectric tests use a plain Application and instantiate no Brink activity, service, UI or player. They test store contracts, not actual audio-engine callback ordering or acoustic behavior.

At the user's explicit request, the final debug APK was installed with `adb install -r` on the connected **Pixel 7**, preserving app data. Launching `club.cred.brink/.MainActivity` returned **Status: ok**, and the app process was alive. This establishes installation and launch only; extended playback, process-death, restore interaction, real Drive recovery and device migration remain manual acceptance work.

No iOS simulator, Android emulator, XCUITest or other UI test suites were run. No iOS application files or unrelated working-tree changes were modified by this implementation.

## Remaining scope

The next offline milestone still needs source re-resolution for episodes downloaded after enqueue and missing-file reconciliation. Feed alias/move identity, playlist replacement confirmation, broader discovery/knowledge work, production signing, live Drive authorization and full device acceptance remain in the release plan. This batch does not establish complete milestone or iOS parity.

# Brief: finish Google sign-in and cross-device sync for Brink Android

Written 28 Nov 2026 for another agent picking this up. Read it all before acting.

## Goal

Turn on verified Google sign-in and live library sync between devices for the Brink Android app
(`android/`, package `club.cred.brink`, branch `codex/android-foundation`).

Four pieces are missing:

1. A **Web** OAuth client ID in Google Cloud.
2. That ID in the Android build.
3. The same ID on the Brink sync server (Cloudflare Worker `brink-sync`).
4. The server's Google routes and database tables in production.

## What already works (verified on a Pixel 7, 27–28 Nov)

- **Device-only Google sign-in.** Builds without a Web client ID sign in through `AuthorizationClient` and Google's
  userinfo endpoint. This covers the account picker, name, email and avatar, staying signed in across restarts, and
  clear messages for cancel, no account, no network and missing Play services. No server trusts this identity, so
  sync stays off.
- **Google Drive backup.**
  - Back up now saved a real library of 37 shows and 18,216 episodes in about 45 s: 2.5 MB, gzip-compressed.
  - Restore from Drive lists it.
  - Automatic backups run about 15 min after a change, plus once a day. Drive keeps the 3 newest plus one per day
    for 7 days.
- **Committed vs not:** the sign-in and backup work is committed in `b414f44`. Still uncommitted in the shared
  checkout are `BrinkCatalogStore.forEachOwnedEpisode`, its use in `BrinkBackupSnapshot.writeSnapshot`, and one test
  in `BrinkSeasonStorageTest`. That change fixes backups failing with "Backup contains duplicate episode IDs" when a
  feed is followed twice. Don't revert it.

## Part 1: create the Web OAuth client (needs Google Cloud console access)

This must be done in the **same project** as the existing Android client.

- Project: `future-mystery-447509-g1` (number `1043029872848`).
- Existing client: **Brink Android Debug**, ID `1043029872848-l9jfs8t06o5ol2nbikf16qo4qavecjmr.apps.googleusercontent.com`.
- Google Auth app: **Brink**, External audience, publishing status **Testing**.

Steps:

1. Open <https://console.cloud.google.com/auth/clients?project=future-mystery-447509-g1>. Confirm the list shows
   **Brink Android Debug**, so you know you're in the right project.
2. Click **+ Create client**.
3. Application type: **Web application**. Android sign-in through Credential Manager needs a Web client ID as the
   token audience.
4. Name: `Brink Sync Web`.
5. Leave **Authorized JavaScript origins** and **Authorized redirect URIs** empty.
6. Click **Create**.
7. Copy the **Client ID** only. It ends in `.apps.googleusercontent.com`.

Rules:

- Do **not** copy, download, store or send the client secret. Brink never uses it.
- Do not edit or delete other clients, scopes, test users or branding.
- Do not publish the consent screen.
- The owner signs in themselves. Never type passwords or verification codes.
- Report back the Client ID. It's public configuration and is fine to put in docs or chat.

## Part 2: wire it up

### 2a. Android build

- `android/app/build.gradle.kts` reads the Gradle property `brinkGoogleSyncClientId`, or the environment variable
  `BRINK_GOOGLE_SYNC_CLIENT_ID`, into `BuildConfig.GOOGLE_SYNC_CLIENT_ID`.
- Put it in `~/.gradle/gradle.properties`, as `brinkGoogleSyncClientId=<client id>`, or wherever the owner prefers.
- With it set, `BrinkGoogleSyncClient.available` is true. Sign-in then switches to Credential Manager plus the
  server's challenge, and sync is scheduled.
- Build with:

  ```sh
  JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew \
    -Dorg.gradle.jvmargs=-Xmx4g -Pkotlin.daemon.jvmargs=-Xmx4g --max-workers=2 :app:assembleDebug
  ```

- Unit tests: `:app:testDebugUnitTest`, with the same flags. Pipes can hide a gradlew failure, so check the exit code.

### 2b. Sync server (production, shared with the iPhone app)

**STOP before any step here and get the owner's explicit go-ahead.** Production `brink-sync` and its `brink_sync`
D1 database also serve the iPhone app. The last deploy was 10 Nov 2026, 15:50 UTC. Deploying now also ships every
`Backend/sync` commit since then, including:

- `22c9743f6` rotate rejected scheduled feeds
- `4f798f009` / `50d1fb681` / `1bb2aa6e5` per-feed storage contract and wire checks
- `418fe8ec5` Apple token hardening and account deletion
- `9d07197e3` link iPhone and Android libraries

`1dfb30b2c`, purchase restoration (dated 9 Nov), may also be undeployed. Check against the deployed version first.

Source: `~/Documents/ProjectBrink/Backend/sync`. `README.md` there has a section "Android Google library sync".
Wrangler is signed in on this Mac.

1. **Check first:**
   - `pnpm install`, then the typecheck and the vitest suite. Last run: typecheck OK, 90/90 tests passing.
   - Check production tables. On 27 Nov production had the `0004` table `android_apple_sign_ins`, but not the
     `0005`/`0006` tables.
2. **Add the audience** to `wrangler.toml` `[vars]`: `GOOGLE_SYNC_CLIENT_IDS = "<client id>"`. It's
   comma-separated and public, read in `src/google-sync.ts`.
3. **Apply the migrations to production, in order**, only after confirming which are missing:
   `migrations/0005_google_sync.sql`, then `migrations/0006_linked_library.sql`. Use
   `wrangler d1 execute brink_sync --remote --file …`.
4. **Deploy** with `wrangler deploy`.
5. **Verify** on `https://brink-sync.oletigowtham8803.workers.dev`:
   - `/health` returns 200.
   - `POST /v1/auth/google/challenge` no longer returns `404 not_found`. It returned 404 on 26–27 Nov.

### 2c. Try it on the phone

- **Phone:** Pixel 7, adb serial `2A231FDH2004TJ`. Its Wi-Fi is an iPhone hotspot, so USB drops often; reconnect
  with `adb mdns services` and `adb connect <ip:port>`.
- **Before testing:**
  - Install a **debug** build; the `benchmark` build has no `run-as`.
  - Snapshot app data with
    `run-as club.cred.brink cp -a databases shared_prefs no_backup files brink-test-backup/`.
  - Keep the owner's downloads. Restore the data when done.
- **The owner signs in themselves.** Their real account is connected to Drive, so never sign out without asking.
  Signing out revokes the grant.
- **Ask before changing device settings.**
- **Hotspot limit:** "Wi-Fi only" (on by default) requires an unmetered network, and the hotspot is metered. So
  automatic backup and sync won't run there unless the owner turns Wi-Fi only off or marks the network unmetered.
  Since 29 Nov, Sync now, Back up now and signing in under "Google library sync" go ahead on a metered network anyway,
  and the Sign in with Google button shows there too.
- **First sync:** tap Back up now just before signing in. The first sync merges with the newest Drive backup and
  has no baseline, so lists are combined (things removed since that backup return) and that backup's values win.

## How often sync runs once enabled (from `BrinkGoogleSync.kt`)

- **Sending:**
  - when the app goes to the background (`MainActivity.onStop` calls `syncSoon`)
  - every 2 min while the app is open, or every 15 s while a change is waiting; paused while playing
  - every 15 min in the background through WorkManager, on unmetered Wi-Fi with battery not low
- **Receiving:** another device's changes are applied only while Brink is open and not playing. The background
  worker never replaces the library.
- **Size:** each sync uploads the whole library, about 2.5 MB compressed for this one, not just the change. Sync
  keeps 6 versions.

## Repo rules

- Follow `AGENTS.md`:
  - entry-level, low-memory Android phones are a release requirement
  - monochrome chrome; no `largeHeap`
  - no iOS simulator or UI-test runs
- The checkout at `~/Documents/brink-android` is shared with other agents. Never stage, revert, stash or commit their
  edits, and don't switch branches. Verify in an isolated copy (rsync of `android/`) or a worktree.
- Don't commit or push unless the owner asks.
- Other one-time owner tasks:
  - add every extra Google account as a test user while the consent screen is in Testing
  - before a Play release, create an Android OAuth client with the Play App Signing SHA-1, in the same project

## Key files

- `android/app/src/main/java/club/cred/brink/BrinkGoogleAccount.kt`: sign-in, both flows, error messages
- `BrinkGoogleSync.kt`, `BrinkGoogleSyncClient.kt`: sync scheduling, server client
- `BrinkDriveBackup.kt`, `BrinkDriveClient.kt`, `BrinkDriveViewModel.kt`: Drive backup, retention, Back up now
- `BrinkBackupSnapshot.kt`, `BrinkPreparedBackup.kt`, `BrinkBackupJson.kt`: snapshot, staging and validation, gzip
- `docs/ANDROID_GOOGLE_PRODUCTION_SETUP.md`, `android/README.md` ("Google sign-in and library sync")

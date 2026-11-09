# Brink Android — performance audit (9 Nov 2026)

Read-only code audit of the Android app. Nothing was built, profiled or run on a device. The cost of each finding is estimated from reading the code. Confirm it with Perfetto, Macrobenchmark or Layout Inspector on an R8 build on a real low-end phone before and after each fix.

Paths are under `android/app/src/main/java/club/cred/brink/` unless shown otherwise.
Findings marked **✔** were checked against the source by hand during this audit. The rest come from the code read but were not checked line by line.

---

## The short version

Most of the cost comes from one pattern: **a 2-second progress tick that fans out across the whole app**.

```
Service ticker (2 s) ──► rewrite whole brink-progress JSON (~14 full decodes)
        │                         │
        │                         ├─► "revision" listener ► download automation reconcile + WorkManager enqueue
        │                         ├─► "revision" listener ► retention maintenance run
        │                         └─► service progressListener ► re-snapshot
        ▼
ViewModel 500 ms poll ──► new BrinkState (positionMs, history, resumes …)
        │
        └─► BrinkTheme rebuilds lambdas in staticCompositionLocalOf ► entire UI tree recomposes, no skipping
```

Fixing the first four items below removes most of the CPU, garbage-collection, disk and recomposition load during playback. Everything else is a smaller multiplier.

---

## Tier 1 — biggest wins (do first)

### 1. Stop the whole app recomposing about twice a second ✔
- **`BrinkTheme.kt:63-66`**
  - `feedback` and the `LocalBrinkHaptic` lambda are new objects on every pass.
  - Both are provided through `staticCompositionLocalOf` (`BrinkHaptics.kt:9`, `BrinkTheme.kt:15`). When a static local changes, everything underneath it is invalidated.
  - `monochromeColors()`, `brinkTypography()` and `Shapes()` are also rebuilt on every pass without `remember`.
- **`BrinkViewModel.kt:47, 531`**
  - `positionMs` is part of the single `BrinkState`.
  - `syncPlayer()` runs every 500 ms and creates a new state object each time.
  - About 59 composables take `state: BrinkState`, including `EpisodeRow`, the Inbox cards and the Up Next rows. With strong skipping, a new instance means they all re-run.
- **Fix:**
  - `BrinkTheme`: build the lambdas with `remember(view)` plus `rememberUpdatedState(state.haptics)`. Use `remember(dark)` for colours, and make typography and shapes top-level `val`s.
  - Move position, duration and buffering into their own `StateFlow`. Read it only in player and mini-player leaves, via `() -> Long` lambdas or `graphicsLayer`/`drawBehind`.
  - Give rows small immutable UI models instead of the whole `state`.
  - Expose the queue as a `Set` for `id in queue` checks.

### 2. Make the progress checkpoint cheap ✔
- **`BrinkStorage.kt:343`**: `values()` does `if (Thread.holdsLock(lock)) decodeDocument()`.
  - Every getter call inside a transaction re-reads the whole record from SQLite, in 100k-character chunks, and JSON-parses it.
  - `commit()` (`:375-387`) then re-reads it, deep-copies it via `JSONObject(old.toString())`, compares every key with `toString()`, and re-serializes the whole document.
- **`BrinkPlaybackService.kt:163-165`**: the ticker checkpoints every 2 s.
  - Each checkpoint makes about 14 full decodes of `brink-progress`.
  - It also rewrites the whole `playback` record, which holds the full queue.
  - `resumes` and `completed` are never pruned, so the cost grows with how long the app has been used.
- **`BrinkPlaybackSettings.kt:62-93`**: `snapshot()` makes about 33 getter calls, which means about 33 full decodes of `brink-native`.
- **Fix:**
  - Quick win: memoize the decoded map per family per transaction, update it on in-transaction writes, and drop the deep copy.
  - Proper fix: a `progress(episode_id PK, position, listened, at, completed)` SQLite table with a one-row upsert. History becomes `ORDER BY at LIMIT 500`.
  - Keep the live position in a tiny record. Fold it into history on pause, seek, transition, or about every 30 s.
  - Raise the playing checkpoint to about 10 s; event checkpoints already cover pause, seek and transition.
  - Don't rewrite the queue when it hasn't changed.

### 3. Stop `revision` waking background automation ✔
- **`BrinkDownloadAutomation.kt:88`** and **`BrinkRetentionWorker.kt:33`** both listen for the `revision` key on `brink-progress`.
  - That key changes on every 2 s checkpoint, so each one runs a download reconcile.
  - Each reconcile constructs `BrinkDownloads`, whose `init` writes `download-owner`. It also decodes the show preferences and calls `enqueueUniquePeriodicWork(UPDATE)`, which is a WorkManager database transaction.
  - With any automation enabled, the immediate worker runs about once a minute *during playback*. That means up to 10 HEAD probes plus 4 feed refreshes.
- **Fix:**
  - Remove `revision` from both listeners and trigger only on domain events (episode completed, download finished, settings changed).
  - Write `download-owner` only when it changes.
  - Use `KEEP`, or enqueue only when settings change.

### 4. Replace the 500 ms ViewModel poll with listeners ✔
- **`BrinkViewModel.kt:193-204`** runs for the ViewModel's whole lifetime, on Main, including in the background.
  - Every 500 ms it calls `syncPlayer`, `readProgress`, `readBookmarks`, `readArchiveState`, `deletePlayedFiles`, `readRuntimeSettings` (about 33 lookups and several JSON parses) and `readExternalEdits`.
  - Every 2 s it also calls `readBackgroundCatalogUpdates` and `pollDownloads`. The download poll makes one DownloadManager query plus a `getUriForDownloadedFile` binder call per finished download.
- **Fix:**
  - `notifyChanges` already posts listener callbacks to Main, so drive the reads from those.
  - Keep any remaining polling inside `repeatOnLifecycle(STARTED)`.
  - Poll downloads only while one is active, with `ACTION_DOWNLOAD_COMPLETE` as backup, and cache the URIs of finished downloads.

### 5. Turn on R8 and add a baseline profile ✔
- **`android/app/build.gradle.kts:25`**: `isMinifyEnabled = false`, and there is no `isShrinkResources`, `profileinstaller` or baseline profile.
  - Compose and Material3 rely on R8 optimisation. Without it, startup, first scroll and first sheet open all run unoptimised and JIT-compiled code.
  - `material-icons-extended` is shipped in full, though only about 23 icons are imported. The debug APK is 33 MB.
- **Fix:**
  - Set `isMinifyEnabled = true` and `isShrinkResources = true`, with keep rules for reflection, Media3 and the `BrinkWebBridge` rule that already exists.
  - Add the `androidx.baselineprofile` plugin and a Macrobenchmark module covering: cold start, Home scroll, carousel swipe, player open, Up Next drag, show page scroll.
  - Judge performance only on R8 builds.

### 6. Fix the "constrained device" test so the low-end fallbacks actually apply ✔
- **`BrinkDeviceProfile.kt:15`**: `constrained = lowRam || memoryClassMb <= 128`.
  - `isLowRamDevice` is essentially true only on Android Go.
  - Many 2–3 GB phones report a `memoryClass` of 192–256 MB.
  - So the phones this app targets still get carousel blur, player glow, the wavy progress animation, Haze, and the larger image cache.
- **Fix:** also mark a device constrained when either of these holds:
  - `MemoryInfo.totalMem` is 4 GB or less.
  - `Build.VERSION.MEDIA_PERFORMANCE_CLASS == 0` (API 31+).

---

## Tier 2 — significant, targeted

| # | Area | Where | Problem | Fix |
|---|---|---|---|---|
| 7 | Catalog reload | `BrinkCatalogStore.kt:153-196`, `BrinkViewModel.kt:1264-1398` | Any background feed refresh triggers a full `load()`: per episode, about 3 queries, 2 SHA-256 digests and a JSON parse. `save` clears `cached`, so Refresh all / OPML import costs O(shows × library) while holding the global lock | Patch only the changed show in state and index. Detect unchanged shows by `idVersion`. Longer term, keep only show headers in state and page episodes |
| 8 | Auto browse | `BrinkPlaybackService.kt:1014-1022`, `BrinkAutoBrowseRepository.kt:184-245` | Every play, pause or buffering change calls `notifyChildrenChanged` for up to 32 nodes. Each reload does full decodes and reads 128 previews, re-parsing a show document that can hold 500k characters | Notify only on timeline changes, only for `upnext`/`recent`, with a debounce. Cache show headers per request |
| 9 | Episode advance | `BrinkPersistenceExecutor.kt:10`, `BrinkPlaybackService.kt:1061-1079` | On auto-advance the player pauses until `persistence.advance` runs on the single shared thread, which may be busy with a feed refresh, retention run or Auto load | Seek using the in-memory `persistence.cached` resume position and persist afterwards. Give playback writes their own lane |
| 10 | Show paging | `BrinkShowEpisodeQuery.kt:58-138` | Each 40-row page rescans every preview of the show (about 6,000 reads for a 2,000-episode show) | Keep a compact per-show key table in SQLite with `ORDER BY` and keyset paging |
| 11 | Inbox colour | `BrinkInboxHome.kt:281`, `BrinkPlayerPalette.kt:53-92` | Every card that scrolls in triggers a second Coil decode (`allowHardware(false)`, different cache key) and 4,096 `getPixel` calls into a boxed `Map` | Compute the colour once per show at feed ingest and store it on `Show`. Use `getPixels` into an `IntArray`. Skip on constrained devices |
| 12 | Full-screen pages | `BrinkFullScreen.kt:33`, `BrinkPlayer.kt:278` | The player, episode page and nested Up Next are each a separate `Dialog` window, so every open allocates a new window and surface | Render the player as an in-window overlay (`AnimatedVisibility`/`offset {}` plus `BackHandler`) |
| 13 | Three feed workers | `BrinkShowUpdatesWorker.kt:99`, `BrinkAutoQueueWorker.kt:129`, `BrinkDownloadAutomation.kt:141` | Release alerts, auto-queue and auto-download each fetch the same feeds on their own schedule, through two different refresh paths | One refresh worker that emits a release event all three consume |
| 14 | Buffering | `BrinkPlaybackBuffering.kt:9` ✔ | Streaming buffer is 15 s minimum / 30 s maximum, so the radio wakes about every 15 s | 60 s minimum / 120–180 s maximum, keeping the 2 MB byte cap on constrained devices |
| 15 | Search index | `BrinkSearchPolicy.kt:63-85` | Never released, and its `source` field keeps the previous library graph alive after a reload | Clear it when leaving Search and in `onTrimMemory`, and store ids and tokens only. Longer term, SQLite FTS |
| 16 | Feed parse peak | `BrinkFeedParser.kt:250-263`, `BrinkRepository.kt:123-137` | Every item keeps a description of up to 500k characters plus notes HTML until the end of the parse. The episode list is then copied 3 times. `clean()` runs 7 `replace` calls and 2 regexes per item | Stream each finished item into `ShowWriter` and keep only previews |

## Tier 3 — smaller cleanups

- **Idle timers** (`BrinkPlaybackService.kt:93-98, 163`, `BrinkSleepTimerController.kt:57-68`) ✔: three timers keep running while paused — the chapter-skip tick every 300 ms, the checkpoint ticker every 2 s and the sleep tick every 1 s.
  - Run them only while playing.
  - Schedule chapter skips with `player.createMessage().setPosition(boundary)` instead of polling.
- **Widget** (`BrinkPlayerWidgetProvider.kt:89-109`): re-sends a roughly 100 KB bitmap every 15 s, even with the screen off. Use `partiallyUpdateAppWidget` for progress only, and skip updates while the screen is off.
- **Data-source open** (`BrinkMediaSourceResolver.kt:31-48`): every seek or retry makes 3 cross-process calls (query, `getUriForDownloadedFile`, `openAssetFileDescriptor`). Cache the result per (episode, download revision).
- **Android Auto artwork** (`BrinkAutoArtworkProvider.kt:20-62`): PNG at quality 100 with a bitmap cache of only 2 entries. Use an LRU of encoded JPEG/WebP bytes and about 16 bitmaps.
- **"Cache whole episode"** (`BrinkPlaybackContinuity.kt:250-290`): the worker streams the same URL as the player, so bytes can be downloaded twice. Disable it on constrained devices, or prefetch only ahead of the playhead.
- **Session getters** (`BrinkPlaybackService.kt:960-971, 616-629`): `getSeekBack/ForwardIncrement` and `refreshMediaButtons` rebuild the settings snapshot on every Media3 query. Cache the values and invalidate them in `preferenceListener`.
- **Carousel blur** (`BrinkInboxHome.kt:139-145`): creates a new `BlurEffect` every frame. Quantize the radius to 3–4 cached steps; on constrained devices use alpha/scale instead.
- **Swipe rows** (`BrinkEpisodeSwipe.kt:76`): reads `state.offset` during composition, so the row recomposes every drag frame. Use `derivedStateOf` for side and threshold, and `remember` the action list.
- **Lazy lists**: Inbox, Search, Downloads, Up Next and the Library list have no `contentType`. Add one. Only compose `DropdownMenu`s when they are open.
- **Derived lists recomputed in composition** (`BrinkInboxHome.kt:47-52`, `BrinkLibraryScreen.kt:44-47`): these re-run every 2 s because `history`/`resumes` change. Compute them in the ViewModel instead.
- **`BrinkArtworkIdentity.kt:15`** ✔: compiles a `Regex` and parses a `URI` twice on every player recomposition. Hoist the Regex to a constant.
- **Startup**:
  - `BrinkStorage.initialize` opens SQLite on Main (`BrinkApplication.kt:25`). Then a spinner shows until the extras ViewModel has loaded. Use `core-splashscreen` with `setKeepOnScreenCondition`.
  - The five `install()` calls rerun on every process start, including widget and download broadcasts. Guard them with a settings fingerprint.
- **Fonts** (`BrinkTypography.kt`): there are 8 families × 7 weights over one 3.7 MB variable TTF, and each new pair creates a `Typeface` synchronously on first draw.
  - Subset the font (Latin; the axes in use) to well under 1 MB.
  - Cut the tiers on constrained devices.
- **Bundled JPGs** (`res/drawable-nodpi`, 1.2 MB in total): convert to WebP at display size.
- **Bulk archive** (`BrinkViewModel.kt:384-394`, `BrinkArchiveStore.kt`): writes a queue-history snapshot and commits a revision per id. Batch them.
- **Backup export** (`BrinkBackupSnapshot.kt:25-50`): holds the global storage lock for the whole export and loads the full graph just to check that migration ran.
- **Dead code**: `fetchNewsFeed` / `parseNewsFeed` / `brinkNewsSources` (`BrinkExtrasViewModel.kt`), `PocketPlayerControls`, `EpisodeRail`. The extras profile reload (`BrinkExtrasViewModel.kt:96-98`) still decodes the legacy `savedArticles` blob through `prefs.all`.

---

## Simplifications that also speed things up

1. **One progress table, observed by everyone.** It replaces service checkpoints, the JSON progress document, the ViewModel revision poll and the three `revision` listeners.
2. **One event bus for domain changes** (completed, downloaded, followed, settings). It replaces polling plus key-sniffing preference listeners.
3. **One feed-refresh worker** in place of three.
4. **Split `BrinkState`** into slow library/settings state, fast playback state, and per-screen UI models. This also makes the 2,000-line `BrinkViewModel` easier to break up.
5. **The player as an overlay, not a Dialog.**

## Already done well (don't undo)

- Preview and body records are split, and rich notes load on demand.
- The feed parser is bounded SAX with conditional GET.
- Unchanged rows aren't rewritten.
- Reads are chunked around CursorWindow limits.
- Draw-phase reads are used for the backdrop, chrome, carousel and Up Next drag.
- Coil uses auto-sized hardware bitmaps with bounded caches.
- Lists are paged and keyed.
- DownloadManager concurrency is capped at 1–2.
- Unique workers have constraints, batching and throttles.
- Widget and Auto artwork is capped at 256 px.
- There is no `largeHeap`, and the main-thread monitor is debug-only.

## Suggested order

1. Finding 1 (theme lambdas and position split) and finding 5 (R8 plus baseline profile). These are the largest visible-smoothness gains and are low risk.
2. Finding 3 (drop `revision` listeners) and the per-transaction memo in finding 2. Small diffs with large CPU and battery wins.
3. Finding 4 (poll to listeners), finding 6 (device profile), finding 14 (buffer) and the idle timers.
4. Structural: the progress table, catalog patching, show key table and the player overlay.

Measure each step with a Macrobenchmark `FrameTimingMetric` and a Perfetto CPU/alloc trace on an R8 build. Report physical low-end-device validation separately from host tests and Pixel checks.

---

## Status update — fixes landed (uncommitted)

- **Finding 1 — fixed.**
  - The `BrinkTheme` callbacks keep the same object between passes, and colours, typography and shapes are cached.
  - Playback position moved out of `BrinkState` into `playbackPosition` / `LocalBrinkPlaybackPosition`, and is read only in leaves or draw lambdas.
- **Finding 2 — quick win done.**
  - Decoded preference documents are memoized per transaction, and `commit()` diffs decoded maps.
  - The committed map is reused after a write, and `BrinkProgress` caches its decoded snapshot by content.
  - `BrinkProgressDeferral` holds back position-only changes to the playing episode.
  - **Not done:** the SQLite progress table.
- **Finding 3 — fixed.** Download automation and retention react to `completed`, not `revision`.

---

## Second pass (9 Nov 2026) — screens the first pass covered lightly, plus new parity-session code

Read-only. The items marked ✔ were checked against the source by hand.

### Screens

| # | Sev | Where | Problem | Fix |
|---|---|---|---|---|
| S1 | High ✔ | `BrinkScreens.kt:74-76` | Results become empty on every keystroke until the background job finishes, so every row is torn down and rebuilt | Keep showing the previous `derived.results` while the new ones compute |
| S2 | High ✔ | `BrinkScreens.kt:148-158` | `results()` is composed twice: in the page `LazyColumn` and inside `ExpandedFullScreenSearchBar` | When the bar is expanded, the base list shows only the input item |
| S3 | High | `BrinkSearchPolicy.kt:63-86` | Index of normalized title, show title and description plus a word `HashSet` per episode (tens of MB for a large library). Never cleared, rebuilt on any `state.shows` change, and search restarts mid-typing when the catalog updates | Drop the per-episode word sets; clear the index on `stopSearch` and `onTrimMemory`; rebuild only changed shows |
| S4 | High ✔ | `BrinkShowEpisodePresentation.kt:37-49` | Any membership change (like, complete, download finished) makes a new `token`, which sets `pages = empty` and `requestedPages = 1`, so the list collapses to page 1 | Key only on the sets the active filter uses; re-query the loaded pages in the background and swap them in at once |
| S5 | High/Med ✔ | `BrinkPlaylists.kt:280-286` | "Add episodes": flattens and sorts the whole library on main per keystroke; `existing` is not remembered | Debounce, compute on `Default`, take a bounded top 100 |
| S6 | Med | `BrinkPlaylists.kt:97-115` | Playlist detail `produceState` resets to `null` (spinner) on every change. Manual playlists scan the whole library | Keep the old value until new data arrives; look up manual ids directly |
| S7 | Med | `BrinkBookmarksScreen.kt:28` | `flatMap` + `associateBy` over the whole library on main | Load previews only for bookmarked ids, off main |
| S8 | Med | `BrinkComponents.kt:117,160`, `BrinkUpNext.kt:178-190` | `id in state.queue` (List) per row; `order.indexOf` ×4 per Up Next row on every drag step | `queueSet` / a positions map built once |
| S9 | Med | `BrinkShowPageActions.kt:21-23` | The "Download all" list re-sorts the whole show every 2 s while downloads run, even when the menu is closed | Compute it on demand |
| S10 | Low/Med | `BrinkUpNext.kt:59`, `BrinkDownloadsScreen.kt:34-105` | Previews are reloaded on any catalog change; the download counts and sorts are redone every 2 s | id → episode cache; one counting pass inside `remember` |
| S11 | Low | `BrinkLibraryScreen.kt:156-160`, `BrinkPlaylists.kt:254`, `BrinkShowSettings.kt:123` | Unremembered sort plus `indexOf` (O(n²)); a new `filter` list keeps invalidating `remember`; a second collector of the whole `model.state` | Small local fixes |
| S12 | Suspected | `BrinkButtonGroups.kt:17-51` | Full `ButtonGroup` (overflow, `animateWidth`, menus) in every list row | A plain `Row` with connected shapes, as `BrinkShowSettings.kt:67` already does |
| S13 | Suspected | `BrinkShowNotes.kt:79` | Notes of up to 200k characters in one `Text` item | Split by paragraph into lazy items, off main |

### New parity-session code (uncommitted)

| # | Sev | Where | Problem | Fix |
|---|---|---|---|---|
| N1 | High ✔ | `BrinkShareUi.kt:36,54-55` | The sheet reads the live position at the top, so the link changes each second and ZXing re-encodes a 720×720 QR code (about 4 MB of garbage per second while open). `BrinkClipEditor:81` does the same top-level read | Capture the position once per page open; encode at module size and scale with `FilterQuality.None` |
| N2 | Med-High | `BrinkPlaybackService.kt:86-99` | The chapter-skip tick reposts every 300 ms, including while paused | Arm it only while playing; schedule it for the next skip boundary |
| N3 | Med | `BrinkPlaybackService.kt:85,109-121` | The chapter-skip reload reads full notes and may fetch chapters over the network inside the service; the listener ignores the key | Store `[start, end]` ranges in the skip record; filter the listener to the current episode |
| N4 | Med | `BrinkListeningStats.kt:113-159` | Every 30 s (and on every pause) it parses, folds and re-encodes a stats document of up to about 50 KB on the shared writer | Coalesce deltas; cache the decoded stats in the recorder; flush every 2–5 min plus on pause/transition; split out `yearEpisodeIds` |
| N5 | Med | `BrinkPlaybackService.kt:~945-961`, `BrinkPlaybackContinuity.kt:45-49` | The pause marker rewrites the whole `brink-native` document (playlists, liked, followed, library settings) twice per pause/play cycle | A tiny dedicated family, or fold it into the pause checkpoint; skip unchanged writes |
| N6 | Med ✔ | `MainActivity.kt:63`, `BrinkIntegrations.kt:37-55` | Engage publishes on every `onStop`: progress snapshot, sort and preview reads on the shared writer, plus a Play `isServiceAvailable` IPC with no dedupe | Read on IO; hash the candidates and skip if unchanged; cache "unavailable" for about 24 h |
| N7 | Med | `BrinkPlaybackContinuity.kt:275-285` | The whole-episode cache worker reads every byte from 0 and re-downloads ranges the player holds locks on | Media3 `CacheWriter` |
| N8 | Low-Med | `BrinkPlaybackService.kt:621-627,1025,1132` | Copies the whole `liked` set and takes about a 40-read settings snapshot on main per player event and notification update | Cache both in fields, refreshed by `preferenceListener` |
| N9 | Low | `BrinkIntegrations.kt:87-95`, `BrinkViewModel` share/recap | The review check makes a writer hop and a `getPackageInfo` call on every `onStart`. Share cards are PNG at quality 100 and land in the shared Coil memory cache | Check in memory once per process; JPEG/WebP at about 90 with the memory cache disabled |
| N10 | Low | `BrinkViewModel.kt:653, 212` | An extra `mutableState.update` per 500 ms tick; `deletePlayedFiles` scans every tick | Merge into one update; gate on `completed` changes |

---

## Status update 2 — more fixes landed (uncommitted)

### Fixed
- **Finding 5 (R8):** release builds now use `isMinifyEnabled` and `isShrinkResources`.
  - The release APK is 7.7 MB; the debug APK is 32 MB.
  - Smoke-tested on the Pixel 7: launch, media session with custom actions, play and pause, no crashes.
  - Not exercised on the device: downloads, widgets, workers, Android Auto.
- **Finding 6:** `BrinkDeviceProfile` also treats total RAM under 4.5 GiB as constrained.
- **Tier 3 idle timers:** the 2 s checkpoint ticker and the 300 ms chapter-skip tick run only while playing.
- **Second-pass screen issues:**
  - S1, S2, S3, S4 were fixed in the previous round.
  - S5 add-episodes sheet: debounced, off main, stable top-K.
  - S6 playlist detail keeps its rows while it re-evaluates.
  - S7 Bookmarks maps only bookmarked episodes.
  - S8 `BrinkState.queueSet`, and Up Next uses a position map.
  - S9 "Download all" is keyed on download ids.
  - S10 Downloads counts in one pass. Preview reload on catalog changes is unchanged.
  - S11 custom-order sheet, smart show picker and show-settings sheet. The sheet now takes its values from the caller.
- **New-code items N1, N6, N9:** fixed by the parity session. It also fixed the stats flush (N4).

### Still open
- **SQLite progress table:** needs a data migration, and progress readers sit in the backup and download files.
- **App baseline profile:** needs a `baselineprofile` module plus device generation.
- **Tier 2:** items 7–13, 15 and 16.
- **N2–N3:** the chapter-skip boundary scheduling and reload.
- **N5:** the pause marker.
- **N7:** `CacheWriter`.
- **N8:** cached settings in the service.
- **S12–S13:** suspected issues, still to profile.
- **Remaining Tier 3 items.**

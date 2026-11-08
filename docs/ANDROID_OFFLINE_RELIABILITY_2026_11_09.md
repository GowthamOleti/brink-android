# Android playback and offline listening

Implemented scope: playback recovery, bounded read-through audio caching, opt-in automatic downloads and conservative cleanup. This does not implement the remaining sync, folders, smart playlists, bulk actions or connected-device roadmap.

## User controls and defaults

- Show settings → Download new episodes: off by default. Enabling establishes a publish-time baseline and does not fetch the historical catalogue for download.
- Settings → Offline listening → Download Up Next automatically: off by default.
- Automatic downloads on Wi-Fi only: on by default. Uses Android's unmetered classification; respects Data Saver. Manual downloads retain their separate mobile-data preference.
- Per-show automatic download limit: 1, 3 (default) or 5. Changing the limit keeps existing files.
- Clean up played automatic downloads: off by default. Eligible copies must have been observed completed at least 24 hours earlier. Current playback, Up Next, likes, bookmarks and manual downloads are protected. Cleanup never removes episode records, completion state or saved moments.
- Explicit removal suppresses automatic requeue. Requesting an existing automatic copy manually promotes it to retained manual ownership. Imported audio is never part of automatic cleanup.

## Playback and cache

The service retains durable queue/resume/replay ownership. Streaming starts after 250ms of playable audio, with a separate 2s rebuffer recovery threshold. Encoded buffer allocation targets are 2MiB on constrained devices and 4MiB otherwise, with ongoing streaming duration bounds of 15–30s. Startup still depends on publisher connection/seek latency; a universally instantaneous network start is not claimed.

A process-singleton Media3 cache initializes only on a loader thread. The dedicated cache directory uses LRU eviction, 32MiB on constrained devices and 128MiB otherwise, 2MiB fragments and a 128MiB free-space reserve. Local files and completed downloads bypass it. Playback never waits for a locked cache span. Cache read/open failures cause subsequent retries to bypass cache; low storage/write failures stop caching without stopping audio. No whole-episode prefetch or speculative background audio reads are added.

Physical cache identity hashes the durable episode ID and canonical publisher URL. Canonical MediaItems and resume IDs are unchanged. Signed redirect URLs are not written to cache metadata. Pocket Casts' length validation discards stale partial cache when a publisher's media length changes. Same-URL, same-length content changes cannot be detected by length alone. Cache bytes are disposable and are not an offline-completion guarantee. The cache index and cache data are excluded from OS backup.

Pocket Casts retry classification stops permanent HTTP/auth/missing-file failures and uses bounded backoff for temporary failures. Debug builds retain request-to-audio timing without episode/URL logging.

## Bounded automation

Independent WorkManager maintenance does not require notification permission. It processes at most four show feeds and ten size probes per pass. Network requests are serial, cancellable and off the persistence writer. Automatic transfer concurrency is one on constrained devices and two otherwise. Unknown-size and over-150MiB enclosures remain available through manual Download but are skipped by automation.

Automatic admission reserves the larger of actual and promised bytes: 512MiB constrained / 2GiB normal, plus free-space reserves. These are admission budgets; DownloadManager cannot impose a hard transfer cap when a publisher changes the body after a size probe. Failed/missing transfers consume no future quota. Changing Wi-Fi policy applies to new requests; existing OS transfers retain their original constraint.

Completion/queue/progress events coalesce into a bounded wakeup, including a delayed wakeup inside the throttle window. Cleanup can run without connectivity. Background catalogue changes are observed by revision, so downloads/new releases can appear without reloading on every playback tick.

All download mutations acquire storage then the process-wide download-operation lock. Restore epochs reject stale enqueue/deletion actions. Live playback protection closes the gap before a durable checkpoint. Restore resets automatic ownership conservatively, retaining existing copies rather than treating them as deletable imported ownership.

## Reused source and acceptance

Pocket Casts Android revision `154161cf16c31208406043d6fcf6c0188cb13bc8`: cached-length validation, retry classification/backoff and automatic candidate selection. Adapted files retain MPL 2.0 headers and are bundled byte-for-byte with the APK/AAB; source paths/hashes are recorded in `android/pocketcasts-ui-source-manifest.json`.

Host verification covers real cache/range reuse, LRU eviction, local-source bypass, low-storage/write/read failures, signed redirect metadata, changed media length, cache lock contention, replay/resume persistence, automatic ownership/promotion, explicit removal, concurrent lock order, quota failure recovery, candidate bounds and cleanup protection.

No simulator or automated UI verification is run. Physical entry-level phone memory/battery, publisher tap-to-audio latency, interrupted transfer/network transitions and extended background/process-death acceptance remain manual device checks.

Final integrated verification: **291 host tests passed** with zero failures/errors; lint **zero errors, 79 warnings**. Debug APK and unsigned release AAB built. All 11 MPL-covered adapted source files matched the compiled APK/AAB asset bytes. Update installed with data retained and opened on the physical Pixel 7; observed startup log had no fatal/OOM/ANR entries. No UI suite, simulator or physical low-end-device acceptance was run. Newly introduced lint advisories concern explicit committed preference edits and conservative usable-space checks; no lint baseline/suppression was added.

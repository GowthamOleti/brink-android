# Paired watch sync and private phone downloads

Implemented on 10 November 2026. This supersedes the earlier statements that watch
progress stays local and phone downloads cannot be copied. Real phone/watch pairing,
Bluetooth audio, background scheduling and low-memory hardware acceptance are still
unverified. No emulator, simulator, app UI suite, install or launch was run.

## Automatic progress synchronization

The phone and watch use a separate, bounded v2 paired-device request path:
`/brink/wear/v2/peer`, capability `brink_phone_peer_v2`. The existing v1 remote and
browse protocol is retained. Both installed apps must have matching package names
and signing certificates. No Brink account server or new backend is involved.

The watch persists an outbox for its five saved episodes: replica identity, sequence,
cumulative actual listening time, acknowledged counters and the last phone baseline.
Sync runs after progress edits, foreground/reconnection events, and a 15-minute
WorkManager fallback. Android scheduling can defer it; this is eventual synchronization,
not a continuous live link. Automatic sync can be disabled; Sync now remains available.

The phone serializes changes through its playback service's ordered writer. Its
progress and replay ledger commit in one SQLite transaction. Retried or lost replies
cannot double-count listening. Acknowledgements remain indexed rows instead of being
evicted after a fixed number of saves. New local watch progress survives an older response.
An active phone episode defers writes. Restore generations, playback/timeline/seek
intent guards and per-save replicas prevent stale requests from replacing newer state.
A non-backed-up installation identity also fences an Android system restore/device transfer.
Paired checkpoints write changed progress rows rather than copying the portable JSON
progress document. Listening received later is attributed at ingestion time on the phone;
this does not reconstruct historical offline listening dates.

Independent forward progress merges to the furthest position. Concurrent rewind/replay,
unknown baselines and restored phone libraries require **Keep watch** or **Use phone**.
Sync does not start playback. A currently playing watch episode is protected from remote
position changes. Removed phone episodes leave the watch's saved copy intact.

This synchronizes saved watch episode metadata, position, completion and listening time.
It does not replicate the phone's entire subscription/playlist library onto the watch.
Those collections remain available through the existing paged paired-phone browser.

## Private download transfer

Saving an episode can first copy its existing phone download, including imported/private
audio. The watch sends a saved episode ID, never an arbitrary file path or source URL.
The phone resolves its own imported-audio directory or an ownership-verified successful
DownloadManager receipt. Restore/ownership and file fingerprints are rechecked.

SHA-256 identifies the source. The watch streams 32 KiB chunks to a replica-specific
partial file, resumes that file after interruption, and verifies the entire digest before
making it playable. A changed source discards the mismatched partial. Removed/resaved
episodes get different partial filenames, preventing a stale worker from touching the
new copy. Transfers yield after 32 MiB or two minutes and continue in a new worker.
No phone file is deleted. Public HTTPS publisher downloads remain a fallback; private
partials are never appended to separately fetched publisher bytes.

Storage remains capped at five episodes, 400 MiB per file and 1.2 GiB total, with a
256 MiB free-space reserve. Private transfers require the phone copy to exist and the
paired phone to be reachable. RPC and source failures retain resumable work where safe;
actual worker cancellation propagates. Older phone builds use the existing public
download behavior.

## Host verification

Phone, watch and protocol tests cover replay/lost acknowledgements, cumulative listening,
transaction rollback, active-phone deferral, generation conflicts, no invented listening
history, incremental persistence/reopen, in-flight watch edits, stale replicas, conflict
choices and v1 index/partial migration. Fake-phone file tests exercise exact chunking,
interruption/reopen, changed sources, corrupt bytes, wrong episode/offset, removal and
resave during a transfer, yielding and final publication. Protocol tests cover framing,
UTF-8, malformed data, payload limits and forward/rewind merge rules.

These are host tests, not evidence of Google Play Services pairing, a physical low-end
phone, watch radio performance or UI acceptance. Complete language coverage also remains
open; existing translations are still partial.

Phone source tests read actual local-file bytes and reject outside paths and symlinks.
Robolectric's zero-size `fstat(FileDescriptor)` boundary is replaced with a test stat adapter;
Android's native descriptor behavior still needs hardware validation.

Final verification: **948 passing host tests** (894 phone, 36 watch, 18 protocol),
zero failures/errors/skips. Debug lint passed for all four targets with zero errors:
phone 210 warnings/one hint, Wear 19 warnings, Automotive 212 warnings/one hint and
TV 215 warnings/one hint. Phone, Wear, Automotive and TV debug APKs built; phone and
Wear release AABs built as unsigned compilation checks. The phone/watch APK certificates
match the registered debug SHA-1. All 39 MPL source files match their compiled inputs
byte for byte inside the phone APK/AAB and Automotive/TV APKs. Production signing and
physical low-end phone/watch validation remain pending.

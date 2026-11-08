# Archive, retention and download management

Pocket Casts reference: Android revision `154161cf16c31208406043d6fcf6c0188cb13bc8`. Adapted eligibility/admission code retains MPL 2.0 notices. Exact compiled modified sources are bundled in APK and AAB, with original paths and hashes in `android/pocketcasts-ui-source-manifest.json`.

## Archive behavior

Archive is independent of listened status. Confirming Archive hides the episode from Home, the default show list and default smart-playlist results, removes its pending Up Next entry and removes its downloaded copy. The current episode is kept. Imported audio is excluded. History, saved position, likes, bookmarks and manual playlist membership remain intact. Archived items have an explicit row label; a show's Archived filter and smart playlists' Include archived option provide access.

Unarchive restores visibility without downloading or queuing. Explicit playback, enqueue and manual download also unarchive an episode. Unarchiving records recent interaction and exempts that episode from the episode-count limit until it is explicitly archived again. A fresh completion can make it eligible for played retention again.

Bulk selection retains its 100-item cap. Whole-show Archive all played and Unarchive all cover every saved catalogue ID in streaming groups of 32, independently of filters/rendered pages. Completed groups remain committed if the operation is interrupted.

Archive state uses per-episode records, paged identity indexes and a cached membership revision. Changes never rewrite episode bodies or the whole catalogue. File deletion has a durable pending marker so temporary playback protection or DownloadManager failure cannot silently lose the cleanup request. Unarchive clears that marker. External file deletion cannot be rolled back with SQLite; completed status/moments remain safe if a later operation fails.

## Retention controls

Global settings start at Never for existing and new installations. Played choices are Never, After playing, 24 hours, 2 days and 1 week. Inactive choices are Never, 24 hours, 2 days, 1 week, 2 weeks, 30 days and 90 days. Shows can inherit or override each rule and retain their newest 1, 2, 5 or 10 episodes. Limits use publication ordering; inactivity uses observed addition/play/download/archive interaction dates, never publication age.

Automatic rules always protect current playback, Up Next, bookmarks and imported files. Likes are protected unless Include liked episodes is enabled. Newly observed or restored records get a conservative fresh inactivity baseline. Unarchive prevents immediate reapplication of the same played-completion event; delayed played retention grants a fresh interaction window.

Maintenance prioritizes recent completions and rotates bounded catalogue/show scans. It visits at most 128 lightweight previews, creates at most 32 archives and attempts at most 16 deferred deletions per pass. Exact newest-N sets are built incrementally across passes. Protected/nonmatching prefixes cannot starve other shows. Disabled rules do not create catalogue activity records or schedule recurring work. Background wakeups coalesce; Android may defer maintenance. This is not a promise of exact wall-clock deletion.

The earlier **Clean up played automatic downloads** remains separate: it only removes automatic-owned copies after a 24-hour completion grace, preserving manual copies and saved/protected items; it does not archive episodes.

## Download management

Downloads now offers Stop active downloads, Clear failed entries, Retry failed downloads, Remove played downloads and Remove all completed offline copies. Destructive actions show scope/count/size before execution. Completion-copy removal preserves files used by current playback or Up Next. Stopping a pending/running transfer does not remove its episode or listening state. Retry is explicit and promotes the request to manual ownership; failed automatic requests do not enter an uncontrolled retry loop.

Waiting for Wi-Fi offers an explicit Download now override with mobile-data confirmation; Android Data Saver still applies. This does not change the global network preference. Ownership and waiting-for-slot state are visible. Android's system paused state is not presented as an app-controlled Pause/Resume feature.

New requests share one actual OS transfer slot on constrained devices and two otherwise. Manual overflow waits in a durable FIFO queue containing only bounded identity/title/source metadata, not descriptions, chapters or full episodes. It is capped at 1,000 requests and 1 MiB. Existing transfers admitted by an older app are not forcibly restarted. Completion, installation, a successor wakeup and foreground recovery drain free slots. Cancellation suppresses automatic requeue.

Automation has a master switch, charging-only option, separate unmetered policy, limits 1/2/3/5/10 globally and per show, optional newest-episode download on follow, and opt-in manual/smart playlist sources. Playlist selection uses qualified IDs and bounded 128-preview windows; it never materializes a whole rich catalogue. Automatic admission rechecks archive/played/source membership, capacity, byte budget and free space, and performs no more than ten publisher size probes per pass. Unknown-size/oversized audio stays available through manual Download. Existing downloads remain when limits change.

## Backup and validation

The portable v1 format adds optional archive/retention and automation settings. It validates episode/show/playlist references and strict enum/flag/limit types before restore. Archive export omits observed-only activity records and device deletion ownership. Restore gives activity timers a fresh baseline; active/pending transfers and DownloadManager IDs do not transfer. Old backups reset these optional settings to conservative defaults. Recovery snapshots continue to include transactional local state.

Host tests cover archive/played independence, unarchive protection, metadata/membership revisions, sparse export and restore, archive rules and exclusions, bounded maintenance/fairness, recent completion priority, download FIFO/admission/drain, ownership, retry/cancel/delete, strict codecs, smart results before top-K/counting, and portable reference validation.

No simulator or automated UI verification was run. Physical entry-level memory, battery/OEM background limits, interrupted downloads and network transitions remain manual acceptance checks. Pixel installation/startup checks do not substitute for low-end-device validation.

Final local checks: **389 host tests passed**, zero failures/errors/skips; lint **zero errors, 101 warnings**. Debug APK and unsigned release AAB built. All **17** adapted source files and notices matched both packages byte-for-byte. No lint suppression or baseline was added. New advisories primarily concern explicit committed preference edits used by transactional persistence.

Installed with existing data retained and launched on the physical Pixel 7. Observed startup logs contained no fatal exception, OOM or ANR entries. No UI interactions or automated UI checks were performed.

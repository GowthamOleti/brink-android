# Autonomous Android parity implementation plan

User authorization: keep auditing and adding Pocket Casts Android features/settings without routine user involvement. Goal remains active. Do not claim all-feature parity from a UI inventory alone. Read `AGENTS.md` and the root agent handoff first.

## Current integrated wave

- OPML export: Profile → Library; SAF Save file, Unicode/signed URL roundtrip, bounded streaming headers and cancellation/restore fences.
- Active transcript: bounded player viewport, genuine publisher JSON/VTT word timestamps, transcript-only40ms position sampling, cache-v2 refresh with offline legacy fallback, find/count/next/previous with off-main capped search and exact prose offsets.
- Queue history: device-local16-snapshot ID-only ring, paged payloads, copy-on-write banks, no capture per playback tick, explicit remove/reorder/bulk-remove/replace hooks, clear/history browser. Restore resolves IDs off-main, preserves current engine item/position/play intent, uses an own-UID MediaSession command and checks timeline/intent/restore/history/cold-playback revisions. Existing/large queues never silently truncated; oversize metadata fails before changing the queue.
- Player behaviour: keep screen awake, auto-open player toggle, speed-adjusted remaining display; additive strict persistence/backup and saved-sheet draft support.
- Player pill contrast: explicit contrast-derived ink in checked/unchecked states; brighter chromatic secondary colours.

All current source edits must remain frozen during integrated lint. See latest receipt in root handoff before installing/committing.

## Next wave: automatic Up Next

### Q1 — pure admission/merge policy

Owner: independent worker; new `BrinkAutoQueuePolicy.kt` and tests.

Types: mode Off/Next/Last; global pending limit default100; immutable token/generation/sequence/showId/episodeId/mode/acceptedAt command; batch <=32; merge result pending IDs/handled tokens/added IDs.

Invariants: current item never changes; existing IDs retain manual order; Next group inserts in acceptance order rather than reversed repeated-prepend; Last group appends; full or already-over-limit queue receives no automatic additions and loses no existing/manual IDs. Exclude completed/archive/unfollowed/unavailable. Full admission is terminal, not a surprise backlog refill later.

### Q2 — durable rules/ledger/mailbox

Owner: independent worker; new `BrinkAutoQueueStore.kt` and tests.

Mutations use existing ordered worker and `BrinkStorage.transaction`. Persist a UUID mailbox/library generation (the in-memory restore epoch is not a process-stable identifier). Rules may be portable; baselines and pending commands stay device-local. Modes per show, one global cap; first enable/re-enable establishes baseline on the first successful refresh and must not queue cached/history backlog. Equal-date release IDs require a bounded boundary ledger.

APIs: settings/mode/setMode/setLimit; atomic baselineAndEnqueue; readBatch(limit32); commitSnapshotAndAck(snapshot,generation,EXACT handled tokens,epoch); drainCold(epoch); clearForReplacement.

Mailbox <=128commands /256KiB, bounded records. Disabling/unfollowing removes undrained commands only. A full mailbox stops admission without growing memory. Expose a committed revision through a small stored-preference listener family for service wakeup; never write the active queue in a worker.

### Q3 — bounded WorkManager feed discovery

Owner: independent worker; new `BrinkAutoQueueWorker.kt` and tests after Q1/Q2 APIs freeze.

Process <=4 opted-in followed shows per periodic run using a rotating cursor and existing conditional publisher requests. Independent of notification permission/bell/download settings: `BrinkShowUpdatesWorker` is notification-only and must not be reused unchanged. Ledger advancement and mailbox acceptance commit together; retries do not duplicate releases. No foreground service/controller startup to enqueue.

### Root integration — queue ownership and durability

Own existing App/Application/VM/Service/Persistence/Storage/Backup/UI contracts. Do not parallelize these shared files.

Live service observes/coalesces mailbox changes, captures timelineSerial/playIntentSerial/callback generation/current ID/epoch/pending IDs, resolves <=32 IDs off-main, and rechecks guards before applying only pending `addMediaItems` changes. No play/prepare/setMediaItems/current replacement.

**Critical acknowledgement rule:** pass the exact token list captured ON MAIN with the matching queue snapshot into both persistence `checkpoint()` and `advance()`. Save snapshot+ack in one transaction. Never let a persistence callback read a mutable global pending-ack list: an older queued checkpoint could acknowledge commands while saving the pre-add queue. Keep applied-unacknowledged tokens until a durable receipt.

Cold startup: transactionally merge+ack mailbox into saved pending queue before constructing the paused restore plan and before UI publishes detached queue state. Preserve saved current/position; no-current queue stays detached, no autoplay. Explicit Resume already supports detached queues. Clear mailbox/ledgers generation on replacement AND recovery; rebaseline portable rules.

Tests: notification denied, enable baseline, failed fetch, duplicate retries, future/unknown dates, boundaries, all exclusions, next/last ordering/caps, snapshot+ack rollback, old checkpoint cannot acknowledge later commands, crash windows, manual removal not resurrected, cold queue-only remains paused, restoration fences and process restart.

## Next independent wave: show display/sorting

### G1 — exact preview-only paged query and settings

New `BrinkShowEpisodeQuery.kt`, `BrinkShowDisplaySettings.kt`, tests. Six sorts: newest/oldest/title A–Z/Z–A/shortest/longest. Groupings None/Downloaded/Unplayed/Season/Liked. Grouping partitions rather than filters; fixed group priority and unknown metadata last in either sort direction. Existing Episodes/In progress/Liked/Completed tabs still determine eligibility.

Use `BrinkCatalogStore.showPreviewPage` (<=128rows), NEVER `episode()`/`forEachEpisode()` rich bodies. Off-main cancellable full saved-show preview scan with a bounded top40 heap after a keyset cursor, not sorting the first128 then claiming global order. Cursor binds query/generation. Invalidate from downloaded membership, not download byte ticks. No additional whole-show rich graph.

Root wires global defaults, per-show override and Apply to existing. `null` override inherits. Existing Newest/Oldest remains compatible. Avoid per-show commits serializing the entire preference family repeatedly; use bounded batch or generation-based override records.

### G2 — additive season metadata

After ownership assignment: append optional `Episode.seasonNumber`, preserve positional constructors, capture only direct iTunes `season` with namespace check/64char budget/positive integer. Add to full/preview codecs and strict optional backup validation. Existing JSON records permit additive metadata; no whole-catalog migration/schema bump. Backup snapshots already stream raw records.

Tests: six comparator/tie modes, unknown metadata, every group, >128 exact ordering,40-row paging without gaps/duplicates, cancellation/stale cursors, no rich loader, RSS/Atom season/malformed/missing, old catalogue and backup roundtrip.

## Later dependency chains

- Shared episode destination → strict typed notification episode target/inbound links; tap opens correct episode without autoplay, unique PendingIntent identities.
- Passage mapper → transcript quote bookmark/share (target captured episode, never whichever episode is current after async work).
- Download repair inventory → location authority → journaled SAF storage moves, preserving source until durable verified destination.
- Existing Brink sync Worker transport/auth/identity/outbox → current supported iOS adapters → unfinished iOS adapters and authority gates. Public endpoint verified healthy: `https://brink-sync.oletigowtham8803.workers.dev`; Android Apple Services ID/web redirect setup still unavailable. User answered “no idea”; do not keep asking routine questions. Existing Worker accepts only native audience `gow.ProjectBrink`.
- Cast options/default receiver → single local/remote ownership abstraction → transfer/reconnect/queue/timer policy; no second player.
- Additive media MIME/type → service-owned video surface → audio-only/PiP/lifecycle.
- Sharing cards/clips, listening stats, customization, integrations and companion clients follow the expanded root handoff inventory.

Pocket Casts source-only feature flags do not establish production availability. AI/generated transcript/chapters/chat and hosted catalogue/sync need Brink-owned service equivalents. Do not reuse Pocket Casts private credentials, accounts or hosted service access.

## Wave-two integration notes

AQ1–AQ5 and G1/G2 are implemented; final package/lint receipt belongs in the root handoff. The next source packet is actionable notification episode destinations (N1), whose contract is documented there. Preserve the ongoing parity goal.

Additional follow-ups found during integration:
- Upstream automatic queue overflow has both STOP_ADDING and ONLY_ADD_TO_TOP. The current implementation deliberately supports non-destructive Stop adding only. Do not call overflow-setting parity complete.
- Consolidate opt-in queue discovery, notification discovery and download refresh behind a coordinated per-feed request pipeline. Current independent workers have bounded schedules, but can still duplicate publisher requests.
- RSS input is SAX/response-bounded, but retains parsed episode bodies until fetch completion. A later staged-record pipeline should commit validated publisher batches without retaining the whole returned rich feed. Do not replace this with a silent episode-count cutoff or increase heap size. Entry-level hardware profiling is still required.
- Show queries use bounded input/selection heaps and lightweight result pages. Measure very long scrolling sessions; native paged result eviction is a follow-up if retained preview windows grow materially.
- Explicit cold playback resolves saved queue IDs strictly and off-main. Keep its queue-intent fence alongside play-intent/timeline/epoch/revision fences when changing it; a concurrent detached edit must not be lost at the ownership switch.

## N1 — episode notification destinations

Implemented and under final checks: strict explicit OPEN_EPISODE action with ID-only payload and digest URI identity; per-episode immutable PendingIntents, per-show string notification tags, saved pending request codec, shared Home/notification details destination with saved ID/visit token. A new target invalidates an older dialog dismissal. Load exactly one local preview on IO; defer through loading/restore, retain failed-load requests for recovery or explicit Cancel, show unknown target instead of substituting current playback. No launch-time play/prepare/network calls. Notifications refresh through the existing bounded identity-safe saved-show API. Header-only checks replace full saved-preview graph reads.

Host contracts cover stable/distinct PendingIntent identity, Unicode IDs, malformed/extra payload rejection, saved consumed/newest target semantics, unchanged playback, one-target preview lookup, missing/wrong destination, cancellation/source invalidation. Manual cold/warm notification taps and rotation remain acceptance work; no automated UI tests.

## R1 — Fix downloads (implemented; current validation receipt in handoff)

Source inspected: pinned upstream `modules/services/repositories/.../download/FixDownloadsWorker.kt` and Brink `BrinkDownloads.kt`. Upstream scans expected episode files, repairs stored paths, samples progress instead of notifying per record, and uses unique WorkManager work. Reuse relevant source with MPL obligations where actually adapted.

Brink now has a bounded, explicit reconciliation workflow. DownloadManager IDs are installation-owned; do not relink arbitrary files or foreign OS IDs just because a filename matches. Derive expected owned paths from the existing SHA-256 episode filename, inspect <=32 IDs/files per batch, keep all metadata/OS/file IO off main, support cancellation/resume/restore and report checked/repaired/missing/skipped counts. Recheck current/pending playback protection before mutation. Preserve valid files and active transfers; do not turn repair into Delete all or silently redownload everything.

First establish completion/ownership authority and recovered-file representation. Existing `snapshot()` already marks missing completed files as failed, but offers no path reconciliation. A direct file repair must also be represented in playback lookup/removal/UI without pretending an arbitrary file is a valid DownloadManager row. Keep source audio/cache identity unchanged; retain source until a replacement is durable. Add interrupted-run, missing OS row, missing/read-protected file, active/protected transfer, restore-epoch and stale-ownership tests. Storage destination/move remains a dependent packet.

N1 playback integration: explicit plays prime a bounded preview cache; external/Auto active IDs outside the visible index trigger one targeted worker lookup. Keep cache/source and current-item fences, no rich detail bodies, and derive the engine queue by current media ID while metadata loads.

R1 contracts implemented: device-only per-record CopyStore, conservative completion authority, bounded durable inventory, unique resumable worker, native session tombstone, transactional repair+cursor, protected recovered-file removal, sampled validation, Settings/Downloads sheet. Current OS-owned IDs must be queried alongside cached inventory IDs; a newly active transfer can otherwise be overwritten. Propagate writer-future CancellationException without turning a system stop into Failed. Call ensureActive before the initial invalidation branch as well. Source/cancel checks after writes must throw inside the outer SQL transaction.

Custom storage/move remains separate: generalize authority to granted document-tree URIs, stage/copy/verify with a durable move journal, switch pointers only after destination durability, and retain source until commit. Do not point existing file receipts at arbitrary URI strings or delete source files during partial moves. Existing file-only completion receipts are a foundation, not completed SAF storage parity.


## P03 — Up Next sort (implemented; receipt in root handoff)

Up Next offers date newest/oldest and duration shortest/longest remaining. Adapted pinned upstream comparator with MPL source packaging, stable current-order ties, unknown metadata last. Service command is own-UID/mode+epoch only. IO reads lightweight previews32 at a time and retains numeric sort keys; cancellation/library/history/timeline/intent fences reject stale work. Pending saved progress is rechecked before duration commits. Detached saved queue and history share one transaction/post-write fence. Active engine gets one pending-range replace without play/prepare/seek/current replacement; latest-snapshot checkpoint retry covers transient persistence failures.

Up Next no longer silently omits older/unloaded IDs. It renders50 ID rows, resolves only displayed metadata in32-record IO batches, supports Load more and explicit unavailable/retry rows. Long-press reorder is unchanged. Host database rollback/cancellation and real Media3 engine-state contracts are tested; UI, real READY audio continuity and low-end device acceptance remain manual.

Next root packet P06: inspect pinned upstream row-action Play/Download semantics, add strict portable default preference + native grouped settings, route common episode-row action through explicit download state while keeping row navigation and player controls consistent. Follow with P07 configured swipe-to-Next/Last using durable queue edits. Do not equate new switches with working flows.


## P06/P07 — common episode row actions (implemented; final receipt in handoff)

Global strict additive row-default/swipe enums are persisted and backed up; playback sheet drafts preserve them. Common list row primary rules adapt pinned upstream PlayButtonType, with transfer status mapping and local-source play fallback. Native M3 swipe uses transient state + epoch fence + one-commit latch and native reset motion; current episode protected; selection/busy/restore states disable it. Queue edits use existing ordered detached edits or service-owned active timeline; no per-frame persistence. Archive remains confirmed. Native source inspected at Material3 1.5.0-rc01; gesture acceptance manual.

P21 documents remaining context-specific multi-action trays, secondary queue/share/playlist actions and custom Inbox/Up Next coverage. Next P17 Up Next tap preference must inspect `tapOnUpNextShouldPlay` in UpNextAdapter/Fragment and preserve Brink’s long-press drag requirement. P11 long-press player menu (Mark played/Next episode) follows; use current ID/position capture and service timeline fences rather than acting on a newer item after a sheet opens.


## P17 — Up Next tap behavior (implemented)

Strict optional saved/backup/draft boolean defaults true. Main queue, collection route and full-player panel use the same pending row behavior; off invokes the canonical ID-targeted episode destination without autoplay. More provides both explicit actions. Preserve user-required long-press drag instead of copying upstream’s alternate long-press playback/details behavior. Corrected full build receipt in handoff.

## P11 — service ownership contract: Skip-forward long press (implemented)

Authoritative upstream: PlayerControls.kt82 passes onSkipForwardLongPress to PlayerViewModel.onSkipForwardLongClick; LongPressOptionsFragment opens LongPressOptionsPage with Mark played and conditional Next episode. PlayerViewModel.kt537–551 calls EpisodeManager.markAsPlayedBlocking or PlaybackManager.playNextInQueue. EpisodeManagerImpl.kt460 removes current, marks it completed and applies retention. PlaybackManager.kt1220 calls removeEpisode(current); removeEpisode.kt1434–1476 preserves whether audio was playing, removes current and loads the next item. Next alone does not mark the previous item completed. Earlier tracker’s Play/Pause trigger was incorrect.

Brink forwarding player deliberately maps seekToNext/seekToNextMediaItem to headphone/Auto seek controls (BrinkPlaybackService.kt539–540). Do NOT invoke those as an episode advance. Implement an own-UID MediaSession command, with service-owned target identity and real engine operation. No rich metadata/network read when opening the menu.

Recommended protocol: separate OPEN (immediate main-loop capture) and EXECUTE (ticket + enum only) commands. Keep at most one opaque service-local ticket, tied to session currentID, expected nextID, restore epoch, timeline/play-intent/seek/transition/callback generations. New capture replaces it; consuming is single-use; source change rejects it. UI holds returned ID/ticket rather than acting on whichever episode is current at click time. Reject extra/untyped payloads and external controller UIDs. A service-owned ticket avoids an episode changing away and back to the same ID while an old menu stays open.

Execute captures live engine current position/duration/play intent and pending IDs on main; pauses directly under advancing gate; submits ordered cancellable transactional persistence. Next saves previous resume without completion; Mark played explicitly completes previous. Both compute next resume/replay and show-intro on IO, preserve all remaining IDs, and atomically save next snapshot plus exactly captured automatic-queue receipt. Check epoch/source/cancellation before AND after writes so queued/stale work rolls back. Do not hold the SQL lock while waiting for main.

Main then rechecks ticket/source and applies to underlying ExoPlayer (not forwarding headphone player). Remove the prefix through current index, preserving future MediaItem objects; removing only the last current item can accidentally expose a previous engine window when no next exists. Empty Mark played clears current and never resumes old history. Preserve paused state; only resume captured playing intent if the user has not paused/changed media, seek or timer in the interim. Native transition/sleep-controller handling must remain active; inspect/manual-vs-completed timer semantics before implementing. On failed/stale IO clear gates, checkpoint the latest engine state and resume old audio only when the captured ownership/intent is still valid. Never apply old saved snapshot back over a newer session.

Native M3 icon buttons have no onLongClick parameter in1.5.0-rc01. Use verified native long-press arbitration (e.g. M3 TooltipBox action popover with accessible actions) or a properly consumed gesture; do not add a second clickable that fires both skip and long-press. Keep primary play styling/group geometry and low-memory behavior intact. UI surface should use native grouped setting/action rows and be accessible without a long press. No UI tests per AGENTS.

Meaningful host tests: typed commands/ticket one-shot and stale-away/back identity; wrong/extra payloads; already changed current/queue/intent/restore; actual SQLite next vs completed/no-next/replay/intro behavior; rollback after cancellation/source revocation; writer delayed behind controlled latch; exact automatic receipts; real ExoPlayer prefix removal preserves future identity and paused intent without network/prepare, no previous-window resurrection. Physical READY audio continuity, sleep, long-press/keyboard/RTL remain manual acceptance. P11 implementation and validation receipts are in the root handoff.


P11 final architecture: one service-local OPEN/EXECUTE ticket, own-UID callback routing, independent strict command codec/authority/store/engine helper; native M3 persistent TooltipBox actions with overflow/accessibility access. Compound progress now decodes/writes once through the existing transactional BrinkProgress.update. Next preview only, all tail IDs retained. Service consumes prefix through current, preserves play/pause intent, handles sleep end once for explicit completion, and checkpoints latest engine on rejected work. See root handoff for tests and manual acceptance limits.

Next P12 must inspect authoritative Settings.MediaNotificationControls and actual media-session handler, then implement ordered/portable settings + native grouped editor + concrete supported CommandButtons/commands. Pinned MediaActionsPage/ViewModel shows custom-action visibility, chooseCount3 priority and nextPreviousTrackSkipButtons. UI preview names five actions Archive/Mark played/Next episode/Speed/Star. This is source inventory, not proof of all production/OEM button slots. Inspect Media3 1.11.1 official source/reference for setMediaButtonPreferences/custom action slots. Do not expose P11 menu/queue-history/restore authority to car UIDs; whitelist only supported trusted control actions. Maintain single audio owner, off-main durable writes, source/epoch fences, chapter/timer/headphone behavior and notification compatibility on old Android.

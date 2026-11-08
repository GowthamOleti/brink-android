# Android collections and bulk actions

## Implemented experience

- Bulk episode selection from show pages, Downloads, Liked/History/Files, manual/smart playlists and Up Next. Enter via Select or an episode's long press/menu; Up Next retains long-press reorder outside explicit selection mode.
- Select shown is explicitly limited to 100 episode IDs. Fixed selection controls remain above scrolling content. Actions: play next, queue last, remove from Up Next, download, remove downloaded copies, mark played/unplayed, like/unlike and add to a manual playlist. Download removal confirms and keeps playing/queued copies.
- Smart playlists save rules, not computed memberships. Scope: followed shows, optional chosen shows/folder, unplayed/in-progress/completed, downloaded/not downloaded, liked, duration range and release-date window. Sort newest/oldest/shortest/longest. Unknown date/duration metadata is excluded when its constraint applies. Missing folder scopes match nothing.
- Smart/manual list presentation pages in groups of 50 up to an explicit 1,000-result display limit. Playback prepares at most the first 100 and confirms replacement of existing Up Next. Individual episode play retains the existing navigation flow.
- Library folders support create, rename, move shows, reorder folders, All/Unfiled/folder filtering and grid/list layouts. A show belongs to at most one folder. Deleting a folder leaves its shows and files intact. Folders referenced by smart playlists must first be removed from those playlist rules.

## Engineering and persistence

Collection entities are stored as separate SHA-keyed records with a small ordered generation manifest. Unchanged entity rows are not rewritten. Combined collection metadata is limited to 500 entities and 1MiB, rejected explicitly rather than silently truncated. Optional folders/smartPlaylists arrays extend v1 backups; older replacement backups clear these new fields. Validation covers identities, names, numeric/enumerated rule types and references. Portable export does not broaden local-file-only rules into all-shows rules. Restore/recovery/rollback operate through the existing transaction boundary.

Smart queries run on Default with cooperative cancellation. A single-pass priority queue retains only the bounded top K preview references and counts matches. Rich notes and media are not loaded. Playback position and transfer progress maps normalize to stable membership sets off-main; advancing position/bytes alone does not rescan the catalogue. Relative-date queries use a coarse minute refresh. Library sorting is remembered against catalogue/follow/folder changes, not playback ticks.

Bulk commands capture at most 100 IDs, validate against the current preview index and guard restore epochs. Played-status changes use one progress write/revision while preserving listening totals and history. Likes/manual memberships use one checked write per batch. Queue changes preserve current playback rather than replacing the active item. Download actions are serial, yield between chunks and report updated/skipped counts. Partial external DownloadManager effects are not hidden behind a transaction spanning the whole batch.

## Pocket Casts reuse

Pinned Android revision: `154161cf16c31208406043d6fcf6c0188cb13bc8`.

Adaptations: FolderManagerImpl.kt → PocketCastsFolderPolicy.kt; SmartRules.kt → PocketCastsSmartRules.kt; MultiSelectHelper.kt → PocketCastsSelectionPolicy.kt. Exact upstream paths/hashes are in the source manifest. Modified MPL sources, notices and license are included in APK/AAB and exportable from Settings.

## Acceptance

Host tests cover combined smart rules, date/duration boundaries, downloaded/completed precedence, stable paging/order, cancellation and a generated 100,000-episode scan with bounded output; collection codecs, per-entity writes, deletion/recovery/rollback and backup references; ordered/capped selection, queue merge and single-write bulk progress.

Simulator/UI verification is not run. Visual selection flows, native playback during queue edits, restore while a batch is pending, background downloading and physical low-end memory/battery performance remain manual device acceptance.

Final verification: **322 host tests passed**, zero failures/errors. Lint: **zero errors, 81 warnings**. Debug APK and unsigned release AAB built successfully in both the original project and the independent Android checkout. Exact adapted-source packaging is verified separately before publication. No simulator/UI suite or physical entry-level-phone acceptance was run.

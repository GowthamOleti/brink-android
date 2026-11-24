# Pocket Casts parity tracker

Reference: pinned open-source Android revision `154161cf16c31208406043d6fcf6c0188cb13bc8`. This tracker describes implemented areas and remaining engineering scope; an area marked partial does not imply full parity with every upstream edge case or service.

| Area | Brink status | Remaining work |
| --- | --- | --- |
| Playback/session recovery | Implemented core | Device stress tests for audio focus, interrupted streams, process death and OEM power limits |
| Streaming disk cache | Implemented bounded read-through cache | Measure hit rate and cold-start timing across slow networks |
| Automatic downloads/cleanup | Implemented show/queue/playlist/follow sources, charging/network controls, bounded queue and management actions | Custom storage destination/move and broader refresh/data policies; explicit verified-file repair is now implemented; user pause/resume not confirmed as upstream parity |
| Bulk actions | Implemented bounded selection, whole-show listened/archive actions | Remaining upstream contextual shortcuts |
| Folders and smart playlists | Implemented local collections/rules | More filter dimensions and sync; six show sorts/five groups implemented |
| Playback effects/settings | Implemented speed, trim levels, voice boost, show overrides, skips and headphone actions | Real-device audio/remote regression matrix; upstream time-saved reporting |
| Bedtime | Implemented presets, custom/count timers, fade, extension, restart, auto restart and shake | Screen-off/OEM sensor and boundary stress testing |
| Bookmarks | Implemented episode sheet, notes, timestamp seeks and headphone capture | Cloud sync and additional bookmark sharing/export workflows |
| Chapters/transcripts/show notes | Implemented core parsing, artwork and player display | Broader publisher-format fixtures and all upstream transcript interactions |
| Up Next | Implemented durable queue, long-press reorder, bulk operations, automatic per-show Next/Last rules and queue history | Remaining queue sorting/shortcuts and cloud behavior; queue history/restore now implemented |
| Search/discovery | Implemented Brink search and discovery | Upstream catalogue breadth, recommendations and account-backed discovery |
| Show controls | Implemented follow, priority, notifications, listened/archive status and global/show retention | Remaining upstream show preferences |
| Import/export | Implemented Brink backup/recovery and OPML subscription import | Broader external migration formats; OPML export now implemented |
| Accounts and cross-device sync | Missing | Identity, conflict resolution, playback/collection sync and backend service |
| Cast | Missing | Route discovery, remote playback, recovery and queue synchronization |
| Android Auto / Automotive | Implemented bounded MediaLibraryService browsing, local search/voice and shared playback | DHU/real-car validation, exact global search/sort indexes and Automotive distribution acceptance |
| Widgets and shortcuts | Implemented compact/wide widgets, static/dynamic/pinned shortcuts and event-driven refresh | Launcher/TalkBack/resize and physical low-end acceptance |
| Wear OS / TV / desktop / web | Missing | Separate clients and shared synchronization |
| Video and local file workflows | Partial local files | Video playback, PiP, audio/video switching and full file-management parity |
| Statistics and listening history | Partial local totals/history | Detailed reports, time-saved statistics and synchronization |
| Notifications/accessibility/localization | Partial | Full upstream interaction, TalkBack, large-text and language matrix |

Archive, retention and download-management implementation details are in `ANDROID_ARCHIVE_AND_DOWNLOAD_MANAGEMENT_2026_11_09.md`. Remaining batches should validate the local behavior on entry-level hardware and add the service/device features above. Keep catalogue work off the main thread, ID queries paged, queues bounded and automatic network/storage work opt-in for low-end phones.

## Code audit — 9 November 2026

This is a source inspection of the current Android checkout, checked against Pocket Casts' official feature documentation. Implemented means a code path exists, not that every device/publisher case has passed acceptance. Latest full host verification before this audit: 451 tests passed; lint 0 errors / 130 warnings. No UI, real-car or entry-level hardware acceptance was performed.

### Confirmed gaps and current follow-ups

- **Live account sync:** Drive uploads/restores backup snapshots; it does not merge playback, subscriptions, queue, folders, playlists or bookmarks between Android and iOS. Requires Brink-owned identity/backend, durable incremental changes, tombstones and conflict rules. Pocket Casts source does not supply access to their hosted service.
- **Automatic Up Next rules:** Implemented: per-show Off/Play next/Play last, global cap, baseline without backlog, durable bounded mailbox and service-owned merge. Upstream ONLY_ADD_TO_TOP overflow behaviour remains a follow-up; current safe policy stops automatic admission at capacity and preserves the existing queue.
- **Google Cast:** No Cast sender/session/remote queue integration in dependencies, manifest or playback ownership. Bluetooth/system audio routing is separate.
- **Download controls:** Existing DownloadManager adapter supports bounded admission, retry/cancel/cleanup, waiting reasons and metered override. Custom storage/move and richer data/refresh preferences remain missing; verified offline-copy reconciliation is implemented. User pause/resume is not confirmed as a Pocket Casts feature and must not be counted as proven parity.
- **Search depth:** Directory search fetches up to 40 podcast matches for India; discovery has regional charts. Episode search works over saved catalogue previews, not a global episode directory. Car search is intentionally windowed. Active transcript search now supports count/next/previous with publisher timing.
- **Sharing and inbound links:** Player shares episode text + publisher/audio URL. No clip editor/export, timestamp-aware Brink share links or incoming HTTP app-link resolver in MainActivity's manifest filters.
- **Portability:** OPML import and Brink backup/Drive recovery exist; OPML subscription export is implemented. Local audio import exists; full video/PiP/audio-video switching and cloud file workflows do not.
- **Statistics:** Profile exposes total listening minutes/history; no detailed per-day/show reports or separately measured speed/silence time-saved reports.
- **Other clients:** No Wear OS, Android TV or dedicated Automotive application module. MediaLibraryService provides car integration groundwork, not proof of standalone Automotive distribution readiness. No Brink Android-connected web/desktop client sync.
- **Release coverage:** Most UI text remains inline English; no broad translation resources or dedicated adaptive tablet layout. TalkBack, large text, launcher resizing, screen-off/OEM behavior and physical low-memory acceptance remain unverified.

### Recommended implementation order

1. **Release confidence:** measure tap-to-audio latency, repeated show open/back behavior, long-library memory, interrupted playback, process death, offline restore and storage-full scenarios on an entry-level device. Validate car browse/resume and widget resizing separately. Keep operations paged and images sampled; do not raise heap limits.
2. **Finish local daily use:** finish automatic Up Next integration with deterministic insertion/deduplication and safe caps; actionable episode notifications are implemented; next finish storage reconciliation and the remaining media-control settings. Prefer one coordinated bounded feed-refresh pipeline for notifications/downloads/queue automation.
3. **Storage management:** add reconciliation/repair, storage destination and data-policy controls while retaining concurrency/storage limits and protecting current playback. User pause/resume is a potential Brink enhancement, not a verified upstream parity requirement.
4. **Largest product expansion:** design incremental Android/iOS sync against Brink's own service, then implement it; add Cast with explicit local/remote player ownership and recovery. These are independent projects, not small UI additions.
5. **Later expansion:** rich statistics, clips, video/PiP and companion clients after the phone release is stable.

Reference documentation: [Sync](https://support.pocketcasts.com/knowledge-base/pocket-casts-sync/), [Up Next](https://support.pocketcasts.com/knowledge-base/up-next-continuous-playback/), [Transcripts](https://support.pocketcasts.com/knowledge-base/episode-transcripts/), [Sharing](https://support.pocketcasts.com/knowledge-base/sharing-podcasts-and-episodes/), [OPML export](https://support.pocketcasts.com/knowledge-base/exporting-an-opml/), [Supported apps](https://support.pocketcasts.com/knowledge-base/apps/).

Expanded source-backed feature inventory and agent handoff: [ANDROID_AGENT_HANDOFF_2026_11_09.md](../ANDROID_AGENT_HANDOFF_2026_11_09.md). This supersedes earlier broad or speculative gap wording.

Validated wave-one additions: OPML export, active transcript find/next/previous and publisher word timing, queue history/restore, player awake/auto-open/adjusted-time preferences. Latest host suite508 passed; lint0errors/130warnings; debug+release bundles built. See root handoff for limitations and next packets.

Validated wave-two additions: preview-only exact six-sort/five-group show queries, global/per-show display settings, iTunes season metadata, automatic queue rules/worker/service ownership, identity-safe incremental refresh and portable settings. 608 host tests pass; lint 0 errors/135 warnings; debug APK and release AAB build successfully. No UI, physical low-end or real-car acceptance performed.

Validated N1: new-release notifications open their exact local episode details through distinct immutable PendingIntents; saved ID/visit routing is shared with Home. Typed payloads cannot request autoplay or supply media URLs. Missing/failed/restore/loading cases remain explicit; saved pending requests are consumed once. Notification refresh now uses the bounded saved-identity path rather than materialising all saved show previews. 624 host tests pass; lint 0 errors/136 warnings; debug APK and unsigned release AAB built. Manual notification-tap/rotation and entry-level acceptance remain unverified. Fix downloads/reconciliation is the next local packet; live sync and other larger gaps remain open.

Player integration also resolves active episodes outside the visible catalogue window with an eight-preview, source-scoped metadata cache; this avoids losing mini-player metadata when an older notification/car episode starts.

R1 Fix downloads is implemented in Settings → Offline listening and Downloads → More. Unique background work inventories Android download rows without an all-row map, scans saved lightweight previews in batches of32, and atomically checkpoints repaired ownership plus counts/cursor. Fresh successful OS completion or a matching device-bound receipt is required. Unknown/partial/modified/symlinked files stay untouched and are reported; active/protected transfers are not replaced. Completion broadcasts save receipts for later OS-row loss. Focused playback validates its file strictly; bulk polling rotates at most32 filesystem checks. Recovered files use the existing media-source resolver and protected removal. Portable backups omit these device-only receipts/session authority. Final integrated receipt: 688 host tests pass, lint 0 errors/141 warnings; debug/release packages build successfully. UI/low-end/broadcast acceptance remains manual.


P03 Up Next sorting is implemented: newest/oldest release date and shortest/longest remaining duration, stable manual-order ties and unknown metadata last. The current item is excluded; service-owned pending replacement preserves position/play intent. Detached queue and undo history commit together; live checkpoint failures retry from the latest engine state. Sort input is ID/number-only, preview reads occur in32-record IO batches, and Up Next resolves50 displayed IDs at a time instead of dropping unloaded entries. Source-derived duration options are feature-flagged upstream; production rollout is unverified. See root handoff for final validation/device receipts and remaining acceptance gaps.


P06/P07 common episode-list actions are implemented: saved primary Play/Download choice, state-aware Play/Pause/Retry/Mark unplayed/Download/Cancel, and native leading queue swipe configured as Next/Last (queued→Remove). Trailing swipe archives with confirmation/unarchives. Settings persist/backup with strict additive enums; local sources remain playable; current playback is protected. Explicit card/player/episode Play stays Play. Wider upstream multi-action swipe trays and Inbox/Up Next custom row coverage remain P21; this is not full swipe parity. Buffering Pause now cancels the play intent instead of restarting its source. Final receipt belongs in root handoff.


P17 Up Next tap preference is implemented: on plays immediately; off opens the canonical ID-targeted episode page from both main and full-player queue entry points. Explicit Play/details remain in More. User-required long-press reorder stays in both modes.715 Android host tests +6 CI shell contract tests pass, lint0 errors; debug/release builds pass. Remote CI on the prior checkpoint hit Maven429; bounded transport-only retries now preserve per-attempt logs and failure status. Source audit correction: P11 is the Skip-forward long-press Mark played/Next episode menu, not Play/Pause.


P11 Skip-forward long-press episode actions are implemented with a native M3 persistent action tooltip and overflow/accessibility entry. Mark played completes/removes current; Next preserves its resume. Service-owned single-use tickets prevent stale retargeting, and progress+next queue+exact automatic receipts commit transactionally with cancellation fences. Only the next preview is loaded, compound listening state is decoded/written once, and finishing the last item cannot restore past engine windows. Actual long-press/READY-audio/sleep/low-end acceptance remains manual; final receipt in root handoff.


Full-parity re-sweep (settings keys, deep links, feature modules) with new N-series gaps and batch order: [ANDROID_POCKET_CASTS_FULL_PARITY_GAPS_2026_11_09.md](ANDROID_POCKET_CASTS_FULL_PARITY_GAPS_2026_11_09.md).

## 10 November — Home releases and bookmark follow-up

Home's top cards now contain only unplayed/unstarted latest releases from followed shows within seven days, never backlog, unknown dates or future releases. One eligible card bypasses carousel/swipe/haptic/blur machinery; multiple cards retain the native hero carousel with a scroll-driven artwork-colour backdrop blend.

Bookmarks now include a show-level browser with its own backed-up sort preference, timestamp sharing from the global/show lists and player sheet, excerpt search/editing and a 40-preview IO query window backed by durable episode IDs. Missing metadata remains recoverable in the global list. Distinct player-versus-episode-page bookmark preferences, sync, generated titles and fingerprint correction remain open. Details and manual acceptance: [implementation receipt](ANDROID_HOME_BOOKMARKS_2026_11_10.md).

Integrated verification: 863 host tests pass; phone lint 0 errors / 199 warnings / 1 hint; debug APK and unsigned release AAB built; shared Automotive/TV debug Kotlin compilation passed. No simulator/UI or physical low-end-device acceptance was run. Full Pocket Casts parity remains incomplete, including the service-backed gaps above.


## 10 November — backend-free continuation across feature groups

See [the implementation receipt](ANDROID_ON_DEVICE_PARITY_2026_11_10.md) for the current scope and validation. Added four independent bookmark contexts, publisher network/MIME metadata, three clip formats, background local-file cleanup, missing local preferences and daily reminders, OPML list sharing/receiving and all accepted-feed imports with durable per-subscription checkpoints, partial language resources/per-app locale selection, more Tasker actions, Automotive setup, and watch effects/sleep/Tile/complication/paired browsing/explicit handoff. Earlier statements that Wear Up Next is read-only or that language extraction has not started are superseded. Automatic paired sync for saved watch episodes and private phone-download transfer are now implemented; see [the paired-watch receipt](ANDROID_PAIRED_WATCH_2026_11_10.md). Full translation coverage and manual device acceptance remain open; backend/partner features are still separate.

Final continuation receipt: **916 passing host tests** (881 phone, 24 watch, 11 protocol); all four target lint tasks passed with zero errors; phone/watch debug APK and release AAB plus Automotive/TV debug APK builds passed. Exact MPL source delivery verified inside phone APK/AAB and Automotive/TV APKs. Simulator/UI and physical low-end device checks were not run.

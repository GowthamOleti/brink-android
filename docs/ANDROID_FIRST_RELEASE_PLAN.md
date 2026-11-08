# Android first release plan

Created 8 November 2026. Status: proposed release scope and implementation sequence; no product changes applied. Baseline and finding IDs: [Android and iOS parity audit](ANDROID_IOS_PARITY_AUDIT_2026_11_08.md).

## Release outcome

Brink for Android should let someone find a worthwhile podcast, follow it, build a queue, listen reliably online or offline, resume later, and keep useful moments with their source. Their library must survive app closure, interrupted recovery and future app updates.

Use the existing Kotlin, Compose, Material 3 and Media3 foundation. Prioritize trustworthy daily listening and a recognizable learning loop. Full iOS parity is a later program of work.

## Proposed scope

| Include in first public release | Defer |
| --- | --- |
| Home, Up Next, Library, Search, Profile/Settings; native Android presentation | Dormant iOS News/Short Clips experiences, removed Brief generation |
| Live show and episode search, regional discovery, RSS follow, OPML import with honest partial results | Visual/semantic search and advanced personalized ranking |
| Cached-first followed releases, explicit loading/stale/offline/error states | Push alerts and aggressive background feed automation |
| Background audio, system controls, durable queue/current item, reliable resume/replay | Android Auto catalog, widgets, Wear OS and casting-specific features |
| Manual downloads with network policy, storage visibility, safe source transitions | Smart downloads, rule-based playlists and automatic cleanup |
| Likes, manual playlists, timestamps, personal notes, source-backed saved passages and saved-moment search | AI takeaways/Ask Episode/Smart Skip/generated chapters, knowledge connections/review |
| Publisher transcripts and chapters where available, with clear unsupported states | New transcription infrastructure, translation and transcript PDF export |
| Local audio import with manageable storage and honest sharing behavior | Broad file export/editing tools |
| Safe Android file backup/recovery; Google Drive only after account/setup acceptance | Live cross-device sync, iOS backup import, iOS–Android entitlement/library continuity |
| System appearance/haptics, accessible phone layouts, scoped launch language support | Full iOS customization, advanced statistics and walking/travel experiences |

Recommend a free initial release with no paid/AI entitlement claims. Recommend hiding the current News destination and its onboarding prompts while retaining existing saved-news data and backup compatibility. These are proposed product choices; this planning task does not remove features or change monetization.

Publisher-only transcripts are intentional scope. When none exists, episode notes, timestamp bookmarks and personal notes must still work. Do not make generated text necessary for ordinary listening or saving a moment.

## Decisions before implementation depends on them

| Decision | Recommended default | Dependency |
| --- | --- | --- |
| Permanent application ID | Verify ownership/intended use of existing `club.cred.brink`; retain until explicitly decided | OAuth clients, Play registration, signing and existing-install compatibility |
| Navigation/content scope | Podcast-first, News hidden without deleting saved data | Shell, onboarding, screenshots/store copy |
| Restore semantics | For v1, explicitly confirmed replacement with pre-restore recovery and restart-safe transactions; additive merge follows later | Persistence and restore UI. If additive is required for launch, expand milestone 1 before proceeding |
| Cross-platform promise | Android-local library plus optional Android recovery only | Onboarding, support material and marketing |
| Business model | Free scoped release; no billing/paid server features initially | Store listing, entitlement architecture |
| Countries/languages/devices | One consistent selectable catalog region; English-first phone release, with Android resource extraction and large-screen layouts that remain usable | Discovery, translations, manual matrix and distribution targeting |
| Drive availability | Configure and test production identity before enabling; otherwise explicitly defer cloud backup and ship file recovery | OAuth project/certificates and real-account testing |

Do not silently change application ID, mint production credentials, create accounts, publish a listing, or remove saved data while implementing routine code work. Resolve identity/scope decisions before their dependent milestone. Independent reliability work can start immediately.

## Implementation sequence

Milestones are completion gates, not calendar estimates. Size and dates should be set after milestone 0 resolves release identity and milestone 1 validates the persistence approach. Each milestone should produce reviewable changes and its own evidence.

### Milestone 0 Establish the release baseline

1. Record proposed scope decisions and final release identity. Keep `0.1.0` as the development baseline; define monotonic release versioning before distributing updates.
2. Add Android CI for compilation, focused JVM tests and lint. Preserve report artifacts and triage the current 58 warnings. New warnings require review; a zero-warning dependency-upgrade project is not a prerequisite.
3. Keep Gradle/SDK/dependency versions pinned while hardening. Record existing AGP/Kotlin compatibility flags and Material beta usage; do not combine broad upgrades with persistence changes. Evaluate upgrades with their own validation.
4. Add build-visible feature switches for deferred surfaces. Preserve old preference and backup fields when hiding an entry point.
5. Turn the audit's A01–A14 findings into tracked acceptance work; keep runtime-unverified items explicit.

**Exit:** reproducible debug build and JVM/lint CI, agreed launch promises, confirmed package/signing ownership path, and a prioritized issue list. No publishing action is part of this milestone.

### Milestone 1 Protect the library and playback state

Addresses A01–A07, A10 and A14. This is the first implementation priority.

1. Establish one durable owner for current episode, ordered pending queue, resume and completion. Media service transitions update it even when no screen/controller survives. UI observes this state and submits commands.
2. Separate durable resume records from bounded recent history. Define replay, automatic completion, skip, mark-played and paused restoration semantics. Restore never starts streaming by itself.
3. Introduce versioned transactional storage for personal library/playback records. Room is the recommended option for related mutable records; use DataStore or an equivalent scoped store for simple preferences. Keep publisher catalog caching separate. Migrate the existing JSON/preferences data once with retained recovery evidence and idempotent restart behavior. Avoid a whole-app architecture rewrite.
4. Stage and validate a restore before committing it. Show source/date/counts and what replacement means. Keep a pre-restore recovery point; startup must complete or roll back an interrupted transaction. Share this boundary between Drive and file import.
5. Quarantine damaged catalog data and retain a last-good snapshot. A failed read must not silently authorize overwriting the only recoverable catalog.
6. Ask before playlist playback replaces Up Next. Cancel preserves current playback and queue. State clearly whether a direct episode tap preserves pending items.
7. Define durable feed aliases/migration and episode identity. Moves must preserve follows, bookmarks, queue, playlists and resume; discovery and direct-RSS entry must converge on the same show.

**Host-side acceptance:** queue A→B→C while UI owner is absent restores C with only the true remainder; 501 unfinished episodes retain independent resumes; migration/restore interruption at each write boundary recovers deterministically; corrupt catalog does not erase references; repeat migration is harmless; playlist cancel changes nothing; moved-feed fixtures preserve identity. Use injected stores/policies/fake players as needed; do not add UI suites.

**Exit:** no unresolved data-loss or queue-durability blockers, existing development libraries migrate safely, and recovery/ownership tests pass. Manual process-death playback acceptance remains part of milestone 5.

### Milestone 2 Make offline listening dependable

Depends on milestone 1's service/store boundaries; addresses A04 and source-safety follow-ups.

1. Resolve or refresh media source when an item becomes active. Cover download-after-enqueue, removal-before-advance, missing/corrupt file and streaming fallback. Respect offline state and the user's network policy.
2. Keep DownloadManager as transfer owner unless a demonstrated requirement needs replacement. Reconcile its records against readable media bytes and expose pending/running/paused/failed/complete states with actionable retry.
3. Add download/imported-file sizes, total storage visibility and explicit removal. Define protection for currently playing files. Avoid automatic deletion of unplayed or manually retained media.
4. Verify interruption behavior, headphones/Bluetooth, lock-screen transport, speed/effects and timer ownership. Unsupported effects must not imply they are active.
5. Move expensive persistence work off the main thread where required. Measure catalog/history scaling before choosing optimizations; reduce broad player-state invalidation if measurements justify it.

**Host-side acceptance:** queued episode downloaded later selects local bytes at advance; missing bytes never show a false offline guarantee; retry/removal are idempotent; replay from ended starts correctly; policy changes have documented effects.

**Exit:** deterministic local/network source behavior and storage reconciliation. Actual acoustic quality, background survival and network transitions require user device checks.

### Milestone 3 Complete discovery and the saved learning loop

Discovery can proceed alongside milestone 2 once identity/storage contracts are stable. Addresses A08–A09 and A11–A13.

1. Add remote episode search through a supported public directory or Brink endpoint after checking its actual access contract. Do not assume Android can authenticate to Apple-token-protected services. Preserve provider order, distinguish local from remote results, deduplicate and keep cancellation/generation guards.
2. Use one region preference for show search and discovery. Add cached-first, throttled foreground followed-feed refresh; retain cached results during partial failures and show truthful freshness status.
3. Remove the three-interest requirement unless a defined feature actually uses it. Keep first-run setup short and preserve existing preferences.
4. Extend existing bookmarks to capture an optional publisher transcript passage or description excerpt with source type, episode/show identity and timing only when trustworthy. Keep personal notes separate. Timeless source text must not masquerade as a timed transcript.
5. Add a Saved Moments list with text search over passage, note and episode/show fields; reopen the source and replay a trusted anchor. Keep existing timestamp-only bookmarks valid. Include the new optional fields in versioned backup/migration tests.
6. Share publisher links where possible. Disable unusable imported-file sharing unless a proper explicit FileProvider export is implemented. Report OPML partial failures, including the current import limit.

**Acceptance:** a new listener finds an uncached episode, follows its show, queues/downloads it, saves a source passage or timestamp with a note, then finds and reopens that moment offline where source data is cached. A show without transcript supports notes/bookmarks with honest unavailable copy. Older bookmarks/backups remain usable.

**Exit:** complete discovery-to-saved-moment journey without requiring new AI infrastructure.

### Milestone 4 Prepare recovery and distribution

Identity/OAuth setup can begin after milestone 0; signed candidate validation depends on milestones 1–3.

1. Configure an upload key and Play App Signing, store signing material outside source control, and produce a signed release AAB. Verify release manifests, permissions, dependencies and any chosen R8/resource-shrinking configuration separately from debug builds. [Android signing guidance](https://developer.android.com/studio/publish/app-signing) distinguishes upload signing from Play's distributed-app signing.
2. If Drive is included, enable its API/consent configuration and register the actual package/certificate combinations, including Play's app-signing certificate. Run real-account consent, reconnect, revoke, quota/network failure and new-phone recovery checks. Retain file backup when Google access is unavailable. [Google client authentication](https://developers.google.com/android/guides/client-auth) documents the signing-certificate identity requirement.
3. Recheck target API and all applicable Play Console requirements at submission. Prepare accurate Data safety/privacy disclosures for publisher requests, optional Drive storage and the final shipped scope. Review the existing privacy policy against actual Android behavior.
4. Prepare Android-specific icon/adaptive assets, screenshots from the user-tested build, store description, support contact and licenses. Avoid iCloud continuity, generated transcripts or paid-feature promises that v1 does not fulfill.
5. Establish privacy-preserving crash/ANR and support diagnostics for beta, with user-library content/tokens excluded. Select and document the mechanism before integrating a new SDK.
6. Check whether the developer account has a production-access testing requirement. Google's current guidance specifies 12 continuously opted-in testers for 14 days for affected new personal accounts; applicability depends on the actual account. [Play testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465).

**Exit:** signed, installable candidate through the intended testing track; verified update and backup compatibility; Drive either accepted or explicitly excluded; listing/disclosures match the candidate. Production publication remains a separate explicit action.

### Milestone 5 User device acceptance and controlled launch

The user performs these checks manually. No simulator/emulator launch or automated UI suites are authorized by this plan.

| Manual journey | Acceptance evidence |
| --- | --- |
| Fresh install and update from existing development data | No lost follows/playlists/bookmarks/resumes; sensible first-run and migration states |
| Find/follow/refresh | Uncached show/episode search, correct ranking/region, partial-feed failure and stale/offline states |
| Long listening session | Screen locked and activity removed; queue advances correctly; reopen preserves current item and remainder |
| Playback interruption | Calls, another media app, headphones unplugged/Bluetooth route changes, pause/resume and sleep deadline behave predictably |
| Offline queue | Download after enqueue, airplane mode, next item, removed/missing file, reconnect and retries |
| Learn and return | Timestamp-only and passage bookmarks, edited notes, search, source replay and backup round trip |
| Recovery | Cancelled restore, valid replacement, invalid file, interrupted restore/restart, cloud reconnect and second-device recovery if included |
| Accessibility and layouts | TalkBack labels/actions/focus, large font/display size, dark mode, compact/large phones, rotation, gesture/system back and usable expanded windows |
| Network/storage | Metered restrictions, low space, unavailable publisher, imported audio removal and readable error feedback |
| Release/update | Play-signed build, upgrade with data intact, accurate media notifications and optional Google authorization |

Test a current Android version and an older supported version on real devices; include a device with stricter background power management where available. Record device, OS, build and result. For English-first launch, still test RTL/layout resilience without claiming translated content support.

**Public-release gate:** all in-scope journeys pass; no unresolved data-loss, background queue, offline playback or restore blockers; JVM/build/lint checks pass; release signing and required store/account gates are satisfied; optional features are either accepted or visibly disabled with data retained. Review beta crash/ANR/support evidence before expanding distribution. A passing debug build alone cannot satisfy this gate.

## Immediate next implementation batch

Start with service-owned durable queue/current-item state, independent resume records and restart-safe restore, together with focused regression tests for A01–A07. Establish CI alongside that work. This unlocks offline hardening and prevents later discovery/knowledge features from depending on fragile persistence.

After v1, prioritize richer saved knowledge and transcript acquisition, then carefully scoped automation and Android system surfaces. Design shared account identity and iOS–Android sync as a separate project before committing to cross-platform continuity.

# Android and iOS parity audit

Audit date: 8 November 2026. Baseline: working tree at `c00cf208`, including the current uncommitted iOS changes. Companion: [Android first release plan](ANDROID_FIRST_RELEASE_PLAN.md).

## Assessment

Keep the existing native Android app. It has real discovery, publisher-feed ingestion, Media3 playback, offline downloads, saved library data, and Google Drive backup code. It is a development foundation with material reliability gaps, rather than a production-ready port.

The largest release risks are library replacement/recovery and playback state surviving independently of the screen. The largest product gap is Brink's learning experience: Android saves timestamp notes but lacks source-backed saved passages, personal knowledge search, and iOS's richer insight tools.

Status below means source implementation, not device-verified behavior. This is a journey-level audit with focused contract review, not an exhaustive equivalence proof for every Swift service, screen, or supported media format.

## Evidence and verification

Reviewed the Android Kotlin implementation, resources, manifest, build configuration and six JVM test classes; traced corresponding iOS navigation, feature switches, search, library, knowledge, playback and backup services. Four read-only reviewers covered intent, security/privacy, reliability, and contracts/coverage. Findings were consolidated against source.

Validation on this checkout:

- `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` succeeded. This aggregate invocation reused up-to-date build/test/report outputs.
- A separate `:app:testDebugUnitTest --rerun-tasks` invocation freshly executed **33 tests across six suites, zero failures or errors**.
- Existing lint report: **58 warnings, zero errors**. It includes dependency/toolchain notices, resource warnings and an exported-service warning; the service's trusted-controller check must be considered when triaging that warning.
- Release signing, release bundle behavior, live Google authorization/Drive operations, publisher/network compatibility, audio quality and battery/performance were not established by these checks.
- No app installation, launch, emulator, iOS simulator, screenshots, XCUITest or other UI test suites were run. Device and UI acceptance belongs to the user.

## Correct iOS baseline

Older README and memory entries overstate the currently active feature set. Use current switches and reachable implementations:

| Feature | Current iOS source status | Android planning consequence |
| --- | --- | --- |
| Home, Up Next, Library, Search | Current main destinations; Profile reachable separately | Primary parity baseline |
| News | `BrinkFeatureFlags.newsEnabled = false` | Android currently exposes more News surface than active iOS; keeping it is a scope choice |
| Podcast Brief generation | Removed; `GeneratedPodcast` retained for schema safety | Exclude from current parity obligations |
| Short Clips tab | Master `AppExperienceSettings.isShortClipsEnabled` returns false | Dormant implementation, not an active launch requirement |
| YouTube companion, Recap, Hands-Free, Action playlist assistant | Disabled in feature flags | Defer unless deliberately reintroduced |
| Walking Mode | Enabled except hinge-detected hardware; history, running and walking content queue disabled | Treat walking as a separate later Android experience |
| AI chapters, Smart Skip, Similar Shows | Enabled; execution still depends on source/model/device availability and opt-in policies | Real capability gaps, not mandatory first-release scope |
| Ask Episode, knowledge capture/review/connections | Implementations and presentation paths present | Relevant learning roadmap; do not assume model availability on every device |

Evidence: [feature flags](../ProjectBrink/Service/BrinkFeatureFlags.swift), [experience switches](../ProjectBrink/Views/PaperBackground.swift), [removed Brief model](../ProjectBrink/Model/GeneratedPodcast.swift), [navigation](../ProjectBrink/ContentView+Navigation.swift), [Ask Episode](../ProjectBrink/Views/Podcast/EpisodeSummarySheet.swift), [player presentation](../ProjectBrink/Views/Podcast/PodcastPlayerView.swift), [saved knowledge UI](../ProjectBrink/Views/Podcast/LibraryBookmarksAndStarred.swift).

## Journey comparison

Android source names below are under `android/app/src/main/java/club/cred/brink/`.

| Journey | Existing Android implementation | Gap compared with current iOS implementation | First-release disposition |
| --- | --- | --- | --- |
| Start using Brink | Three-step onboarding, local name/interests, restore entry | Three required interests do not affect content | Make interests optional or connect them to a defined discovery behavior |
| Home | Continue listening, queue, followed releases, shelves | Cache-only on return; simpler curation and presentation than iOS FeedView | Freshness and honest empty/stale states required |
| Find shows | Live iTunes show search, charts, RSS URL entry | India fixed in search/default charts; provider ordering lost in display | Preserve order; use one explicit country preference |
| Find episodes | Text search across episodes already in catalog | No remote episode search; guest/topic copy implies wider coverage | Add supported remote episode search with durable identity and fallback |
| Search personal library | Catalog title/description matching | No iOS-style saved-passage/note/collection search | Add saved-moment search; defer advanced semantic search |
| Follow shows | Follow/unfollow, show refresh, retained older episodes | No automatic foreground freshness policy, durable feed alias/move model | Fix freshness and identity safety |
| Play and resume | Media3 service, controller, audio focus, noisy-route handling, mini/full player | Queue persistence depends on UI; resume retention and replay gaps | Release blockers below |
| Effects and controls | Six speed presets, fixed 30-second skips, silence trim, voice boost | iOS has wider speed selection, per-show effects and configurable skip controls | Retain simple controls; verify behavior and unavailable states |
| Sleep | Service-owned fixed-minute deadline | No end-of-episode/chapter modes or richer iOS timer options | Fixed-minute timer acceptable if reliable across screen closure |
| Up Next | Play next/later, remove, move earlier/later | No queue history/recovery, bulk/search/sort/shuffle; playlist playback replaces queue immediately | Durable ownership and replace confirmation required; advanced tools later |
| Download and listen offline | Android DownloadManager, progress/retry/cancel/remove, local playback selection | Pending playlist URIs can become stale; limited missing-file reconciliation; no smart downloads/storage management | Fix transition safety; add storage visibility; defer automation |
| Organize library | Likes, named ordered playlists, followed shows | No iOS folders, smart playlists, archive model, advanced bulk actions | Preserve simple organization for v1 |
| Save a learning moment | Timestamp bookmark, editable personal note, replay | No captured passage/provenance, collections, knowledge review/connections or export | Add a small source-backed capture/search loop; richer tools later |
| Read transcript | Publisher JSON/VTT/SRT/plain-text parsing, cache, search and seek | No broader transcript acquisition, translation, export or passage capture | Publisher-only is a valid disclosed scope; distinguish timed and untimed text |
| Chapters | Publisher inline/external JSON chapters and seek | No generated chapters, embedded-audio chapter support or richer chapter controls | Publisher-only initially; test supported fixtures and unsupported states |
| Understand episode | Episode description | No summaries, Ask Episode, grounded takeaways or AI chapter/Smart Skip generation | Defer AI integration; retain usable source text |
| History and stats | Recent history, completion flags, total listening time | History capped at 500 and also acts as resume store; simpler than iOS history/stats/streaks | Separate resumes from recent history; advanced stats later |
| Local audio | Android file picker, private copied bytes, playback | Sharing exposes private file URL; no complete file-management/export journey | Hide unsupported share; add clear removal/storage behavior |
| Import subscriptions | OPML import, at most 100 feed attempts per import | No OPML export; limited per-feed failure feedback | Clear partial-result reporting; export useful follow-up |
| File backup and recovery | Android-specific JSON export/import with validation | Replacement restore versus iOS additive restore; incompatible formats | Shared safe preview/confirmation and interruption recovery required |
| Cloud recovery | Drive app-data authorization, immutable verified snapshots, retention, daily opt-in worker | OAuth/live account flows unverified; recovery snapshots are not live sync | Ship only after setup and real-account acceptance |
| Cross-device/cross-platform account | Local profile and separate Drive identity | No integration with Brink's Apple-token-authenticated sync account; no iOS backup importer | Explicitly exclude iOS–Android sync/migration from v1 claims |
| News | Ten fixed RSS sources, cached/saved/followed lists, local search, excerpt reader, foreground TTS | Different from dormant richer iOS news infrastructure; not currently an active iOS obligation | Recommend hide for podcast-first release, preserve saved data |
| Context experiences | None corresponding | Walking/context experiences and richer recommendations absent | Later roadmap |
| Android system surfaces | Media session/system playback controls | No app links, app widgets, Android Auto catalog, Wear OS or new-episode push integration | Verify media basics; design other surfaces separately |
| Purchases | No billing or entitlement implementation | No Android Brink+ purchase/restore or cross-store entitlement model | Recommend free initial scope; no paid-feature promises |
| Accessibility/localization/adaptive layout | Native Material components, several accessibility labels, system dark mode, haptic switch | UI strings largely inline English; no demonstrated large-font/TalkBack/RTL/tablet acceptance | Extract release strings and perform manual acceptance; do not claim parity from native components alone |
| Distribution and operations | Debug APK, Gradle wrapper and JVM tests | No Android CI workflow, signed release setup or verified Play/OAuth setup | Required release work |

Primary Android evidence: [shell](../android/app/src/main/java/club/cred/brink/BrinkApp.kt), [screens](../android/app/src/main/java/club/cred/brink/BrinkScreens.kt), [player](../android/app/src/main/java/club/cred/brink/BrinkPlayer.kt), [state/actions](../android/app/src/main/java/club/cred/brink/BrinkViewModel.kt), [repository](../android/app/src/main/java/club/cred/brink/BrinkRepository.kt), [extras](../android/app/src/main/java/club/cred/brink/BrinkExtras.kt), [news/profile state](../android/app/src/main/java/club/cred/brink/BrinkExtrasViewModel.kt), [transcript/chapter UI](../android/app/src/main/java/club/cred/brink/BrinkTranscript.kt).

Representative iOS comparison sources: [search](../ProjectBrink/ViewModels/SearchViewModel.swift), [home](../ProjectBrink/Views/Podcast/FeedView+Content.swift), [knowledge contracts](../ProjectBrink/Service/BrinkKnowledgeContracts.swift), [knowledge detail](../ProjectBrink/Views/Podcast/BrinkKnowledgeBookmarkDetailView.swift), [insights](../ProjectBrink/Service/EpisodeInsightsService.swift), [downloads](../ProjectBrink/Service/PodcastDownloadStore.swift), [feed moves](../ProjectBrink/Service/BrinkFeedMoveMigrator.swift), [sleep timer](../ProjectBrink/Views/Podcast/PodcastSleepTimerSheet.swift), [backup](../ProjectBrink/Service/BrinkLibraryBackupService.swift). Presence in iOS source is not a claim that every iOS path has passed device acceptance.

## Material findings

All findings below have high source confidence. Device manifestations still need manual acceptance.

| ID | Priority | Evidence and failure scenario | Required response |
| --- | --- | --- | --- |
| A01 | Blocker | `BrinkApp.kt:28`, `BrinkViewModel.kt:407–408,380–398`: picking a JSON file immediately enters replacing restore. Drive has a warning, file restore does not. | Shared validated preview and confirmation before any replacement; preserve a recovery copy. Prefer additive restore as eventual parity. |
| A02 | Blocker | `BrinkViewModel.kt:380–398`, `BrinkBackupSnapshot.kt:11`, `BrinkPlaybackService.kt:49–51`: restore spans separate catalog/progress/preferences/profile writes. Process death can leave mixed data. Startup already clears `restoring=true`, but does not repair that mixed generation. | Staged/journaled restore with startup recovery and interruption tests. A `finally` block does not protect against process death. |
| A03 | Blocker | `BrinkViewModel.kt:124–143,188–221`; service has no durable queue writer. When the ViewModel is gone, background transitions can consume episodes while saved queue remains stale. Relaunch can reinsert consumed episodes. | One service-owned durable current-item/queue state, independent of UI lifetime. |
| A04 | Blocker | `BrinkViewModel.kt:118–120,147–152,198–206`: queued MediaItems capture a URI once. A later completed download updates screen state but not the pending service item. Offline auto-advance can still stream; removing a download can leave an unusable local URI. | Resolve media source at consumption, or safely update pending items on source changes. |
| A05 | High | `BrinkRepository.kt:60–74`: unreadable catalog falls back to starter shows while saved IDs remain. A later save can overwrite the damaged catalog and strand personal library references. | Preserve damaged data, keep last-good recovery and expose recovery status; do not silently treat a failed read as a fresh library. |
| A06 | High | `BrinkViewModel.kt:154–172`: same-item playback after `STATE_ENDED` has no explicit restart/seek-to-zero branch. | Define replay versus resume and implement/test ended-item restart. |
| A07 | High | `BrinkProgress.kt:22–29`, `BrinkViewModel.kt:129,170`: only the latest 500 history entries retain resume positions. Older unfinished episodes lose position. | Durable per-episode resumes independent of bounded history. |
| A08 | High | `BrinkRepository.kt:88–90`, `BrinkScreens.kt:139–140`: remote show search plus cached-only episode filtering. | Implement remote episode results or accurately narrow the product claim; recommended v1 includes remote episode search. |
| A09 | High | `BrinkViewModel.kt:67–75,261–285`, `BrinkApp.kt:69`: returning Home reads disk without a freshness trigger. | Cached-first, throttled foreground refresh with partial failure handling. |
| A10 | High | `BrinkViewModel.kt:181–186`: playing a playlist replaces the player's entire list without a replacement warning. iOS's latest library audit records the owner decision “replace, ask first.” | Shared replace-queue confirmation, cancel leaves queue untouched. |
| A11 | Medium | `BrinkScreens.kt:136–138`: IDs from ordered remote results are used as membership filters over catalog insertion order. | Render provider order explicitly, then separate local matches. |
| A12 | Medium | `BrinkExtras.kt:55–64`: mandatory topic selection does not influence Home/Search/News selection. | Remove the requirement or implement an observable, limited use. |
| A13 | Medium | `BrinkPlayer.kt:36–39`: share sends `episode.audio`; imported audio is a private `file://` URI. | Prefer public publisher links; disable unsupported local sharing or implement explicit FileProvider export. |
| A14 | Medium | `BrinkFeedParser.kt:42–76`, `BrinkRepository.kt:29–59,83–110`: redirects are fetch-local, migration tags ignored, shows matched by exact feed URL; new episode IDs include feed URL. | Preserve show/episode identity across aliases/moves with fixtures covering saved references. |

Additional risks to measure: the service parses/rewrites progress history on the main thread every two seconds; the ViewModel publishes player state every 500 ms; refresh serially fetches followed shows and saves the whole catalog repeatedly. These are source-backed scaling concerns, not measured claims of jank or battery drain. DownloadManager success also needs reconciliation against actual readable media bytes.

## Safeguards to keep

Drive access tokens stay in memory; authorization uses `drive.appdata`; selected-account identity is checked; account preferences are excluded from system transfer/backup. Drive uploads are immutable and size/MD5 verified before retention pruning. MD5 here detects transfer corruption, not authenticity. Backup input is bounded and validated; feed document declarations/entities are rejected. The exported media service accepts trusted or same-package controllers. These are useful foundations, not substitutes for live-account and device testing.

## Release conclusion

Proceed with a podcast-first Android release built on this code. Close A01–A10 and the identity/source-safety work, add a small source-backed saved-moments experience, and complete manual device acceptance before release. Keep advanced AI, cloud sync, contextual experiences and additional system surfaces outside the initial scope. The companion plan defines milestones and completion gates.

## Implementation follow-up

The first persistence, queue, resume, restore and CI batch is recorded in [the implementation review](ANDROID_PERSISTENCE_IMPLEMENTATION_2026_11_08.md). The findings above remain the historical source audit; implementation status and verification limits are tracked separately.

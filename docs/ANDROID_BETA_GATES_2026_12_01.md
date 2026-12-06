# Android beta release gates — December 1, 2026

## December 6 source readiness (after build 6)

**Source is go for a signed build 7. External testers are still no-go until the owner gates below pass on that Play install.**

Fixed in source since build 6 and verified on the R8 benchmark build (Pixel 7 and the 4 GB, 2-core `Brink_LowEnd` emulator with a 177-show, 83k-episode library):

- **Search ANR on 4 GB phones.** Each typing pause re-read and decoded every saved episode, and the collector starved the keyboard into "Brink isn't responding". Search now keeps a per-visit episode text index (about 20 MB at 83k episodes, released on leave or memory trim) and searches the first 200 characters of each description. Typing a query costs 1.2 s of CPU instead of 7.7–13.6 s, and the 90th-percentile frame time is 32 ms instead of 117 ms.
- **Earlier on December 6:** the clip preview no longer moves the playhead or Up Next, search results no longer jump when the library answers after the directory, duplicate follows of one feed merge, and sync merges per field. Profile no longer promises dark mode.

Checked with no defects found:
- Pixel cold start 248 ms; every tab, show and episode page, player, Profile, stats and Settings with no crash; PSS 271 MB.
- Low-end emulator: OPML import of 177 shows (PSS peak 110 MB), widgets, and a 15-minute pause resumed by a headset key with no decoder error.
- Buzzcast chapters: the list, next chapter, seek and skip.

Product default to confirm: manual downloads use mobile data out of the box ("Downloads on mobile data" in Storage & Data). Automatic downloads stay on Wi-Fi.

Still owner-only (unchanged): a release-signed build 7 upload; Play Console cohort, IARC, Data safety, and privacy and deletion URLs; Google sign-in and account deletion with a disposable identity; a Brink+ license-tester checkout and restore; a physical low-end phone and a 16 KB-page runtime. A generated Macrobenchmark baseline profile is a follow-up: about 15% of low-end CPU still runs in the interpreter during scrolling.

## Next build: cloud sync on (December 5, after build 6)

Cloud automation is on by default for phone builds, the Play beta included. Google sign-in requests Drive permission
and connects live sync, automatic Drive backups and restore on sign-in; Library Backup is no longer a required step.
Restore on a phone that already has data merges instead of opening a review. A sync head the server lost is
republished from the phone that last synced it. Sync sessions renew quietly in their last 7 days. Before release,
verify on the Play install: two phones editing the same library, a reinstall restoring by sign-in alone, Drive
declined, a wrong-account sign-in, and Wi-Fi only on mobile data.

## December 5 build 6 scope

The phone candidate uses Google sign-in for identity and manual Google Drive backups. Sign-in does not request Drive consent or recover a library. In **Profile → Account → Library Backup**, connect Drive, save with **Back up now**, or choose a dated Drive version to preview and restore. Tags distinguish new manual backups, tagged scheduled backups, older library sync copies, and Drive copies without a source tag. Local export, iPhone backup file import, and Android system recovery remain available.

The phone beta disables live Android and linked iPhone library sync, recurring Drive snapshots, and automatic cloud restore. It cancels previously scheduled cloud jobs and keeps existing snapshots available for manual restore. Check that an upgrade with Drive previously connected does not upload or apply cloud changes without an action. On the exact Play install, verify Google sign-in, Drive decline and reconnection, one verified manual backup, and restore of the selected date and source on a second device.

`Brink-0.1.1-6-play-signed.aab` is archived in Brink Beta Ops. Its SHA-256 is `10145d6039d41ceacb10ee30e37aa41cc03589c37673c41f236ac5842bd4c09a`. The upload certificate, Google OAuth client, Play Billing configuration, and RevenueCat configuration match build 5. Bundletool confirmed `com.brinkpod.app`, version code 6 and 16 KB packaging. The four 64-bit native libraries passed ELF alignment checks. Release lint, 1,294 phone tests, 46 Wear tests, 4 TV tests, and Automotive compilation passed. One optional phone test was skipped. The pre-existing launch localization check remains open. Play review and physical acceptance are still pending.

## December 4 Play Console and source update

Closed testing → Alpha contains the signed **0.1.1 (5)** draft with an attached bundle and English release notes. The track is inactive. The Android support email, HTTPS website and beta feedback address are saved. The app-ads answer is saved for review. Brink’s Android player plays publisher-provided media and opens YouTube links externally. The verified build 5 bundle has no in-app ad SDK or advertising ID permission.

The current Android source is **0.1.1 (6)**. New Apple sign-in is hidden by default and Google sign-in no longer opens Drive consent automatically. The draft on Play still has build 5 behavior. Use a signed build 6 to validate the new flow, then update the Closed draft and recheck its app disclosures. Internal 0.1.1 (2) remains the latest live build.

Open items are the approved tester cohort, intended age groups, IARC terms and questionnaire, reviewer access for account and Brink+ features, the live Android privacy and account-deletion pages, and final Data safety. A Play install, disposable-account sign-in and deletion, licensed Brink+ checkout and restore, a Drive restore on a second device, and a physical low-end pass remain unverified. See the [December 4 app audit](ANDROID_M3E_DESIGN_AUDIT_2026_12_03.md#december-4-source-audit-and-implementation).

Play's Internal track shows **0.1.1 (2)** active for `com.brinkpod.app`. The separate development package is `club.cred.brink`. Internal availability is not a closed beta, a waitlist invitation, a production review, or a device pass. Do not reconstruct or re-upload build 1.

## Scope update

Android–iOS live sync and cross-platform handoff work are deferred. Preserve work in progress, but do not include post-build-4 sync changes in this candidate. Use signed Android 0.1.1 (4) for the next owner-only internal pass once the exact Play account, version availability and audience are confirmed. Internal build 2 remains the last verified distributed build. Native Android Google/Apple login and Play Billing remain in scope, independent of cross-device sync.

## Before inviting the first closed cohort

The invited phone beta is planned for **December 4 at 6:00 a.m. IST**, with a readiness cutoff at **midnight IST**. Record the Play build number, device model, Android version, and result before sharing the Closed-track opt-in. Use a separate release check for TV, Wear, and Automotive.

1. **Install the actual Play build.** On the owner’s enrolled Android device, use the [Internal opt-in](https://play.google.com/apps/internaltest/4701246447913705558) and confirm 0.1.1 (4) once available there, the Play installer, and Play signing identity. An install of the currently distributed build 2 does not count for build 4. A locally debug-resigned derivative is useful for packaging QA but cannot validate auth, billing or Play distribution.
2. **Guest and playback.** Clean guest onboarding, follow/import, stream, download, airplane-mode resume, queue restore and media-key skips after a long pause. Prior Pixel validation was on a different candidate; the intermittent MP3 decoder error after a long pause is not closed. Rerun streaming and offline cases with a real device, and verify the same episode, playhead, and queue survive recovery.
3. **Identity and data.** Finish Google and Apple sign-in end-to-end on the Play build. Verify package and Play signing SHA-1 for Google OAuth, real browser return/expiry for Apple, cancellation and account switches for both. Verify the Android account-deletion route on a disposable test identity when ready. Drive and iPhone library handoff are deferred from this pass. These are separate from host tests and worker readiness.
4. **Brink+.** The archived 0.1.1 (2) AAB has the Play Billing permission and Billing 9.1.0 plus RevenueCat components, but its DEX has no Google RevenueCat public SDK key matching the release build’s required format. The current billing source explicitly skips reporting when that key is empty. Treat Play checkout/restore and RevenueCat reporting as separate gates. Compare the archive with the Play-generated artifact, then test native checkout and restore with a Play license tester and test payment instrument, including pending/cancelled and expired entitlement behavior. Before claiming RevenueCat is ready, verify the correct public SDK key is injected into a subsequent signed candidate and reconcile a sandbox purchase and restore with RevenueCat. iPhone-linked access is not part of this pass. Do not infer checkout or reporting success from packaged libraries or a connected dashboard.
5. **Play review and delivery.** Confirm the public privacy and deletion URLs and in-app deletion path, final build-specific Data safety, content rating, app access, pricing, and store assets. Then verify the Closed track can accept and install for the intended audience before sending opted-in waitlist mail. [Play’s closed testing requirement](https://support.google.com/googleplay/android-developer/answer/14151465) is 12 opted-in testers continuously for 14 days for applicable personal accounts; Internal testing and website registrations do not count.

## December 3 readiness run

Build 4 was the December 3 signed Android-only candidate. Local artifact checks and 1,310 host tests for build 4 are recorded in [core parity QA](ANDROID_CORE_PARITY_QA_2026_12_01.md). The physical Pixel and signed Play path are still open. Build 3 is historical evidence.

Build 3 is a local signed candidate, not an installed or distributed build. Compared with build 2 it includes the dashboard-verified Google RevenueCat public SDK configuration, same Play upload certificate, and the local long-pause playback recovery changes. The new opt-in Gradle flag `-Pbrink.requireRevenueCat=true` rejects a RevenueCat release without the Play package and SDK key. No key is checked in. Release lint and bundle validation passed; 1,258 phone, 46 Wear and 4 TV host tests passed, and Automotive assembled. The separate synthetic large-library probe passed with 28,520 episodes; merge was about 1.15 seconds and apply about 1.48 seconds on the Mac test runner, not a low-memory device benchmark. Build 3's bundle configuration and native library alignment were both verified statically; Play-generated splits and actual 16 KB runtime are still open.

| Screen or entry point | Release acceptance on the exact Play build | Current evidence |
| --- | --- | --- |
| Welcome, sign-in, intro, import, topics | New guest arrival, back/resume across process death, real Google and Apple sign-in/return, cancellation/retry, low network, no loss when switching accounts | Host onboarding/import/policy tests; prior guest and cancelled sign-in on older local candidate; build 4 physical open |
| Inbox and Today | Empty/loading/error/retry plus real feed refresh, new entries, clean list restoration and mini-player clearance | Host feed/catalog tests; prior imported feed populated Inbox; build 4 physical open |
| Search, Discover, show and episode | Exact and broad search, RSS, no-results/offline, follow/unfollow, back restores results and scroll, large text and RTL | Host search, parser and artwork layout tests; build 4 physical open |
| Expanded player, chapters, audio/video and system controls | Stream and offline resume, output switching, long-pause MP3 seek with headset/media keys, chapters/sleep and playback persistence across cold start | Host continuity/persistence/controls tests; earlier Pixel exposed intermittent decoder failure; build 4 physical open |
| Up Next | Add, reorder, cancel drag, remove and restore, back/rotation, bulk actions, accessibility reorder and cold audio continuity | Host queue and history tests; prior exact restore on local Pixel candidate; build 4 physical open |
| Library, playlists, bookmarks, downloads and files | Follow/unfollow, reorder, queue duplicates, library bulk actions, download cancel/retry/airplane mode, disk cleanup, OPML export/reimport without duplication | Host library/download/storage tests; prior Pixel OPML round trip; build 4 physical open |
| Profile, settings, backup and accounts | Dark/light, large type, sign-in cancellation, retry and account switch; separately, account deletion | Host policy and local data tests; exact Play auth and deletion open. Drive and iPhone handoff deferred. |
| Brink+, restore and manage | Confirm a Play test instrument before any checkout; monthly/yearly/lifetime visibility, declined/pending/approved, restore after restart/reinstall on a disposable test identity, expiry/revocation, matching RevenueCat event | Signed QA bundle includes official key, native billing and licensing; no purchase or reporting event verified |
| System and external surfaces | Notification/battery policy, sharing, widgets, casting, low-RAM memory/startup, 16 KB runtime, tablet/fold, desktop, TV, Wear and car handoff | Host and packaging checks only on build 4; runtime verification pending |

Do not treat the date as evidence. Recommend no-go for external testers if real fresh install, login, durable playback, core downloads, and applicable store/policy gates remain unverified, or if a known serious defect reproduces. No iOS changes.

## Before calling all Android surfaces ready

- **Phone, foldable, tablet, Chromebook and Googlebook:** cover narrow/expanded/rotating/freeform layouts, large text/RTL, keyboard and pointer focus, and cold resume. Measure low-end physical startup, memory and scroll; a Pixel or host test is not a substitute.
- **Wear OS, TV, Auto and Automotive:** separately verify paired watch and offline playback, D-pad and focus, projected phone and native-car hosts, hardware controls and reconnect. Confirm dedicated form-factor distribution and localized strings, not just phone bundle availability.
- **16 KB:** the local build 2 AAB requests `PAGE_ALIGNMENT_16K`, and both 64-bit ABIs’ native ELF load segments are aligned at 16 KB. The debug-resigned local universal derivative passes `zipalign -c -P 16 -v 4`. Check generated Play splits and run on an actual 16 KB runtime (`getconf PAGE_SIZE` must return 16384); the current 4 KB emulator does not establish this.

See [device screen coverage](ANDROID_DEVICE_SCREEN_COVERAGE.md), [Apple acceptance](ANDROID_APPLE_SIGN_IN_RELEASE.md) and [Play Console checklist](play-console/CONSOLE_DRAFT.md). This does not authorize promotion, invitations, declarations or any iOS changes.

## Account-deletion status

The current phone source offers **Delete account** under **Profile → Account** to users signed in with Google or Apple. Verify the action and server-side cleanup with disposable identities on the signed Play candidate. The public request URL still needs to be confirmed for the Play Console draft. See the [account-deletion handoff](play-console/ANDROID_ACCOUNT_DELETION_DRAFT.md) for the proposed route and acceptance checks.

The archived, signed 0.1.1 (4) bundle contains the Play Billing permission and RevenueCat SDK configuration. Its resource table lacks the native account-deletion UI introduced on the source branch. Use build 4 for owner-only smoke testing while the Closed candidate's deletion path and public request page are validated.

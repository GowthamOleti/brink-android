# Brink on Google Play: draft handoff

The store listing and app-content answers below are drafts. The Brink+ catalog and owner-only Internal testing release are configured as recorded in the payments and release sections.

## Store presence

| Field | Draft or decision |
|---|---|
| App name | Brink: Podcast Player |
| Package | `com.brinkpod.app` for Play. Local development uses `club.cred.brink`. |
| Default listing | English (United States). No claim that all 40 launch languages are ready. |
| App or game | App |
| Category | Music & Audio (podcast player); select only relevant tags actually offered by Console. |
| Download price | Proposed free download; do not set paid SKU, change price, or declare Android Brink+ sales without confirmation of the launch model. |
| Website | `https://trybrink.app/android`, saved in Console. |
| Public app support | `android@trybrink.app`, listed on Brink’s Android page and saved as the listing contact and Closed Alpha feedback address. |
| Main listing | Paste `STORE_LISTING_EN_US.txt`. Do not promise AI features, full device coverage, Google/Apple production sign-in, or cloud backup before verification. |
| App icon / feature graphic | `assets/`. Play applies icon masking. Feature graphic is a 1024 × 500 opaque composition. |
| Phone screenshots | `screenshots/`. Actual prior Brink Android builds; recheck against the release candidate and confirm rights to the podcast artwork before using on the public listing. No public claim of tablet, Wear, TV, or car release from these phone captures. |

## Final phone screenshots

The current draft pack has three 1080 × 2400 captures from an earlier build. Keep them for draft entry subject to Console validation; do not reuse the framed press composition as a store capture. This does not block the first phone Internal testing build.

On the exact launch candidate, capture at least four native 1080 × 1920 or higher 9:16 portraits (opaque PNG or JPEG). This covers Google's screenshot-based recommendation formats without relying on crops of the tall draft images. Use cleared or original artwork, a clean test library, and no private account details. Proposed order and alt text, to match the actual captures:

1. Latest episode detail: “Episode detail with show artwork, description, and playback actions.”
2. Now Playing with chapters: “Now Playing with playback controls, progress, and chapter list.”
3. Followed show: “Followed podcast and its latest episodes.”
4. Downloads: “Downloaded episodes available for offline listening.”

## App content and Data safety: working answers, not declarations

- **App access:** The core app allows guest use. Confirm exactly which reviewer paths are sign-in-, subscription- or region-restricted on the uploaded build. Supply review access for restricted features via Console, not in this packet or the public listing.
- **Ads:** No ad SDK found in the current Android app dependency declarations. Podcast streams can contain ads inserted by the publisher. Reconcile this distinction with the exact signed build and Play's question before saving a declaration.
- **Target audience and content rating:** General podcast player, not designed for children. Owner must confirm intended age bands. Evaluate the real catalog, user-accessible RSS, publisher material, mature episodes, and links in the IARC questionnaire. Do not reuse the iOS rating or guess an IARC result.
- **Data safety:** Guest library and listening progress are device-local in ordinary use. Optional Google sign-in uses Google account profile information and a Brink server session. Apple identity, Store entitlement lookup/linking, optional Google Drive snapshots, explicitly imported audio, and cross-platform library sync must be assessed separately against the build that ships. A Drive connection is optional and not granted by signing in. Check publisher/feed requests, Google and Cast/Wear components, retention, encryption in transit, data transfer recipients and revocation. Do not use a generic “no data collected” answer. See the repo's privacy draft and source; submit only after verifying actual service data and the final manifest.
- **Privacy policy:** Existing Apple listing links to https://www.gowthamoleti.com/brink/privacy. Treat this as the candidate URL, not as Android approval. Verify public access and publish the Android-specific Google/Apple, optional backup, linked library and device-transfer disclosures before entering the URL for review.
- **Account deletion:** Build 5 source has **Profile → Account → Delete account**. Verify the actual signed build with disposable Google and Apple accounts, including token revocation and server data cleanup. Publish and verify the public request route, then enter its URL in App content. Existing user-managed Drive snapshots remain under the user's control.
- **Other Console classifications:** Confirm news/health/financial declarations and permissions against the exact app and intended category. Do not classify third-party podcast topics as content published by Brink or provide policy answers by analogy.
- **Developer account:** Keep legal identity, trader status, verified phone/address and contractual declarations with the account owner. Do not republish any private address or verify identity via chat.

## Brink+ and payments

On November 29, 2026, the owner linked the merchant payments profile for **Brink: Podcast Player** (`com.brinkpod.app`). Play Console showed BillDesk verification initiated for cross-border sales. Play accepted signed version 0.1.0 (1) with the Brink logo, updated paywall copy, billing permission, and public licensing key. The Internal testing release shows **Available to internal testers**. The **Brink Internal** list contains only the owner and is selected for both Internal testing and License testing. [Google’s India merchant verification guidance](https://support.google.com/paymentscenter/answer/7421525)

The English-language Android pilot reads regional prices and eligible offers from Play Billing Library 9.1.0. All three options are active in India for the Internal testing release. Play rounded the monthly and yearly reference amounts to ₹150 and ₹700. Before widening distribution, confirm paid benefits, prices and regions, and review translations for the intended markets. The internal pilot presents Brink+ as optional support for continued development. Device checkout and restore still need license testing. [India App Store reference pricing](https://apps.apple.com/in/app/brink-podcast-player/id6760338948)

| Plan | Play product ID | Base plan or purchase option | Type | Active India price |
|---|---|---|---|---:|
| Monthly | `brink_plus` | `monthly` | Auto-renewing, one month | ₹150 |
| Yearly | `brink_plus` | `yearly` | Auto-renewing, one year | ₹700 |
| Lifetime | `brink_plus_lifetime` | `buy` | One-time buy, non-consumable | ₹6,900 |

1. Link and verify the merchant payments profile in **Manage account → Play apps settings → Monetization settings**. Use the existing Android app record.
2. Build the Play package and verify the merged `com.android.vending.BILLING` permission. Upload a signed billing-enabled bundle to the approved testing track. Google requires a build with the Billing Library on a track before enabling product configuration. Use a fresh version code if Play already accepted the current one.
3. Get the app's Base64 RSA licensing public key from **Monetize with Play → Monetization setup**. Set `BRINK_PLAY_BILLING_PUBLIC_KEY` in the build environment or `brinkPlayBillingPublicKey` in Gradle properties. `-Pbrink.playPackage=true` selects the Play package without requiring release signing. `-Pbrink.requireReleaseSigning=true` selects the Play package and requires the upload identity and production OAuth configuration. A build without the public key still opens Profile → Brink+ and offers iPhone recovery.
4. Configure the intended products and prices. For the lifetime purchase, create a standard **Buy** option with ID `buy` and single-quantity checkout. The app acknowledges it without consuming it. For subscriptions, use auto-renewing base plans with the billing periods in the table. Checkout selects the configured base plan and uses the price returned by Play.
5. Add approved license testers before activating testable offers. Verify purchase, cancellation, pending payment approval and decline, restore after reinstall, account change, refund and revocation, and subscription grace period, suspension and recovery. License testing on the exact Play distribution path is separate from host checks and physical low-end-device validation. Google Play handles subscription management. Android uses Play's owned purchases and verifies their signatures on-device. The Brink Worker currently handles App Store access, including existing linked iPhone purchases. Play purchases do not sync to the Worker or iPhone.
6. Verify existing iPhone access, no entitlement, unlinking and revoked or expired entitlements against the production Worker. Update privacy and Data safety for the final Play purchase behavior and check the public listing against the products and benefits actually shipped.

## RevenueCat for Android

RevenueCat accepted the Google Play service credentials for `com.brinkpod.app` (`app2650fc72cd`) in the existing Brink Podcast Player project. The dedicated service account has app-scoped access in Play Console. Authenticated Play Developer API requests verified that the monthly and yearly base plans and the lifetime `buy` option are active. [Google Play credentials setup](https://www.revenuecat.com/docs/service-credentials/creating-play-service-credentials)

Google Play real-time developer notifications use `projects/trans-aurora-476703-a4/topics/brink-play-rtdn` for subscriptions, voided purchases, and all one-time products. Google Play has Publisher access to this topic, and the Brink RevenueCat service account has Pub/Sub Editor and Monitoring Viewer in the Cloud project. RevenueCat created `RevenueCat-Subscriber-app2650fc72cd` and showed **Connected to Google** after a Play Console test notification. Its **Last received** timestamp was November 30, 2026 at 2:31 p.m. IST (09:01 UTC). [Brink Android app in RevenueCat](https://app.revenuecat.com/projects/a7b41efb/apps/app2650fc72cd)

`brink_plus:monthly`, `brink_plus:yearly`, and `brink_plus_lifetime` are attached to the existing `brink_plus` entitlement and the corresponding monthly, annual, and lifetime packages in the default offering. Lifetime is non-consumable. [Google Play product setup](https://www.revenuecat.com/docs/getting-started/entitlements/android-products)

The archived 0.1.1 (2) bundle includes Play Billing. Inspection found the RevenueCat Google SDK key format in the signed build 4 and build 5 bundles. The last recorded Play status for build 2 was **Available to internal testers**, with the owner on the Internal and License testing lists. Play reported a non-blocking warning about missing native debug symbols. [Internal release](https://play.google.com/console/u/0/developers/7304997611286835222/app/4972503664641143397/tracks/4701246447913705558/releases/2/details)

Set `BRINK_REVENUECAT_GOOGLE_PUBLIC_SDK_KEY` in the Play build environment or `brinkRevenueCatGooglePublicKey` in Gradle properties. The app reports purchases through RevenueCat after verifying active Play ownership. Brink handles checkout, acknowledgement, restore, and access through Play Billing. RevenueCat uses an anonymous app user ID. Purchase, restore, and reporting on the Play-distributed 0.1.1 build still need device verification with the license tester. [RevenueCat observer mode](https://www.revenuecat.com/docs/migrating-to-revenuecat/sdk-or-not/finishing-transactions)

### Purchase and restore on 0.1.1

1. Open the Internal testing opt-in on an Android phone with the owner’s Google account, then install or update from Play and confirm version 0.1.1. The plans are configured for the India Play catalog. Use the same Google account in the checkout sheet and proceed only when it shows a test purchase and **Test card, always approves**. [Internal opt-in](https://play.google.com/apps/internaltest/4701246447913705558) · [Play Billing testing](https://developer.android.com/google/play/billing/test)
2. In **Profile → Brink+**, test **Monthly** first. Select it, tap **Continue with Google Play**, and verify that the paywall shows **Your Brink+ access is active**. Reopen Brink+ and tap **Restore from Play**. Expect **Your Google Play purchase was restored** without a second checkout. For a clean restore test, use a fresh Play install on a spare device signed in to the same Google account. The paywall can detect ownership automatically before the restore button is tapped.
3. Cancel the monthly sandbox subscription in **Play Store → Payments & subscriptions → Subscriptions** after verifying restore. Wait for its current test period to end and for the plans to reappear in Brink+. Repeat purchase and restore for **Yearly**, then cancel it and wait for expiry. The default sandbox renewal periods are about five minutes for monthly and 30 minutes for yearly. Test **Lifetime** last because active Brink+ ownership hides the purchase choices and the lifetime test purchase has no expiry. [Subscription testing](https://developer.android.com/google/play/billing/test#test-subscriptions)
4. In RevenueCat, enable **Sandbox data** and check for a Google Play purchase for each matching product. The restore rechecks ownership, so it should not create another charge or purchase event. Once real-time notifications are connected, close Brink after the first monthly receipt appears and check for its next sandbox renewal in RevenueCat. [Brink RevenueCat overview](https://app.revenuecat.com/projects/a7b41efb/overview) · [RevenueCat sandbox testing](https://www.revenuecat.com/docs/test-and-launch/sandbox)

## Release setup

### December 4 invited Closed beta

**6:00 a.m. IST launch target. Midnight IST readiness cutoff.** Confirm the active Play developer account and open the intended **Closed testing** track from the Brink app dashboard. The archived build 4 is suitable for owner smoke testing.

Closed testing → Alpha contains `0.1.1 (5) · Invited Closed Beta` as an inactive draft with bundle version code 5 and English release notes. The matching local archive is `Brink-0.1.1-5-play-signed.aab`. Bundletool validated package `com.brinkpod.app` and version code 5. Its signature matches build 4’s upload certificate. It contains the native Delete account resources, Play Billing permission and RevenueCat SDK configuration. The checksum is `20d39da814b3af36e3f3e36ad528163f2bf95371f615b9d487de6b6e4aad01a6`.

The current phone candidate is version code 6. Google sign-in and Drive connection are separate actions. Drive backups and restores are manual. New Apple sign-in and live library sync are disabled for this beta. Reconcile the declarations and reviewer access instructions with the signed artifact before submitting it. The app-ads answer and the public listing and feedback contacts have been saved. Google Play still requires the rating steps, target audience, privacy, app access and Data safety.

- Verify `com.brinkpod.app`, version code, upload certificate and test audience before uploading. Confirm App content, the public deletion URL and privacy disclosures, and check Publishing overview for the actual review and availability status.
- Once Play makes the candidate available, install it as an enrolled tester from the intended track. Record the build number, Play installer, device and Android version. Check guest onboarding, streaming, an airplane-mode download, and queue/playhead recovery after a long pause and process restart.
- Exercise Google and Apple sign-in and deletion with disposable accounts. Verify Brink+ checkout and restore with a Play license tester and a test payment instrument. Confirm the matching event in RevenueCat sandbox.
- Confirm the release is **available to testers** and installable through its Closed opt-in link before sending invitations. If review, device acceptance, or a required disclosure is still open at the cutoff, hold the external invitations.

**Release notes for the invited phone cohort**

> Try Brink's Android beta. Find or import podcasts, organize Up Next, and download episodes for offline listening. In Library Backup, you can connect Google Drive to save a copy or choose a previous version to restore. Please report playback interruptions, lost queue position, or trouble signing in or restoring a backup. Include your Android version and Brink build number.

### Play signing and track setup

Internal testing can begin before all public listing and app-content fields are complete. A build distributed exclusively on the Internal testing track is exempt from the Data safety form; complete the disclosures before closed, open, or production distribution. For a Play-signed OAuth smoke test use the **Internal testing track**, not **Internal app sharing** (which re-signs with a separate test certificate). Managed publishing does not hold an internal rollout. Verify the package and the intended private testers before publishing a release.

1. In Play Console, confirm the existing app/package and check **Testing → Internal testing**, app content requirements, and whether the production track is locked.
2. Use the app's signing gate and the private upload key on the build machine. Keep private keys, browser credentials, and token material out of handoffs.
3. For Google OAuth, match the Play **app signing certificate SHA-1** to package `com.brinkpod.app` and verify the Web client ID against the Worker audience. Test both provider flows on the Play-distributed build.
4. The owner is the sole selected internal tester. Distribute only through that private track and verify guest playback, both sign-ins, opt-in Drive, unlinking/deletion and restore.
5. If Google's new personal-account rule applies, maintain at least 12 closed-test opt-ins continuously for 14 days before requesting production. Internal testing doesn't count. Verify what the app dashboard requires.

## Form-factor artifacts

Use the existing Brink Play app record for `com.brinkpod.app`. The development package is `club.cred.brink`. Current source targets SDK 37. The phone, Wear, native Automotive, and TV use version codes 6, 100001, 10000006, and 20000006 respectively. Confirm package, version, target SDK, and device eligibility from each signed bundle before upload.

- **Phone bundle:** first private Internal testing milestone; verify adaptive layouts on tablet and desktop/Googlebook separately. Android Auto projection comes from this bundle with its own opt-in and head-unit test.
- **Wear, Android TV and native Automotive:** use their respective bundles and appropriate dedicated tracks on the same Play app record. Prepare actual per-surface captures (and a TV banner), verify form-factor eligibility and do not opt in based on the phone-only asset pack.

## References

- [Play listing fields](https://support.google.com/googleplay/android-developer/answer/9859152)
- [Play preview assets](https://support.google.com/googleplay/android-developer/answer/9866151)
- [Play App Signing](https://support.google.com/googleplay/android-developer/answer/9842756)
- [Play testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
- [Play account deletion](https://support.google.com/googleplay/android-developer/answer/13327111)
- [Internal testing setup](https://support.google.com/googleplay/android-developer/answer/9845334)
- [Data safety requirements](https://support.google.com/googleplay/android-developer/answer/10787469)
- [Internal app sharing certificate](https://support.google.com/googleplay/android-developer/answer/9844679)
- [Managed publishing exceptions](https://support.google.com/googleplay/android-developer/answer/9859654)
- [Google Play payments guidance](https://support.google.com/googleplay/android-developer/answer/10281818)
- [Merchant setup](https://support.google.com/googleplay/android-developer/answer/3092739)
- [Play Billing setup](https://developer.android.com/google/play/billing/getting-ready)
- [Play subscription requirements](https://support.google.com/googleplay/android-developer/answer/9900533)
- [Play Billing testing](https://developer.android.com/google/play/billing/test)
- [Native capture guide](https://developer.android.com/google/play/requirements/screenshots-android-cli)
- [Dedicated form-factor tracks](https://support.google.com/googleplay/android-developer/answer/13295490)
- [Android Auto and Automotive distribution](https://developer.android.com/training/cars/distribute)

## November 29 release verification
- The signed-in Play Console already has **Brink: Podcast Player** as `com.brinkpod.app`. Use that listing; do not create a duplicate. The old `club.cred.brink` ID above is the local development install, not the store package.
- The first private phone release is version 0.1.0 (1), targeting SDK 37. Play shows it as available on Internal testing. Version code 1 is used. Play also reported missing native debug symbols as a non-blocking warning. [Internal opt-in](https://play.google.com/apps/internaltest/4701246447913705558)
- `-Pbrink.playPackage=true` produces the Play identifier for local QA; `-Pbrink.requireReleaseSigning=true` also selects it and requires the separate upload key. Play re-signs APKs for distribution. Register the Play app signing fingerprint(s), not the debug or upload certificate, for the Play installation's Google OAuth client.
- Run distribution builds and tests from an isolated source snapshot when another local task is building the development package. This prevents clean/test artifacts from being evaluated with stale generated package configuration.
- The owner authorized and the Console confirmed the version 1 rollout to their sole internal test account. Recheck declarations and restricted access before any wider beta.

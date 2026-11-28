# Brink on Google Play: draft handoff

Nothing in this packet is submitted, published, or approved. Use the approved developer account Gowtham reported and open Brink's dashboard. Confirm the app record before creating a duplicate.

## Store presence

| Field | Draft or decision |
|---|---|
| App name | Brink: Podcast Player |
| Package | `club.cred.brink` matches Android Manifest/Gradle. Confirm exact package before first upload. |
| Default listing | English (United States). No claim that all 40 launch languages are ready. |
| App or game | App |
| Category | Music & Audio (podcast player); select only relevant tags actually offered by Console. |
| Download price | Proposed free download; do not set paid SKU, change price, or declare Android Brink+ sales without confirmation of the launch model. |
| Website | https://trybrink.app/ |
| Public app support | support@trybrink.app, as listed on Brink's public website. Do not use a private account email or change the developer's legal profile. |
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
- **Account deletion:** Sign-out is not deletion. The Worker has an authenticated deletion API; the Android UI and a public deletion-request URL still need verification/implementation. Confirm Apple token revocation for applicable accounts and identify which user-controlled Drive copies remain. Do not invent a public URL or declare deletion done.
- **Other Console classifications:** Confirm news/health/financial declarations and permissions against the exact app and intended category. Do not classify third-party podcast topics as content published by Brink or provide policy answers by analogy.
- **Developer account:** Keep legal identity, trader status, verified phone/address and contractual declarations with the account owner. Do not republish any private address or verify identity via chat.

## Brink+ and payments

- The current Android source's “Brink+ from iPhone” flow checks an existing linked App Store entitlement through the Brink Worker. The Android app dependency declarations do not include a direct Play Billing or RevenueCat SDK. Do not treat the iOS sale or account login as proof of Android purchase, price, or recovery availability.
- On the exact Play-signed candidate, check packaged dependencies and the manifest. Separately test existing active or lifetime access, no entitlement, unlinking, and a revoked or expired entitlement against the production Worker. Confirm App Store verification and renewal/refund notifications independently from Google sign-in and Drive.
- Keep Brink+, checkout and pricing out of the launch listing until the corresponding flow is verified. If Android checkout is approved separately, configure and test Play products using license testers and review applicable payments policy before publishing claims. This draft does not configure products or enable sales.

## Release setup

Internal testing can begin before all public listing and app-content fields are complete. A build distributed exclusively on the Internal testing track is exempt from the Data safety form; complete the disclosures before closed, open, or production distribution. For a Play-signed OAuth smoke test use the **Internal testing track**, not **Internal app sharing** (which re-signs with a separate test certificate). Managed publishing does not hold an internal rollout. Stop at the draft, verify the package and intended private testers, and do not roll out without authorization.

1. In Play Console, confirm the existing app/package and check **Testing → Internal testing**, app content requirements, and whether the production track is locked.
2. Configure the private upload key on the build machine; use the app's signing gate. The current local bundle is unsigned and is not an upload-ready artifact. Do not include private keys, browser credentials or token material in a handoff.
3. For Google OAuth, capture Play's **app signing certificate SHA-1**, not the upload or debug SHA-1. Set matching Android credentials for `club.cred.brink` and the Web client ID/Worker audience. Deploy and verify both provider routes prior to promising login on a signed build.
4. Decide the internal test audience, distribute only through the intended private track when authorized and verify guest playback, both sign-ins, opt-in Drive, unlinking/deletion and restore. No internal enrollment or rollout is claimed here.
5. If Google's new personal-account rule applies, maintain at least 12 closed-test opt-ins continuously for 14 days before requesting production. Internal testing doesn't count. Verify what the app dashboard requires.

## Form-factor artifacts

Keep a single Brink app record for `club.cred.brink`. In PR source `1c2cf09`, the phone, Wear, native Automotive, and TV modules use that app ID and target SDK 36, with version codes 1, 100001, 10000001, and 20000001 respectively. Wear's namespace is not a separate package. Recheck package, version code, target SDK and device eligibility on the exact signed artifacts before upload; these are source values, not release receipts.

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
- [Play Billing testing](https://developer.android.com/google/play/billing/test)
- [Native capture guide](https://developer.android.com/google/play/requirements/screenshots-android-cli)
- [Dedicated form-factor tracks](https://support.google.com/googleplay/android-developer/answer/13295490)
- [Android Auto and Automotive distribution](https://developer.android.com/training/cars/distribute)

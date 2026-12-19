# Brink on Google Play
16 December 2026 · Android · com.brinkpod.app

## Decide what to measure

Use first-time installers as the working definition of installs. Track Play listing visitors and acquisitions by country, language and source on the same date range. Keep reinstalls and first opens separate. Track retained first-time installers after one day so that a good headline cannot mask quick uninstalls. Use aggregate Console data. No extra tracking is needed.

The floor is 10,000 every public month. Six months at that pace would yield 60,000. The following illustrative ramp reaches 100,000. It assumes all installs pass through the listing and a constant 25% visitor conversion rate. Replace that assumption once production data arrives.

|Public month|Monthly goal|Total|Visitors needed|
|---|---:|---:|---:|
|1|10,000|10,000|40,000|
|2|12,000|22,000|48,000|
|3|15,000|37,000|60,000|
|4|18,000|55,000|72,000|
|5|21,000|76,000|84,000|
|6|24,000|100,000|96,000|

At 20% conversion the monthly floor needs 50,000 visitors. At 30% it needs 33,334. Month one needs about 334 installs per day over 30 days. [Try different conversion rates and actuals](pace.html).

## Priorities

1. **Production access.** Console showed 12 testers for seven continuous days, with the application disabled. Maintain at least 12 opted in for 14 consecutive days and document real test feedback and resulting fixes. Earliest application on the observed trajectory is 23 December, subject to Console confirmation. Allow time for approval and release review. [Closed testing](https://support.google.com/googleplay/android-developer/answer/14151465?hl=en)
2. **First week in production.** Establish a baseline by market and source. The small test audience produced 85 listing visitors and 89.4% conversion over 28 days. Do not use that rate for forecasts. The separate Grow view showed 223 device impressions, 185 acquisitions, 75 first opens and 36 active devices. These counts have different scopes and are not consecutive steps of one measured funnel.
3. **Reach.** Start with English, Hindi, Telugu, Brazilian Portuguese, Latin American Spanish and Japanese as a test portfolio. Re-rank weekly using actual audience size and retained installs. For each, prepare a short local listening example for the Brink site, a creator demo and an approved community post. Link directly to the listing with separate campaign identifiers. Seek permission for creator assets. No outreach or ad spend has been initiated. If visits are below target with healthy conversion, prioritise distribution. At 25%, 10,000 visitors could only yield 2,500 installs.
4. **Conversion.** In the highest-volume language, compare the existing first three images with Player, Library, Show. Keep the last two, captions and text constant. Test an alternate topic separately, holding show art and layout steady when possible. Then compare the new privacy-led short line against the previous feature-led one. Keep the precise privacy statement in both full descriptions. Run each test for at least a full week and until results are conclusive. Compare retained installers, review first-day loss and stop if a variant harms retention. No test winner exists yet. [Play listing experiments](https://google.play/business/store-listing-experiments/)
5. **Retention.** If installs rise and first opens or retained users lag, investigate startup, guest listening, finding a first episode, playback and offline downloads on entry-level phones. Each week recalculate the remaining installs per day and traffic needed.

## Why these words and topics

[Market evidence](market-research.csv) pairs each draft with the previous short line, creative details and country chart where available. The 66 Apple Podcasts storefront snapshots are dated 16 December. Counts refer to entries by primary category, with up to 50 entries per chart. These are directional clues about available shows. They do not measure Android search volume, audience share or conversion. Chart links update over time. [Archived category and title data](chart-sample.csv) preserves this sample. For Amharic, Bangla (Bangladesh), Dari and Persian (Iran) the examples use directory content without an assumed country ranking. A national chart cannot establish an individual language community’s preferences.

- India uses language preference across states and US screenshots for English. A [report on regional audio and commuting](https://economictimes.indiatimes.com/industry/media/entertainment/regional-languages-legacy-voices-commute-listening-shape-indias-audio-habits-in-2025/articleshow/126034856.cms) informed the Hindi metro example and Indian English language folders. Telugu opens on film conversation and Malayalam on an unfinished story. These are creative hypotheses. The reporting covers audio more broadly.
- Japan’s [Otonal and Asahi survey](https://otonal.co.jp/podcast-report-in-japan06) finds roughly four in five listeners combine listening with another activity. The queue example lets a listener finish washing up without touching the phone. A comedy player and a language question give that benefit a setting.
- Brazil’s [abPod survey](https://abpod.org.br/podpesquisa/) highlights news and entertainment among respondents. Pair morning news with a lighter conversation on the way back. Test downloading on Wi-Fi against a queue-led message.
- Spain pairs history with football. Mexico supplies the regional Spanish chart and the opening uses the punchline of a conversation. US Spanish focuses on a bilingual household. Test separately when traffic permits.
- Québec uses “balados” and a weekend listening plan. France uses “podcasts” with an interview and football. The Netherlands pairs daily reporting with football. Poland mixes books, science and history. Review each translation with a fluent editor before launch, particularly regional idioms and right-to-left layouts.

## Featuring and release checks

There is no guaranteed editorial placement. Review country and device eligibility separately. [Google’s quality framework](https://developer.android.com/quality/core-value) and [preview asset rules](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en) guide these checks.

|Area|Evidence and remaining checks|
|---|---|
|Eligibility and policy|Console showed no policy issues and app content up to date. Recheck age rating, audience, ads declaration, permissions, app access, target API, support contacts, account deletion, privacy policy and Data safety against the actual release and SDKs. Confirm artwork and publisher rights. Chart inclusion supplies no licence.|
|Positioning|Music & Audio category, Music & audio tag selected and external marketing enabled. Use natural search terms in each language. Avoid rank, price, endorsement and keyword lists. Drafts checked against 30/80/4,000 limits. [Metadata](https://support.google.com/googleplay/android-developer/answer/9898842?hl=en)|
|Claims|Brink adds no ads. Publishers can include their own. Brink does not track users across other companies’ apps or sites. Guest listening is available. Sign-in, cloud backup, messaging and podcast host requests make zero data collection a broader claim than the evidence supports. Confirm final behaviour against the release build.|
|Phone screenshots|Five per locale, 9:16 portrait at 1152 × 2048 or 1440 × 2560, above the four-image 1080 × 1920 recommendation threshold. Keep real UI prominent in the first three and captions within 20%. Check thumbnail legibility, no clipped content, no outdated episodes, no purchase or install prompts. Exclude text-only posters. Verify the inherited English set against the release and hold partial Romansh until parity.|
|Other graphics|Confirm a distinct 512 × 512 app icon and 1024 × 500 feature graphic. Check safe cropping, contrast, localized text and accessible alt text. Avoid duplicated logos, device mock-ups on the feature graphic and promotional claims. If using a preview video, open with actual UI and check subtitles, rights and muted playback. Add real device-specific assets for any supported tablet, foldable, TV, Wear, car or XR distribution.|
|Experience|Verify navigation and Back, first run, TalkBack, large type, contrast, RTL, interruptions, media controls, background playback, offline recovery, rotation, resizing, update and library preservation. Check ANRs, startup, battery, low memory, network use and playback on physical low-end hardware. Capture emulator results cannot establish physical performance.|
|[Android vitals](https://support.google.com/googleplay/android-developer/answer/9844486?hl=en)|Stay below 1.09% user-perceived crashes and 0.47% user-perceived ANRs overall, and 8% for each per phone model. Monitor excessive partial wake locks against 5% and review eligible audio exemptions. The console showed no values for these or low memory. Investigate 1.41% excessive background network usage.|
|[User metrics](https://developer.android.com/quality/core-value/user-metrics)|Some Play surfaces use DAU/MAU above 8% and user loss below 5%. Observed 71.21% and 4.34% during limited testing. Recheck with sufficient production data, including ratings, recurring reviews and support response.|
|Publishing|Confirm the active locale, five screenshots and both descriptions after import. Review Publishing overview and policy findings before submitting. No production release or featuring has been verified.|

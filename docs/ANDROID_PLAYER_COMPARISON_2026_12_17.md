# Android podcast players · 17 December 2026

This review covers public repositories, app listings and support documentation. It includes commercial apps, open-source players and specialist clients. No single directory covers every Android player. A missing feature in a listing is inconclusive. I inspected the source of GlassCast and Brink for the implementation comparison. The remaining entries describe published features, without hands-on testing.

## Decisions for Brink

| Listener need | Evidence | Implementation |
|---|---|---|
| Avoid replaying an old episode under a new title | [GlassCast HeardBefore](https://github.com/anixitea/GlassCast-for-Android/blob/aeb3df232f49540e03478e8cd61dfcb3aef29336/app/src/main/java/com/glasscast/app/data/HeardBefore.kt) | Show a possible rerun on episode rows and offer Mark as played or Not a rerun in details. The listener decides. |
| Find unfamiliar shows in a familiar genre | [GlassCast Discover](https://github.com/anixitea/GlassCast-for-Android/blob/aeb3df232f49540e03478e8cd61dfcb3aef29336/app/src/main/java/com/glasscast/app/ui/DiscoverScreen.kt), [Pocket Casts](https://support.pocketcasts.com/knowledge-base/subscribing-to-podcasts/), [YouTube Music](https://support.google.com/youtubemusic/answer/6313542) | Rank genres locally, mix regional charts and offer a long-press dismissal. Let the listener reset hidden recommendations. |
| Keep different listening routines separate | [Podcini.A](https://f-droid.org/en/packages/ac.mdiq.Podcini.A/), [Podcast Republic](https://www.podcastrepublic.net/faqs), [Castbox](https://helpcenter.castbox.fm/portal/en/kb/castbox-help-center/listeners/playback/functions) | Create, rename, switch or delete named queues in Up Next. Switching preserves the current episode and replaces the waiting list. |

### Rerun detection

Brink uses the GlassCast title cleanup, common-title exclusion and similarity thresholds. A finished episode must belong to the same show and predate the candidate when its date is known. Exact normalized titles can match despite runtime changes. A fuzzy match requires a candidate of at least five minutes, a runtime difference of at most four seconds and at least 60% word-set overlap. A candidate with 30 seconds or more of saved progress is excluded. This works without downloading audio.

Brink reads retained catalog entries, including older episodes that left a publisher feed. Its history alone has no title to compare if all the metadata is gone. The window per show covers up to 256 recent unplayed candidates and 512 completed originals. Twelve shows’ match sets can stay cached. There is no automatic skip.

### Made for you

A followed show contributes once per distinct genre. A play in the last 14 days raises its weight from one to three. The first mix draws from three leading genres and the regional chart. New picks shuffles each pool and rotates in a lower-ranked genre when available. Follows and hidden picks are excluded. Without a follow, ordinary Discover remains available.

Brink uses its existing regional Apple chart requests, capped at 24 entries per chart. GlassCast requests 30 or 50. Genre choices influence which chart requests leave the device. The app does not send the listener’s episode history for ranking. Brink uses its bounded listening history of up to 500 entries and shows up to 15 mixed recommendations.

### Named queues

Only the active list uses the established Up Next sync path. Parked queues are device-local, outside portable backups. The picker supports 16 queues including Main. Only pending IDs are parked. Existing queue history limits apply. A switch removes the current item from the incoming list and skips unavailable episodes. A completely unavailable nonempty list is rejected. A matching playback save parks the outgoing list and updates the active name in one database transaction. Auto-add and external player controls continue to target the active list.

### Source terms

The rerun detector and genre-ranking code are adaptations of GlassCast at aeb3df2, licensed under GPLv3. See the [notice](../android/app/src/main/assets/licenses/glasscast/NOTICE.txt) and [license](../android/app/src/main/assets/licenses/glasscast/GPL-3.0.txt). Resolve combined-work distribution terms before shipping.

## Other Android approaches

| Area | Examples and ideas |
|---|---|
| Queue behavior | [Podcast Addict](https://podcastaddict.com/faq/320) offers continuous playback modes. [Pocket Casts](https://support.pocketcasts.com/knowledge-base/playing-episodes-and-managing-your-queue/) supports bulk actions in Up Next. [PodDroid](https://play.google.com/store/apps/details?id=com.appcraft31.poddroid) creates a queue for an available time slot. Brink already has a time filter. |
| Playlists and offline listening | [Player FM](https://support.player.fm/hc/en-us/articles/10413943652251-Player-FM-How-does-Play-Later-work-Why-do-you-say-it-s-better-than-a-traditional-download-button) connects Play Later to downloads. [Podurama](https://podurama.com/), [Podbean](https://help.podbean.com/support/home), [Podcast Guru](https://podcastguru.io/podcast-guru-android/podcast-guru-2-3-2-release-notes-android/) and [Tsacdop-Fork](https://f-droid.org/en/packages/dev.lojcs.tsacdop/) document playlist tools. |
| Personal discovery | [AuralListen](https://f-droid.org/en/packages/io.github.rainerwingel.aurallisten/) identifies shows listeners rarely skip. [Goodpods](https://play.google.com/store/apps/details?id=com.goodsearch.goodpods) and [Spotify](https://support.spotify.com/al/article/podcasts-and-shows/) offer recommendations. [Podimo](https://play.google.com/store/apps/details?id=com.podimo) also curates content for kids. |
| Learning | [Snipd](https://www.snipd.com/all-features) surfaces highlights and books mentioned. [Podcini](https://f-droid.org/en/packages/ac.mdiq.Podcini.A/) offers spaced repetition. [Anytime](https://f-droid.org/en/packages/uk.me.amugofjava.anytime/) supports transcript search and follow-along. |
| Listening together | [ListenTogether](https://f-droid.org/en/packages/io.gitlab.listentogether/) lets guests join a synchronized session in their browser. [Fountain](https://play.google.com/store/apps/details?id=fm.fountain.apps) lets listeners share clips with followers. |
| Live programming and creator support | [Podverse](https://f-droid.org/en/packages/com.podverse.fdroid/) has live streams and cross-app comments. [XMRPod](https://f-droid.org/en/packages/com.xmrchat.xmrpod/) combines live audio and tipping. |
| Library ownership | [AntennaPod](https://antennapod.org/documentation/general/app-permissions) can access a specific local folder. [Podium](https://github.com/aimok04/podium) supports gPodder and Nextcloud. [Audiobookshelf](https://github.com/advplyr/audiobookshelf) offers a self-hosted multi-user library. |
| Radio and reading | [Öffi Sounds](https://f-droid.org/en/packages/de.oeffisounds.app/) integrates public broadcasters. [Castmix](https://play.google.com/store/apps/details?id=com.ncaferra.podcast) and [Moon FM](https://play.google.com/store/apps/details?id=fm.moon.app) combine radio and podcasts. [PodAura](https://f-droid.org/en/packages/com.skyd.anivu/) also handles written RSS articles. |
| Simplicity and accessibility | [Escapepod](https://f-droid.org/en/packages/org.y20k.escapepod/) uses two principal screens. [Podcasts](https://f-droid.org/en/packages/live.fourthepeople.podcasts/) follows Google Podcasts’ navigation model. [Homer](https://f-droid.org/en/packages/com.studio4plus.homerplayer2/) lets a caregiver configure a simplified interface. |
| Playback | [OpenPod](https://github.com/schreck/openpod) refreshes when Android Auto connects. [FocusPodcast](https://f-droid.org/en/packages/allen.town.focus.podcast/) includes mono downmix and silence trimming. [Podcast Go](https://play.google.com/store/apps/details?id=sanity.podcast.freak) emphasizes downloads and genre browsing. |

The strongest additional idea for Brink is a listening session guests can join from a browser. It would need separate work on access, private feeds and synchronization.

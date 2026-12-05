# Brink on Wear OS

Brink runs over the watch’s own internet connection. The home screen puts Discover, Your podcasts, Listening history and Downloads first. Phone remote and paired library features are still available.

| Surface | Supported on the watch |
| --- | --- |
| Discover | Browse the local storefront’s podcast chart, search by name or enter a podcast RSS link with the watch’s keyboard or dictation. |
| Your podcasts | Follow and unfollow, see follows offline, and open paged episode listings. Brink keeps a bounded metadata cache for recently opened feeds. |
| Playback | Stream directly or play a saved copy. Continue from listening history or reopen the last player. Native Media3 controls include seeking, playback speed, effects, sleep timer and system audio output selection. |
| Downloads | Download eligible HTTPS audio over Wi-Fi or cellular for offline playback. The watch keeps its existing storage budget. |
| Library sync | Sign in with Google under Watch settings → Library sync. Brink syncs follows, listening positions and completion with compatible clients signed into the same library. Audio files stay on the device that saved them. |
| Paired features | Phone remote, paired library search, Up Next, handoff and private phone-file transfer remain available. |
| Tile and complication | Open downloaded episodes from the watch face or tile. System media controls use the watch’s media session. |

Set `brinkGoogleSyncClientId` or `BRINK_GOOGLE_SYNC_CLIENT_ID` to enable Google sign-in. The OAuth audience must be registered with the Brink sync service. Discovery, follows, streams and downloads also work in guest mode. An older Android installation that saved its library to Drive needs the updated Android app to publish that library to live sync. Drive backup recovery is available on the phone.

Feed parsing reads small windows. SQLite stores follows, playback history and pending edits as separate rows. A sync page applies in one transaction with its cursor. An edit made during a sync request stays queued for the next pass.

Manual device checks cover watch-only Wi-Fi or LTE, Google sign-in, cross-device changes while the phone is offline, Bluetooth output, downloads without connectivity, and round-watch navigation at large text sizes.

## Material 3 Expressive design

The watch follows the [M3 watches guidance](https://m3.material.io/foundations/watches/overview). Shared pieces are in `BrinkWatchM3.kt` and `BrinkWatchPlayer.kt`.

- Scrolling screens show the time, a page title, a scroll indicator and rows that change shape as they scroll. The main action, such as Play, Resume, Try again, Discover or Next page, is an edge button.
- The watch player and phone remote don't scroll. A progress ring follows the screen edge and leaves a gap at the bottom for the edge button. Skip back, play/pause and skip forward are a button group whose pressed button widens and changes shape. More opens playback settings.
- Playback settings use radio buttons for speed and sleep timer, switches for trim silence and volume boost, and button pairs for speed and volume steps.
- Removing a downloaded episode asks for confirmation first. Cancelling an unfinished download doesn't.
- Margins are a percentage of the screen width. Screens 225 dp and wider show an extra line of titles. Play/pause, saving and confirmations use system haptics.
- Show, episode, player and playback settings screens take colour from the show's artwork. The canvas stays black. A saturated accent is used for play/pause, progress, Follow and the main edge button. A dark tint of the same hue is used for tonal controls and a soft glow behind the player. The player's More button is tonal. When a show screen opens, the watch fetches one small cover. If the show is unfollowed and came from the phone's history, it first reads the feed header for the cover link, at most 512 KB and stopping at the first episode. It fetches the cover (the 100 px version for Apple-hosted art, at most 1.5 MB) and samples it at 48 px. It keeps only two colours per show, for up to 300 shows. A colour family needs 1/14 of the cover. Skin tones and near-greys count a quarter as much as designed colour, and the family must include some designed colour, so black-and-white photo and portrait covers stay monochrome. These rules were tuned against 71 top-chart covers. Covers with no clear colour family, phone library episodes and failed fetches stay monochrome. Home and lists stay monochrome.
- Watch settings and Library sync use Brink's fixed pastels (lavender, peach, sky, blush, butter) with black text, never wallpaper colour.
- The tile uses protolayout-material3. It has a primary layout, a title card for the next saved episode and an edge button. Its colour scheme is the same fixed monochrome as the app.

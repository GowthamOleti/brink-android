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

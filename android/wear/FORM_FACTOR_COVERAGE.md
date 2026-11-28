# Wear OS screen coverage, November 26

Wear is a native companion and offline player, not a scaled-down phone layout. The watch's own library and playback work for saved audio after the phone disconnects. It is not a standalone podcast discovery or account client. The phone library is paged over the local paired transport.

| Surface | Present in this checkout | Still to finish or verify |
| --- | --- | --- |
| Home | Phone and watch playback destinations, Up Next, local storage count, conditional phone library, and independent Watch settings. | Round small/large watches, large text, rotary scrolling and TalkBack. |
| Phone remote | Phone title/status, play/pause, skips, progress, save current episode. | Control after phone process death, stale state and reconnect on actual Data Layer. |
| Phone library | Paged podcasts, playlists, liked items/collections and save to watch. | Real large library paging, restoration and disconnected/resume behavior. No full independent search or discovery. |
| Up Next | Bounded preview, copy/download/open on watch, play chosen item on a supported phone. | Test idle phone, active playback and queue changes. No on-watch reorder/removal. |
| On watch | Offline saved episodes and statuses; Watch settings entry also covers Tile/complication launches. | Real storage pressure, local playback without phone and cancellation after a reboot. |
| Episode | Resume, download retry/cancel/removal, completion, explicit sync conflict resolution, and handoff to phone. | Transfer interruption and resumption, no duplicate progress on retry, safe playback handoff on a physical paired set. |
| Watch player and playback options | Local playback, skips, position, speed presets/adjustments, trim silence, volume options, sleep timer and phone handoff. | Bluetooth and speaker/output selector, lock/ambient, timer while backgrounded, reconnect and suspend. No chapter navigation or transcripts. |
| Watch settings | Automatic phone sync persists independently of playback. Manual sync can be triggered on a compatible reachable phone if the watch has a saved entry, even with automatic sync off. | Actual WorkManager scheduling and state after force-close/reopen, update/missing phone copy. |
| Tile and watch-face complication | Local saved count and watch library links; media session supplies playback integration. | Freshness, permissions, taps from a warm task, media controls, time-to-resume after restart. |

Acceptance order: first install same-signed phone/watch builds on real hardware and verify playback, sync, private transfers, Tile/complication and Bluetooth; then audit round-watch layouts and rotary input. Defer direct account/discovery/transcripts to separate watch-native designs rather than copying desktop and phone flows into the watch UI. The watch is its own Android module and needs separate locale coverage alongside the handheld 40-language work.

Host validation for this pass: offline debug APK, unsigned release AAB, Wear debug lint (zero errors), 40 watch host tests and the unchanged 18-test protocol suite. No watch/emulator UI, Bluetooth, pairing or installation checks were run.

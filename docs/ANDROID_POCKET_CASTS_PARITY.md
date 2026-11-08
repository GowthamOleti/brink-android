# Pocket Casts parity tracker

Reference: pinned open-source Android revision `154161cf16c31208406043d6fcf6c0188cb13bc8`. This tracker describes implemented areas and remaining engineering scope; an area marked partial does not imply full parity with every upstream edge case or service.

| Area | Brink status | Remaining work |
| --- | --- | --- |
| Playback/session recovery | Implemented core | Device stress tests for audio focus, interrupted streams, process death and OEM power limits |
| Streaming disk cache | Implemented bounded read-through cache | Measure hit rate and cold-start timing across slow networks |
| Automatic downloads/cleanup | Implemented conservative opt-in policies | Broader scheduled download rules and storage-management parity |
| Bulk actions | Implemented bounded selection, plus whole-show mark listened | Remaining upstream contextual shortcuts and archive semantics |
| Folders and smart playlists | Implemented local collections/rules | More filter dimensions, ordering options and sync |
| Playback effects/settings | Implemented speed, trim levels, voice boost, show overrides, skips and headphone actions | Real-device audio/remote regression matrix; upstream time-saved reporting |
| Bedtime | Implemented presets, custom/count timers, fade, extension, restart, auto restart and shake | Screen-off/OEM sensor and boundary stress testing |
| Bookmarks | Implemented episode sheet, notes, timestamp seeks and headphone capture | Cloud sync and additional bookmark sharing/export workflows |
| Chapters/transcripts/show notes | Implemented core parsing, artwork and player display | Broader publisher-format fixtures and all upstream transcript interactions |
| Up Next | Implemented durable queue, long-press reorder, bulk operations | Complete upstream queue history/shortcuts and cloud behavior |
| Search/discovery | Implemented Brink search and discovery | Upstream catalogue breadth, recommendations and account-backed discovery |
| Show controls | Implemented follow, priority, notifications/settings and listened status | Full archive/retention behaviors and every upstream show preference |
| Import/export | Implemented Brink backup/recovery and OPML subscription import | OPML export and broader external migration formats |
| Accounts and cross-device sync | Missing | Identity, conflict resolution, playback/collection sync and backend service |
| Cast | Missing | Route discovery, remote playback, recovery and queue synchronization |
| Android Auto / Automotive | Partial native media session | Full browsable catalogue, voice search and driving-safe flows |
| Widgets and shortcuts | Missing | Responsive widgets, launcher shortcuts and background refresh |
| Wear OS / TV / desktop / web | Missing | Separate clients and shared synchronization |
| Video and local file workflows | Partial local files | Video playback, PiP, audio/video switching and full file-management parity |
| Statistics and listening history | Partial local totals/history | Detailed reports, time-saved statistics and synchronization |
| Notifications/accessibility/localization | Partial | Full upstream interaction, TalkBack, large-text and language matrix |

The next implementation batches should close local archive/retention and download management gaps before adding service-dependent features. Keep catalogue work off the main thread, ID queries paged, queues bounded and automatic network/storage work opt-in for low-end phones.

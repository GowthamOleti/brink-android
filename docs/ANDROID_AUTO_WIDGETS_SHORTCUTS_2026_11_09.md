# Android Auto, widgets and launcher shortcuts

Reference: Pocket Casts Android `154161cf16c31208406043d6fcf6c0188cb13bc8`. `PocketCastsAutoBrowsePolicy.kt` is an MPL adaptation with exact modified source bundled in the app. The source manifest records original hashes and the behavioral references used for native widgets/shortcuts. No Pocket Casts account, analytics or Glance dependency is introduced.

## Android Auto

The existing playback service now implements Media3 `MediaLibraryService`, with one player, shared queue, persistence, audio effects and offline resolver. The phone app, car, widgets and launcher Resume all use this session.

The root contains Up Next, Podcasts, Playlists and Library. Podcasts includes followed shows/folders; Library includes Downloads, Liked, History and Files. Browsing supplies completion metadata and trusted local artwork URIs. Incoming playable requests resolve saved catalogue IDs and discard supplied media URLs/metadata. Own-app queue rebuilding preserves queues larger than 100 in chunks; external requests are capped at 100 items.

Each browse response has at most 50 entries, a metadata-size budget and explicit More entries. The host cannot be assumed to honor callback pagination. Episode scans use 128-preview windows without loading rich bodies or fetching feeds. Smart rules are respected; sort order applies within each source window, with continuation through the remaining windows. This does not claim an exact global smart-sort index. Local search uses bounded windows; voice first checks up to 128 followed show headers and the selected show's episode window, then falls back to the first local episode-search window. Search is local, not a full remote directory or arbitrary-size voice-search index.

Play/resume callbacks check restore epoch, command generation and durable session/progress revisions. Ordinary service startup restores a paused timeline; only an explicit Play starts audio. Explicit resumption can start the first detached queue entry. Cold restore resolves only saved current/queue IDs rather than rebuilding the whole catalogue. Existing queue items are never silently truncated.

Car next/previous commands use skip intervals independently of configurable headphone bookmark actions. The standard seek-back/forward commands also use current app/show intervals. The existing audio-focus, noisy-output, download protection, bedtime, replay and resume behavior remains shared.

Library access accepts the app UID, trusted controllers with verified package ownership, or supported release-signed car/assistant clients. Package names alone are insufficient. Artwork is read-only and restricted to trusted callers. Opaque known-identity URIs cannot read arbitrary paths, URLs or audio. Decoding is cache-only, sampled before allocation and bounded to 256 px; a bounded worker pool writes PNG pipes rather than embedding bitmaps in browse responses. Missing cached artwork falls back to a bundled image when available. No background publisher-art fetch is introduced.

## Home screen widgets

Compact and wide native RemoteViews providers support playback, empty, paused, buffering, error, offline and restore states. The wide widget adapts to a taller layout when resized. Artwork/title open the player through a direct activity PendingIntent. Controls connect to the shared session and use seek-back/forward rather than headphone next/previous bindings.

Widgets can be added from the launcher picker or Settings > Home screen. They use no periodic OS widget alarm, no per-second timer and no feed refresh. State changes coalesce; active playback progress updates at most every 15 seconds while a widget exists. Cold rendering reads only a small playback record and one preview, treating persisted playback as paused. Restore clears stale artwork and disables transport until safe.

At most two widget command connections can be pending. Acknowledgement, failure, timeout, cancellation and late callbacks release a controller/lease once. Artwork uses a two-image cache and cache-only IO. Large bundled raster fallbacks are sampled before allocation, just like cached publisher images.

## Shortcuts and entry points

Long-press launcher actions provide Up Next, Search and Downloads; Resume is dynamic when a valid saved episode exists and the launcher has capacity. Imported audio is eligible too. Publication is distinct/coalesced and avoids position ticks and startup catalogue scans. Device rate limits and unsupported launchers do not block playback.

Settings can request pinned Resume/Downloads shortcuts and widgets. Show settings can request a show shortcut. Pinning remains a launcher/user confirmation flow. Pinned stale shows and Resume targets are refreshed in bounded batches and fail safely when unavailable.

MainActivity handles cold and warm launches, preserves pending requests through configuration/process state, and consumes requests once after onboarding/library/restore/connection gates. Resume is idempotent and never toggles playing audio off. The standard media-play-from-search intent accepts bounded text only; caller URLs/media IDs are ignored and search resolution uses the same session callback. Notification taps open the typed Player destination.

## Platform and acceptance

The minimum remains Android 8.0 (API 26); compileSdk 37 is a build setting, not an Android 17 minimum. Material 3 Expressive components remain available on Android 12. Native artwork, widget and shortcut implementations retain API-26 fallbacks; supported blur effects remain optional and disabled for constrained devices.

Host verification covers bounded/continuation browsing, archive/smart/folder/queue behavior, incoming URL rejection, trust policy, cold resumption races, queued items, targeted restore despite an unrelated damaged preview, artwork URI/mode safety and raster allocation limits, widget states/commands/coalescing/timeouts, shortcut parsing/capacity and voice-intent validation.

No simulator, automated UI suite, Desktop Head Unit, real car, launcher placement or physical low-end-device acceptance was run. Pixel install/startup checks do not establish Android Auto certification or real launcher/widget visual quality; those checks remain manual. Store publication and Android Auto distribution review are outside this implementation.

The in-app mini player no longer shows the playback progress strip; its toolbar height shrinks to its content and stops receiving progress-animation inputs. Full-player progress remains.

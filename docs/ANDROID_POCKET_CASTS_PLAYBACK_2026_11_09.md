# Playback, bedtime, bookmarks and whole-show listened status

Implementation reference: Pocket Casts Android revision `154161cf16c31208406043d6fcf6c0188cb13bc8`. Adapted MPL source and attribution ship in the app; original paths and hashes are recorded in `android/pocketcasts-ui-source-manifest.json`.

## This batch

- The player’s speed button opens a native bottom sheet with global defaults and independent show overrides: 0.5–5× speed in 0.1 steps, four trim states, voice boost, skip intervals, show intro/outro skips and resume rewind.
- Headphone previous/next commands can skip backward, skip forward or save a bookmark, with optional confirmation sound after the save succeeds. Dedicated rewind/fast-forward commands still seek. Play starts without upstream's delayed button aggregation.
- Bedtime supports 15/30/60-minute presets, custom durations, episode/chapter counts, extension, restart, cancellation, a final five-second fade, optional restart within one minute and optional shake restart for active timed countdowns. Missing chapters fall back visibly to episode counting. Active timers do not transfer in backups; bedtime preferences remain device-local.
- Bookmark opens an episode-scoped bottom sheet. Add a timestamp, seek to a saved moment, edit its note or delete it. UI and headphone writes merge against the same latest durable bank.
- Show episode actions include **Mark all as listened** with confirmation. It covers the whole saved catalogue, regardless of pagination or filters. It streams ID pages into the existing completion set and commits once. Saved positions, listening history and totals are preserved; already-listened shows cause no extra write.

## Resource behavior

Idle bedtime owns no countdown task, sensor listener or chapter fetch. Active countdowns use monotonic elapsed time while alive; persisted deadlines recover after process loss. Only the last five seconds use a faster fade callback. Chapter metadata is requested for the current episode when a chapter timer needs it, with cancellation and stale-result guards. No entire-show audio prefetch or extra image buffers are introduced.

UI changes use the shared ordered persistence writer and restore epoch guards. Playback settings apply together in one storage transaction. Revision checks avoid repeatedly decoding unchanged bookmark/progress banks during player polling.

## Remaining parity

This batch is not a claim that every Pocket Casts feature exists. See `ANDROID_POCKET_CASTS_PARITY.md` for the remaining product areas. Physical-device behavior still needs manual checks, particularly Bluetooth controls, screen-off shake, chapter boundary timing and process death. No simulator or automated UI verification was performed.

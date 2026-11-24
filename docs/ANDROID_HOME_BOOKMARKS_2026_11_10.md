# Home releases and bookmark integration — 10 November 2026

## Home

The top carousel is exclusively for new releases from followed shows: the newest episode per show, published within the last seven rolling days, not in the future, unstarted, unplayed and unarchived. It holds at most eight cards, newest first with deterministic ID ties. Starting, completing or archiving that latest release does not pull older episodes from the same show into the carousel. Priority remains an Inbox filter; it does not promote backlog above new releases. Missing/unknown publication dates stay in the Inbox instead of being presented as new. The age boundary updates once a minute while Home is composed.

One eligible release uses a centered, width-limited native card. This path creates no carousel state, swipe observer, sweep-haptic job or compression blur. With multiple releases, the native Material hero carousel is retained. The Home backdrop reads each composed card's live expansion in drawing and blends its artwork colour continuously, including during a fling or a reversed drag. There is no second timed animation waiting for the selected-item threshold. Neutral or unavailable artwork fades to the monochrome canvas. Vertical translation and status-bar contrast use the same blended colour; slide values do not enter Home/feed composition. Blur remains disabled on low-RAM devices.

## Bookmarks

Show pages now have a Bookmarks action beside the episode filters. The sheet includes that show's saved moments regardless of episode played/archive status. Its Newest/Oldest/Episode position preference is independent of the global Bookmarks list and the existing player/episode sheet preference. The new preference is additive, strictly validated and included in the existing portable library-settings backup format.

Global and show bookmark views resolve saved episode IDs from lightweight durable previews rather than just the currently visible catalogue window. Queries run on IO, retain a 40-entry result page and a 32-preview read cache, and keep only sort-key cursors between pages. Rich notes and chapter bodies are rejected. Cancellation, catalogue replacement and restore-generation changes abort the read. Missing episodes remain editable in the global list with their timestamp, note and excerpt intact; they are not guessed into an unrelated show.

Search now includes transcript excerpts alongside notes and episode/show titles. Notes and excerpts can both be edited from the list. Share actions in the list and player use the bookmark's saved timestamp rather than the live playhead. The existing publisher/media-fragment and Brink links use whole seconds. A saved transcript passage is included; personal notes are omitted. Missing episodes, imported local audio and credentialed/non-HTTPS sources are not shareable. Sharing opens Android's chooser; no recipient is selected automatically.

Upstream reference: [Pocket Casts bookmarks](https://support.pocketcasts.com/knowledge-base/bookmarks/). Service-backed bookmark sync, generated titles/fingerprint position correction and full private-feed identification are not implemented by this packet. Separate player-versus-episode-page bookmark preferences/entry points remain a follow-up. This packet does not establish all-feature parity.

## Verification

Final integrated receipt: `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:bundleRelease :automotive:compileDebugKotlin :tv:compileDebugKotlin --max-workers=1` passed using the installed Android Studio Java runtime. **863 host tests, zero failures/errors/skips**; phone lint **zero errors, 199 warnings, one hint**. Debug APK and unsigned release AAB built; Automotive and TV shared-source debug compilation passed. Companion release packages and companion lint were not rerun for this packet.

No app installation/launch, emulator/simulator, UI suite, screenshot or physical low-end-device acceptance was run. The user owns manual device and UI testing. Check single/multiple/empty release transitions, drag/fling/reversal and artwork arrival, dark/light contrast, opening an older bookmarked episode, pagination/search, note/excerpt editing and timestamp sharing on a physical phone.


Later 10 November continuation: player and episode details now also have separate sorts and entry points. The four-context follow-up above is implemented. See [the backend-free continuation receipt](ANDROID_ON_DEVICE_PARITY_2026_11_10.md) for current verification across all feature groups.

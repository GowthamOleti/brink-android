# Brink Android device coverage

Audit of current local source, not a claim that every screen passes on real hardware. Ctrl+1–4 navigate to Inbox, Up Next, Library, and Search; Ctrl+K focuses search; Space plays or pauses when no field or button has used it. Existing text shortcuts and media keys are not captured. Right-click (or a two-finger trackpad click) opens the same actions as long-press on episode cards, show-page rows, Continue Listening, bookmarks, folders and the player strip. A first desktop/freeform launch opens at 1100×760 dp; there is no minimum window size, so phone split screen is unaffected. Use local window size rather than a device brand or screen orientation. Phones, foldables, tablets, Chromebooks, and Googlebooks share the Android app and its feature routes; Wear, TV, and car are separate product surfaces. No form-factor UI or physical device test in this pass.

| Handheld routes | Existing adaptive behavior | Next acceptance / gap |
| --- | --- | --- |
| Welcome, sign-in, intro, import, interest/show picks, setup | Readable-width master; system inset/IME and safe fold pane; shared Google/Apple work | Landscape keyboard tab order, scroll at large type, browser and Credential Manager return on Chromebook; signed provider smoke |
| Inbox / Continue Listening / Expected Releases | Adaptive shell, wider home cap, measured player overlay | Wide multi-column content, mouse and keyboard focus of the top carousel, resize with a live queue |
| Search / Discover / result types / RSS | Bounded list, same live/local search, desktop input via Compose | Ctrl+4 opens Search; Ctrl+K focuses its field. Verify focus on real keyboard, without touch, and in split views |
| Library / folder / playlists / bookmarks / downloads / files / archive / history | Library grows with the window; lists use measured footer clearance | Persistent list/detail pane, wheel and keyboard sorting/reorder, no-touch import/share |
| Show / episode details | Shared show destination; episode details open as a trailing side pane on windows ≥ 1000×480 dp and in the trailing panel of an unfolded book (`BrinkAdaptivePolicy.detailPane`), with the list visible under a scrim that closes the pane. Phones, tabletop and short windows keep the full-window page | Selecting another episode still needs the pane closed first (not a persistent list/detail); check focus restoration, status-bar ink over the scrim and artwork in rotation |
| Up Next | Same feature set; share queue state with player. The row menu (More button or right-click) has Move earlier / Move later besides top and bottom, for mouse and keyboard reordering | Optional side-by-side player at desktop widths; on-device continuity |
| Expanded player / chapters / notes / transcripts / sleep / audio or video | Stacked, landscape, reading pane, book and tabletop; fold-safe modal surfaces | Test D-pad/Tab, short landscape/split view, video and PiP in real resize and on dual-pane fold |
| Profile / Account / Stats / Settings / backup / legal / recovery | Shared screens; compact routes retained; wide Settings now shows categories alongside detail | Validate direct category deep entry, independent scroll/reporting dialogs and keyboard focus; auth/config end-to-end remains a separate release gate |

## Googlebook desktop acceptance

Googlebook is a separate Android-based laptop target from Chromebook. It runs the same Brink Android app; don't fork a new app or assume Chromebook testing covers it. Use [Google's Googlebook adaptive app guide](https://developer.android.com/develop/adaptive-apps/guides/googlebook/overview).

1. In a freeform desktop window, open Library → show → episode → player. While audio plays, shrink to phone width, maximize, and resize back; keep the selected episode, queue, playback position, and scroll position. Check short windows and keyboard focus after Back.
2. Repeat without touch: Tab and Shift+Tab, Enter, Ctrl+1–4, Ctrl+K, pointer scrolling, and visible focus. Check that every gesture-only action has a visible, mouse/keyboard-accessible alternative, especially queue reorder and episode row actions. Right-click opens row actions where listed above; hover states come from Material ripples only, and custom surfaces without a ripple show none.
3. Verify access to Google and Apple sign-in, browser return, OPML file selection/import and split-window use. Test the dedicated desktop emulator only when authorized; add a physical Googlebook pass before calling the target ready. No Googlebook runtime check has been done.

## Other Android surfaces

- **Wear OS:** Browse paired library, remote transport, local playback and offline copies, handoff, phone sync, tile and complication. Watch settings now opens from Home and On watch without an active episode. See the [Wear screen coverage and acceptance checklist](../android/wear/FORM_FACTOR_COVERAGE.md). Independent search/discovery, richer local queue editing and physical pairing/rotary/Bluetooth acceptance are still open.
- **Android TV / Google TV:** Home/Library, Search, Show, Episode, Player, About. Lightweight navigation and active search now restore after recreation. D-pad focus restoration, richer offline/library actions and localized TV copy still need work. Chromecast receiver remains a distinct playback surface.
- **Android Auto / Android Automotive OS:** System media browser and playback, not a mirror of the phone UI; only parked setup/settings are eligible for app screens. Test empty-library setup, navigation, voice/steering controls, switching between portable/vehicle audio, and recovery on hardware. [Google car app quality guidelines](https://developer.android.com/docs/quality-guidelines/car-app-quality).
- **External entry points:** Widgets, launcher shortcuts, notifications, share/import, casting and playback handoff require their own no-touch and process-restart checks. Local compilation cannot validate another installed app, car host, phone/watch signing, or Play delivery.

## Release acceptance

Run a release-equivalent build on a small low-memory phone, tablet (portrait/landscape and split screen), a folding device (book/tabletop), Chromebook and Googlebook separately (freeform resize, keyboard/trackpad, no touch), physical Wear and TV devices, and supported projected and embedded car hosts. Verify default and large type, RTL, focus and accessibility actions, ongoing playback, cold process start, rotation/resize and signed device pairing. Measure startup, scroll and memory on the low-RAM phone, not just high-end devices.

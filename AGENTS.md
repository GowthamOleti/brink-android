# Agent instructions

## Simulator and UI verification

- Do not launch, install, or run ProjectBrink in an iOS simulator.
- Do not run XCUITest or other UI test suites, and do not spend tokens on simulator-based UI verification, screenshots, or interaction checks.
- The user will perform simulator and UI testing manually. Leave those checks to the user unless they explicitly ask for them in a later request.
- Keep implementation work focused; report that simulator/UI verification was not run when summarizing relevant changes.

## Android checkout and installs

- Keep Android changes together in the main checkout unless the user asks for another worktree.
- Build locally with `:app:assembleDev`. Only install when requested. Run `android/install-dev.py` with `ANDROID_SERIAL` set to the target phone so concurrent sessions skip overlapping installs.
- Check `adb devices -l` before installing or launching. Whenever the target phone is connected over USB, use its USB serial for all steps, even if wireless ADB is also available.

## Android performance baseline

- Treat entry-level, low-memory Android phones as a release requirement. Do not assume Pixel-class hardware.
- Keep library persistence, migrations, feed parsing and backups incremental; avoid whole-library JSON copies or retaining rich episode bodies in list state.
- Load details on demand, bound rendered list windows and image caches, and reduce decorative rendering on low-RAM devices. Preserve user data and feature access.
- When putting a build on the user's phone, install `:app:installDev`, then run the profile broadcast and `cmd package compile -f -m speed-profile` (see `android/README.md`), not `installDebug`. Debug builds can't be compiled ahead of time and feel laggy. Always update in place (`adb install -r`). Never uninstall Brink or clear its data, because that wipes the user's library.
- Do not use `largeHeap` to hide memory regressions. Report physical low-end-device validation separately from host tests and Pixel checks.

## Android visual baseline

- Keep app-wide chrome and the canvas monochrome: black, white and neutral greys. Do not introduce a fixed mint/green tint or a coloured loading fallback.
- Profile, Listening stats and Settings stay on the monochrome scheme and add fixed pastel accents (lavender, peach, sky, blush, butter via `brinkPastelPair`) with black/white ink. No Material You wallpaper colour and no mint/green. They lean on M3E library shapes, shape morphs, emphasized type and segmented list groups (`BrinkSegmentedColumn`).
- Artwork supplies colour: softer saturated player surfaces, lighter pastel carousel cards with subtle strokes and full dominant-colour show pages. Secondary controls stay light and soft; reserve the saturated accent for play/pause, progress and the on state of player shortcut toggles. Added decorative strokes belong only on the top carousel card. Icons use contrasting black/white ink.
- Keep floating bottom controls over the content; use their live measured height only as trailing scroll padding, including Library grid and list layouts.
- Group adjacent actions with native Material 3 Expressive connected buttons. Up Next reordering starts with a long press rather than a prominent drag handle.
- Follow the Material 3 spacing system (https://m3.material.io/styles/spacing/overview): padding, gaps and margins use `BrinkSpacing.spaceNNN` tokens on the 8dp scale (space100 = 8dp; nested 2/4/6/10dp units), never raw dp. Sizes and keylines (icon, row height, divider insets aligned to text) are not spacing.


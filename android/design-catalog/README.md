# Brink Material 3 internal catalog

Local component reference library for discussing Brink's Android design. It covers Material 3 component families and major variants, including Expressive studies; it is not an exhaustive catalog of every Compose API overload. The app currently targets `androidx.compose.material3` 1.5.0-rc01. Confirm exact signatures against that artifact before implementing an integration sketch.

Run from this directory:

```sh
npm run check
npm run serve
```

Open [http://127.0.0.1:8765](http://127.0.0.1:8765). The server binds only to loopback. Nothing is published, uploaded, or connected to an account.

Use search, family filters, Expressive/Brink filters, light/dark and neutral/artwork palette controls. Each card has a stable ID such as `M3-ICO-03`. **Copy ID** gives a concise chat reference; **API & code** opens an inspector with the Android API, Brink source mapping, an integration sketch and official reference link. **Copy link** produces a local hash link. Pins are stored only in this browser.

All demos are original illustrative HTML/CSS/JavaScript. Native Compose geometry, state behavior, spring physics, system haptics and accessibility remain authoritative in Android and are not claimed to be reproduced by these web studies. Major interactions (switches, chips, button groups, sliders, menus, dialogs, sheets, tabs, calendar selection, transport) can be tried here. Font is the same bundled Google Sans as the Android app; its SIL Open Font License is included in `dist/fonts/OFL.txt`. No remote assets are required.

`dist/catalog.js` is the inventory. `dist/app.js` renders previews and handles referencing. `verify.mjs` checks stable unique IDs, category coverage, preview renderer coverage, official-doc hosts and local font assets. Validation does not replace browser QA or verify that sketches compile against native Compose.

Primary references: [Android component guide](https://developer.android.com/develop/ui/compose/components), [Material 3 API reference](https://developer.android.com/reference/kotlin/androidx/compose/material3/package-summary), [Material 3 release notes](https://developer.android.com/jetpack/androidx/releases/compose-material3).

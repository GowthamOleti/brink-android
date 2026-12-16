# Android launch localization

Launch languages are defined in [the launch slate](launch-languages.json). Count each base language once. Portuguese, for example, counts once even though Brink offers Brazilian and European Portuguese. The slate has a minimum of 100 languages and can grow as new translations become available.

Brink reads [the Android locale config](../app/src/main/res/xml/brink_locales.xml) for its search in **Settings → Appearance → App language**. Android 13 and later use the same choices in system settings. The phone bundle includes its language resources so the in-app picker works offline and on Android 12 and earlier. [Android App Bundle language delivery](https://developer.android.com/guide/app-bundle/configure-base#handling_language_changes)

## Maintaining translations

- Run `python3 -B -m unittest discover -s ci-tests` to check accessibility labels, playback time arguments, Undo duration and Automotive and XR coverage against the phone picker.
- Use `values-iw`, `values-in` and `values-ji` for Hebrew, Indonesian and Yiddish resources. The app picker and language list use `he`, `id` and `yi`.
- The accessibility, episode tools, Automotive and XR translations include machine-assisted drafts. Review the action names alongside the actual controls and listen to the spoken time and Undo descriptions. Unused TV and Wear copy is staged under `localization/drafts/tv` and `localization/drafts/wear`.
- Run `python3 -B localization/check.py --launch` from `android/`. CI requires each locale in the slate, including regional and script variants, to be packaged and selectable. The checker validates resource coverage, duplicate keys, format argument types, and the required plural fallback.
- Run `python3 -B localization/check.py --missing hi` to find missing packaged Hindi strings. Use the exact locale tag to check a variant.
- Preserve existing Android translations and reuse exact matches from Brink's iOS catalog. Use `python3 -B localization/seed-from-ios.py /path/to/Localizable.xcstrings de de` to stage additional exact matches. Android-specific gaps in the launch packs were machine translated. Some Indian packs used AI4Bharat’s IndicTrans2 model. Have fluent reviewers verify wording in context, especially around account access, deletion, and backups. [IndicTrans2](https://github.com/AI4Bharat/IndicTrans2)
- Keep app-owned copy in string resources and use quantity resources where grammar depends on a count. Podcast titles, descriptions, transcripts, and notes come from publishers or listeners. Store listing languages are configured independently in Play Console.

Device acceptance should cover Arabic or Hebrew layout, long labels and larger fonts, language persistence across restart, offline switching from a bundle install, and entry-level Android hardware.

import importlib.util
import sys
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

spec = importlib.util.spec_from_file_location(
    "brink_localization_check", Path(__file__).resolve().parents[1] / "localization/check.py"
)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


class LocalizationChecksTest(unittest.TestCase):
    def test_translator_can_reorder_but_not_change_arguments(self):
        self.assertEqual(
            check.signature("%1$s • %2$d%%"),
            check.signature("%2$d%% – %1$s"),
        )
        self.assertNotEqual(check.signature("%1$s • %2$d"), check.signature("%1$s • %2$s"))
        self.assertNotEqual(check.signature("%1$s • %2$d"), check.signature("%1$s"))

    def test_plural_requires_other_and_preserves_format_arguments(self):
        english = ("plurals", ET.fromstring(
            '<plurals><item quantity="one">%d show</item><item quantity="other">%d shows</item></plurals>'
        ))
        for markup, result in (
            ('<plurals><item quantity="few">%d a</item><item quantity="other">%d b</item></plurals>', None),
            ('<plurals><item quantity="few">%d a</item></plurals>', "plural needs unique categories including other"),
            ('<plurals><item quantity="other">b</item></plurals>', "mismatched format arguments"),
        ):
            self.assertEqual(check.compare("shows", english, ("plurals", ET.fromstring(markup))),
                             f"shows: {result}" if result else None)

    def test_android_locale_qualifiers(self):
        self.assertEqual(check.translation_tag("values-es-rMX"), "es-MX")
        self.assertEqual(check.translation_tag("values-b+zh+Hant"), "zh-Hant")
        self.assertIsNone(check.translation_tag("values-night"))


    def test_ios_seeding_skips_placeholders_and_untranslated_catalog_entries(self):
        directory = str(Path(__file__).resolve().parents[1] / "localization")
        sys.path.insert(0, directory)
        try:
            seed_spec = importlib.util.spec_from_file_location("brink_ios_seed", Path(directory) / "seed-from-ios.py")
            seed = importlib.util.module_from_spec(seed_spec)
            seed_spec.loader.exec_module(seed)
        finally:
            sys.path.remove(directory)

        entry = {"localizations": {"fr": {"stringUnit": {"state": "translated", "value": "Écouter"}}}}
        self.assertEqual(seed.translation_for("Listen", entry, "fr"), "Écouter")
        self.assertIsNone(seed.translation_for("Listen to %@", entry, "fr"))
        self.assertIsNone(seed.translation_for("Listen", entry, "de"))
        entry["localizations"]["fr"]["stringUnit"]["state"] = "needs_review"
        self.assertIsNone(seed.translation_for("Listen", entry, "fr"))

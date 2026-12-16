import importlib.util
import sys
from pathlib import Path
import unittest
import unicodedata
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

    def test_plural_can_spell_out_one_or_two_but_must_keep_other_count(self):
        source = ("plurals", ET.fromstring(
            '<plurals><item quantity="one">One show</item><item quantity="other">%d shows</item></plurals>'
        ))
        for quantity, text, valid in [
            ("one", "%d émission", True), ("two", "حلقتان", True),
            ("one", "%s show", False), ("few", "shows", False),
            ("two", "%2$d shows", False),
        ]:
            target = ("plurals", ET.fromstring(
                f'<plurals><item quantity="{quantity}">{text}</item><item quantity="other">%d shows</item></plurals>'
            ))
            self.assertEqual(check.compare("shows", source, target) is None, valid)

    def test_android_locale_qualifiers(self):
        self.assertEqual(check.translation_tag("values-es-rMX"), "es-MX")
        self.assertEqual(check.translation_tag("values-b+zh+Hant"), "zh-Hant")
        self.assertIsNone(check.translation_tag("values-night"))
        for legacy, current in (("iw", "he"), ("in", "id"), ("ji", "yi")):
            self.assertEqual(check.translation_tag(f"values-{legacy}"), current)

    def test_accessibility_is_available_in_every_picker_locale(self):
        res = check.SRC / "res"
        locales = {node.get(check.ANDROID + "name") for node in ET.parse(res / "xml/brink_locales.xml").getroot()}
        folders = {check.translation_tag(d.name): d for d in res.glob("values-*")}
        folders["en"] = res / "values"
        for tag in sorted(locales):
            with self.subTest(locale=tag):
                strings = {entry.get("name"): entry.text for entry in
                           ET.parse(folders[tag] / "brink_accessibility.xml").getroot()}
                self.assertTrue(strings["brink_accessibility"].strip())
                self.assertEqual(check.signature(strings["brink_a11y_time"]), check.signature("%1$s of %2$s"))
                undo = strings["brink_a11y_extended_undo_help"]
                self.assertIn("30", "".join(str(unicodedata.decimal(c, c)) for c in undo))

    def test_car_and_xr_match_the_picker_and_preserve_arguments(self):
        android = check.SRC.parents[2]
        config = ET.parse(check.SRC / "res/xml/brink_locales.xml")
        tags = {entry.get(check.ANDROID + "name") for entry in config.getroot()} - {"en"}
        for module in ("automotive", "xr"):
            res = android / module / "src/main/res"
            problems = []
            defaults = check.read_resources(res / "values", problems)
            folders = {check.translation_tag(d.name): d for d in res.glob("values-*")}
            for tag in sorted(tags):
                with self.subTest(module=module, locale=tag):
                    strings = check.read_resources(folders[tag], problems)
                    for key, default in defaults.items():
                        if default[1].get("translatable") != "false":
                            self.assertIn(key, strings)
                            self.assertIsNone(check.compare(key, default, strings[key]))
            self.assertEqual(problems, [])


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

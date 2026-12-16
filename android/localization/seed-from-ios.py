#!/usr/bin/env python3
"""Seed a draft from Brink's iOS catalog, using exact English matches only."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from check import ROOT, SRC, read_resources, translation_tag


def translation_for(english, entry, ios_tag):
    if not english.strip() or english.startswith(("@", "?")) or any(c in english for c in "%\\\n\r\t"):
        return None
    unit = entry.get("localizations", {}).get(ios_tag, {}).get("stringUnit", {})
    candidate = unit.get("value", "")
    if (unit.get("state") != "translated" or not candidate.strip() or
            candidate == english or candidate.startswith(("@", "?")) or
            any(c in candidate for c in "%\\\n\r\t")):
        return None
    return candidate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("catalog", type=Path, help="Path to Brink's Localizable.xcstrings")
    parser.add_argument("qualifier", help="Android locale qualifier, e.g. de or pt-rBR")
    parser.add_argument("ios_tag", help="Exact source locale, e.g. de or pt-BR")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-z]{2,3}(?:-[A-Za-z0-9]{2,8})*", args.ios_tag):
        parser.error("Expected an iOS locale tag such as de or zh-Hans.")
    qualifier = {"he": "iw", "id": "in", "yi": "ji"}.get(args.qualifier, args.qualifier)
    folder = f"values-{qualifier}"
    if not re.fullmatch(r"[a-z]{2,3}(?:-r[A-Z]{2})?|b\+[a-z]{2,3}(?:\+[A-Za-z0-9]{2,8})+", args.qualifier):
        parser.error("Expected a locale-only Android resource qualifier.")
    tag = translation_tag(folder)
    slate = json.loads((ROOT / "launch-languages.json").read_text(encoding="utf-8"))
    if not tag or tag.split("-")[0] not in slate["languages"] or tag == "en":
        parser.error("Requested locale is not a non-English edition of a launch language.")
    raw = args.catalog.read_bytes()
    catalog = json.loads(raw)
    if catalog.get("sourceLanguage") != "en":
        parser.error("The source language of the iOS catalog must be English.")
    keys = catalog["strings"]
    problems = []
    defaults = read_resources(SRC / "res/values", problems)
    draft_dir = ROOT / "drafts" / folder
    existing = read_resources(SRC / "res" / folder, problems).keys() | read_resources(draft_dir, problems).keys()
    if problems:
        parser.error("; ".join(problems))
    source_hash = hashlib.sha256(raw).hexdigest()
    node = ET.Element("resources")
    node.append(ET.Comment(f" Draft from Brink iOS {args.ios_tag}, catalog SHA-256 {source_hash}. Review in context. "))
    count = 0
    for (kind, key), (_, source) in sorted(defaults.items()):
        if kind != "string" or source.get("translatable") == "false" or len(source) or (kind, key) in existing:
            continue
        english = source.text or ""
        localized = translation_for(english, keys.get(english, {}), args.ios_tag)
        if localized is None:
            continue
        entry = ET.SubElement(node, "string", name=key)
        entry.text = localized.replace("'", r"\'").replace('"', r'\"')
        count += 1
    if not count:
        print(f"No additional literal matches for {tag}. No files changed.")
        return
    ET.indent(node, space="    ")
    draft_dir.mkdir(parents=True, exist_ok=True)
    output = draft_dir / "brink_ios_seed.xml"
    with output.open("xb") as stream:
        ET.ElementTree(node).write(stream, encoding="utf-8", xml_declaration=True)
        stream.write(b"\n")
    print(f"Staged {count} entries in {output.relative_to(ROOT)}. No packaged resources changed.")


if __name__ == "__main__":
    main()

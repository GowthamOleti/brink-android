#!/usr/bin/env python3
"""Check committed Android strings and readiness for 40 distinct languages."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
ANDROID = "{http://schemas.android.com/apk/res/android}"
SRC = ROOT.parent / "app/src/main"
FORMATS = re.compile(r"%(?:(\d+)\$)?([-#+ 0,(<]*)(?:\d+)?(?:\.\d+)?([tT][a-zA-Z]|[a-zA-Z%n])")
RTL = {"ar", "fa", "he"}


def signature(text):
    # Use argument index/type rather than textual order. Android requires indexed
    # arguments when a translator needs to rearrange a multi-argument template.
    order = 0
    previous = None
    counts = Counter()
    for position, flags, conversion in FORMATS.findall(text):
        if conversion in ("%", "n"):
            continue
        if "<" in flags:
            index = previous
        elif position:
            index = int(position)
        else:
            order += 1
            index = order
        previous = index
        counts[(index, conversion)] += 1
    return counts


def translation_tag(folder):
    suffix = folder.removeprefix("values-")
    if suffix.startswith("b+"):
        return suffix[2:].replace("+", "-")
    if re.fullmatch(r"[a-z]{2,3}(?:-r[A-Z]{2})?", suffix):
        return suffix.replace("-r", "-")
    return None


def element_text(element):
    return "".join(element.itertext()).strip()


def read_resources(folder, problems):
    resources = {}
    for path in sorted(folder.glob("*.xml")):
        for node in ET.parse(path).getroot():
            kind = node.tag
            if kind == "item":
                kind = node.get("type", "")
            if kind not in {"string", "plurals", "string-array"}:
                continue
            name = node.get("name")
            key = (kind, name)
            if key in resources:
                problems.append(f"{folder.name}: duplicate {name}")
            resources[key] = (kind, node)
    return resources


def compare(key, default, local):
    kind, source = default
    lkind, target = local
    if kind != lkind:
        return f"{key}: expected {kind}, got {lkind}"
    if kind == "string":
        pairs = [(source, target)]
    elif kind == "plurals":
        defaults = {n.get("quantity"): n for n in source}
        localized = {n.get("quantity"): n for n in target}
        if "other" not in localized or len(localized) != len(target):
            return f"{key}: plural needs unique categories including other"
        pairs = [(defaults.get(q, defaults["other"]), n) for q, n in localized.items()]
    else:
        if len(source) != len(target):
            return f"{key}: string array length changed"
        pairs = zip(source, target)
    for base, translated in pairs:
        if not element_text(translated):
            return f"{key}: empty translation"
        if source.get("formatted") != "false" and signature(element_text(base)) != signature(element_text(translated)):
            return f"{key}: mismatched format arguments"
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--launch", action="store_true", help="Require complete resources and advertised launch languages.")
    parser.add_argument("--missing", metavar="LANGUAGE", help="Print all missing resources for one base language, excluding drafts.")
    args = parser.parse_args()
    slate = json.loads((ROOT / "launch-languages.json").read_text())
    languages = slate["languages"]
    variants = slate["regionalVariants"]
    base_overrides = slate["translations"]
    res = SRC / "res"
    problems = []
    if len(languages) != 40 or len(set(languages)) != 40 or any(not re.fullmatch(r"[a-z]{2,3}", tag) for tag in languages):
        problems.append("Launch slate must specify 40 distinct base languages including English, not regional variants.")
    if "en" not in languages:
        problems.append("English must be listed as the origin language.")
    for base, tags in variants.items():
        if base not in languages or any(not t.startswith(f"{base}-") for t in tags):
            problems.append(f"Bad regional variants for {base}.")
    for base, tag in base_overrides.items():
        if tag not in variants.get(base, []):
            problems.append(f"Invalid primary edition for {base}: {tag}.")
    defaults = read_resources(res / "values", problems)
    required = {key: item for key, item in defaults.items() if item[1].get("translatable") != "false"}
    def localized_resources(directory):
        locales = {}
        for folder in sorted(directory.glob("values-*")):
            tag = translation_tag(folder.name)
            if not tag:
                continue
            if tag in locales:
                problems.append(f"Duplicate resource directories for {tag} under {directory.name}.")
            valid = set()
            for key, item in read_resources(folder, problems).items():
                if key not in required:
                    problems.append(f"{tag}: unexpected localizable key {key}")
                    continue
                error = compare(key, required[key], item)
                if error:
                    problems.append(f"{tag}: {error}")
                else:
                    valid.add(key)
            locales[tag] = valid
        return locales

    locales = localized_resources(res)
    drafts = localized_resources(ROOT / "drafts")
    config = ET.parse(res / "xml/brink_locales.xml").getroot()
    advertised = [node.get(ANDROID + "name") for node in config if node.tag == "locale"]
    kotlin = (SRC / "java/club/cred/brink/BrinkAppLanguages.kt").read_text()
    tag_list = re.search(r"val tags\s*=\s*listOf\((.*?)\)", kotlin, re.S)
    in_app = [tag for tag in re.findall(r'"([^"]*)"', tag_list.group(1)) if tag] if tag_list else []
    if len(advertised) != len(set(advertised)) or len(in_app) != len(set(in_app)) or set(advertised) != set(in_app):
        problems.append("System and in-app language pickers must advertise the same unique set.")
    manifest = ET.parse(SRC / "AndroidManifest.xml").getroot()
    if RTL & set(languages) and manifest.find("application").get(ANDROID + "supportsRtl") != "true":
        problems.append("RTL launch languages require android:supportsRtl.")
    if any(t != "en" and t not in locales for t in advertised):
        problems.append("A language is advertised without a matching resource directory.")
    if args.missing and args.missing not in languages:
        parser.error(f"{args.missing!r} is not a base language in the launch slate")
    ready = 0
    for lang in languages:
        tag = base_overrides.get(lang, lang)
        covered = set(required) if lang == "en" else locales.get(tag, set())
        missing = sorted(set(required) - covered)
        drafted = drafts.get(tag, set()) - covered
        summary = "complete" if not missing else f"{len(missing)} missing"
        print(f"{lang:3s} {len(covered):4d}/{len(required)}  {tag:6s}  "
              f"{summary}; {len(drafted)} additional draft entries")
        if args.missing == lang:
            for kind, name in missing:
                note = " (draft)" if (kind, name) in drafted else ""
                print(f"  {kind}/{name}{note}")
        if not missing and tag in advertised:
            ready += 1
        if args.launch and (missing or tag not in advertised):
            problems.append(f"{lang} ({tag}): {len(missing)} missing Android resources; {'advertised' if tag in advertised else 'not advertised'}.")
    print(f"Resource-ready languages: {ready}/{len(languages)}; advertised locale choices: {len(advertised)}.")
    for message in problems:
        print(message, file=sys.stderr)
    return bool(problems)


if __name__ == "__main__":
    sys.exit(main())

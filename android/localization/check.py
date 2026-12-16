#!/usr/bin/env python3
"""Validate Brink's packaged Android launch languages and their resource coverage."""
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
RTL = {"ar", "ckb", "fa", "he", "ks", "ps", "sd", "ug", "ur", "yi"}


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
    # Android resource folders use the legacy Java codes. The picker uses BCP 47.
    suffix = {"iw": "he", "in": "id", "ji": "yi"}.get(suffix, suffix)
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
        if source.get("formatted") == "false":
            continue
        expected = signature(element_text(base))
        actual = signature(element_text(translated))
        if expected == actual:
            continue
        # Some languages spell out one or use a dual form. Only the count
        # can be implicit, and only if the other form takes that count.
        if kind == "plurals" and translated.get("quantity") in {"one", "two"}:
            count = Counter({(1, "d"): 1})
            if (signature(element_text(defaults["other"])) == count
                    and (expected == count and not actual or actual == count and not expected)):
                continue
        return f"{key}: mismatched format arguments"
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--launch", action="store_true", help="Require complete resources and advertised launch languages.")
    parser.add_argument("--missing", metavar="LOCALE", help="Print missing packaged resources for one launch locale.")
    args = parser.parse_args()
    slate = json.loads((ROOT / "launch-languages.json").read_text())
    languages = slate["languages"]
    variants = slate["regionalVariants"]
    base_overrides = slate["translations"]
    res = SRC / "res"
    problems = []
    if len(languages) < 100 or len(set(languages)) != len(languages) or any(not re.fullmatch(r"[a-z]{2,3}", tag) for tag in languages):
        problems.append("Launch slate must specify at least 100 distinct base languages.")
    if "en" not in languages:
        problems.append("English must be listed as the origin language.")
    for base, tags in variants.items():
        if base not in languages or len(set(tags)) != len(tags) or any(not t.startswith(f"{base}-") for t in tags):
            problems.append(f"Bad locale variants for {base}.")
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
    manifest = ET.parse(SRC / "AndroidManifest.xml").getroot()
    application = manifest.find("application")
    config_resource = application.get(ANDROID + "localeConfig", "")
    if not config_resource.startswith("@xml/"):
        parser.error("Manifest must declare an XML locale config.")
    config = ET.parse(res / (config_resource.removeprefix("@") + ".xml")).getroot()
    advertised = [node.get(ANDROID + "name") for node in config if node.tag == "locale"]
    if len(advertised) != len(set(advertised)):
        problems.append("The locale config must list each locale once.")
    if RTL & set(languages) and application.get(ANDROID + "supportsRtl") != "true":
        problems.append("RTL launch languages require android:supportsRtl.")
    primary_tags = {base_overrides.get(language, language) for language in languages}
    launch_tags = primary_tags | {tag for tags in variants.values() for tag in tags}
    if args.missing and args.missing not in launch_tags:
        parser.error(f"{args.missing!r} is not a locale in the launch slate")
    ready = set()
    for tag in sorted(launch_tags):
        covered = set(required) if tag == "en" else locales.get(tag, set())
        missing = sorted(set(required) - covered)
        drafted = drafts.get(tag, set()) - covered
        summary = "complete" if not missing else f"{len(missing)} missing"
        print(f"{tag:10s} {len(covered):4d}/{len(required)}  {summary}; {len(drafted)} additional draft entries")
        if args.missing == tag:
            for kind, name in missing:
                note = " (draft)" if (kind, name) in drafted else ""
                print(f"  {kind}/{name}{note}")
        if not missing and tag in advertised:
            ready.add(tag)
        if args.launch and (missing or tag not in advertised):
            problems.append(f"{tag}: {len(missing)} missing Android resources; {'advertised' if tag in advertised else 'not advertised'}.")
    unexpected = set(advertised) - launch_tags
    if unexpected:
        problems.append(f"Advertised locales outside the launch slate: {', '.join(sorted(unexpected))}.")
    print(f"Resource-ready languages: {len(ready & primary_tags)}/{len(languages)}; advertised locale choices: {len(advertised)}.")
    for message in problems:
        print(message, file=sys.stderr)
    return bool(problems)


if __name__ == "__main__":
    sys.exit(main())

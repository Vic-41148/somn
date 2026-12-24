#!/usr/bin/env bash
# Translation layout guard: Weblate maps files by name, so every translated
# key must live in the values-<locale> file with the same name as the English
# file that defines it, and format arguments must match the English string.
# Usage: check-translation-layout.sh [repo-root]   (default: repo root)
set -uo pipefail

ROOT="${1:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"

python3 - "$ROOT" <<'PYEOF'
import re, sys, xml.etree.ElementTree as ET
from pathlib import Path

root = Path(sys.argv[1]).resolve()
errors = []
LOCALE_RE = re.compile(r"values-([a-z]{2,3}(-r[A-Z]{2})?|b\+[A-Za-z]{2,3}.*)(-.+)?$")

def fmt_args(text):
    return sorted(m.group(0) for m in re.finditer(r"%(?:\d+\$)?[a-zA-Z]", text or ""))

def parse_file(p):
    """{key: {slot: [format args]}} ; slot '' for <string>, quantity for <plurals>, index for arrays."""
    try:
        tree = ET.parse(p)
    except ET.ParseError as e:
        errors.append(f"unparsable XML: {p.relative_to(root)}: {e}")
        return {}
    out = {}
    for el in tree.getroot():
        name = el.get("name")
        if not name:
            continue
        if el.tag == "string":
            out[name] = {"": fmt_args("".join(el.itertext()))}
        elif el.tag == "plurals":
            out[name] = {i.get("quantity", ""): fmt_args("".join(i.itertext()))
                         for i in el.findall("item")}
        elif el.tag == "string-array":
            out[name] = {str(n): fmt_args("".join(i.itertext()))
                         for n, i in enumerate(el.findall("item"))}
    return out

for res in sorted(root.rglob("res")):
    if not res.is_dir() or "build" in res.parts:
        continue
    en_dir = res / "values"
    en_files, en_seen = {}, {}
    if en_dir.is_dir():
        for f in sorted(en_dir.glob("*.xml")):
            parsed = parse_file(f)
            en_files[f.name] = parsed
            for k in parsed:
                if k in en_seen:
                    errors.append(f"duplicate English key {k}: {en_seen[k]} and {f.name} "
                                  f"in {res.relative_to(root)}")
                en_seen[k] = f.name
    for loc_dir in sorted(res.glob("values-*")):
        if not loc_dir.is_dir() or not LOCALE_RE.fullmatch(loc_dir.name):
            continue
        for f in sorted(loc_dir.glob("*.xml")):
            rel = f.relative_to(root)
            if f.name not in en_files:
                errors.append(f"{rel}: no English values/{f.name} -- translated file must "
                              f"match an English file name (Weblate maps by file name)")
                continue
            for k, slots in parse_file(f).items():
                if k not in en_files[f.name]:
                    where = en_seen.get(k, "not defined in any English file in this module")
                    errors.append(f"{rel}: key {k} does not belong in {f.name} (defined in {where})")
                    continue
                en_slots = en_files[f.name][k]
                for slot, args in slots.items():
                    if slot not in en_slots:
                        errors.append(f"{rel}: key {k} slot {slot or '-'} has no English counterpart")
                    elif args != en_slots[slot]:
                        errors.append(f"{rel}: key {k} format arguments {args} != English {en_slots[slot]}")

if errors:
    print(f"translation layout: {len(errors)} problem(s):", file=sys.stderr)
    for e in errors:
        print(f"  {e}", file=sys.stderr)
    sys.exit(1)
print("translation layout: OK")
PYEOF

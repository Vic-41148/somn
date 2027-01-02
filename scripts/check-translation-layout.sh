#!/usr/bin/env bash
# Translation layout guard: Weblate maps files by name, so every translated
# key must live in the values-<locale> file with the same name as the English
# file that defines it, and format arguments must match the English string
# under Java Formatter rules (positional index + conversion, precision and
# width aware, %% counted, formatted="false" parity). <plurals> quantities
# follow AAPT/CLDR rules per locale instead of a blanket slot check, and the
# hand-rolled pseudo-plural suffix families (see PSEUDO_PLURAL_FAMILIES) must
# be complete in every shipped locale.
# Usage: check-translation-layout.sh [repo-root]   (default: repo root)
set -uo pipefail

ROOT="${1:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"

python3 - "$ROOT" <<'PYEOF'
import re, sys, xml.etree.ElementTree as ET
from pathlib import Path

root = Path(sys.argv[1]).resolve()
errors = []
LOCALE_RE = re.compile(r"values-([a-z]{2,3}(-r[A-Z]{2})?|b\+[A-Za-z]{2,3}.*)(-.+)?$")
FMT_RE = re.compile(r"%(?:(\d+)\$)?([-+ 0,(<]*)(\d+)?(?:\.(\d+))?([a-zA-Z%])")
PLURAL_TAGS = {"zero", "one", "two", "few", "many", "other"}
PLURAL_REQUIRED = {
    "en": {"one", "other"},
    "ru": {"one", "few", "many", "other"},  # "two" tolerated as an extra
    "ko": {"other"},
}
PLURAL_REQUIRED_DEFAULT = {"other"}

# Hand-rolled pluralisation: Somn selects among suffixed <string> keys in
# code (AnalyticsLabels.kt, HomeScreen.kt baselinePendingLabel, RhythmWidget)
# instead of <plurals>, so neither lint nor AAPT sees the family as a unit.
# A family is registered here when selector code exists; every registered
# suffix must exist in EN and in each shipped locale.
PSEUDO_PLURAL_FAMILIES = {
    "analytics_nights": ["one", "few", "other"],
    "analytics_night_word": ["one", "few", "other"],
    "tracking_home_baseline_pending": ["one", "few", "other"],
    "tracking_home_night_label": ["one", "few", "other"],
    # widget_rhythm_count has no suffix on the generic form
    # (widget_rhythm_count = "%1$d/7 nights"); _one is the singular sibling.
    "widget_rhythm_count": ["one"],
}
# Pre-existing gaps tolerated until Weblate lands them (do not edit
# values-ru/values-ko by hand): (family, suffix, locale) -> reason.
PSEUDO_PLURAL_ALLOWLIST = {
    ("widget_rhythm_count", "one", "ru"):
        "RU widget_rhythm_count_one not yet translated; waiting for Weblate",
}


def fmt_tokens(text):
    """Java Formatter tokens: ('%', '%') for %%, (index, conv) positional,
    (None, conv) non-positional, ('!', ch) for a stray '%'."""
    out = []
    text = text or ""
    i = 0
    while i < len(text):
        if text[i] != "%":
            i += 1
            continue
        m = FMT_RE.match(text, i)
        if not m:
            out.append(("!", text[i + 1:i + 2]))
            i += 1
            continue
        idx, _flags, _width, _prec, conv = m.groups()
        if conv == "%":
            out.append(("%", "%"))
        elif idx is not None:
            out.append((idx, conv))
        else:
            out.append((None, conv))
        i = m.end()
    return out


def fmt_mismatch(en_tokens, loc_tokens):
    """Return a problem description, or None when formats are compatible."""
    en_pct = en_tokens.count(("%", "%"))
    loc_pct = loc_tokens.count(("%", "%"))
    if en_pct != loc_pct:
        return f"%% count {loc_pct} != English {en_pct}"
    en_pos = sorted(t for t in en_tokens if t[0] not in (None, "%", "!"))
    loc_pos = sorted(t for t in loc_tokens if t[0] not in (None, "%", "!"))
    if en_pos != loc_pos:
        return f"positional format arguments {loc_pos} != English {en_pos}"
    en_nonpos = [t for t in en_tokens if t[0] is None]
    loc_nonpos = [t for t in loc_tokens if t[0] is None]
    if en_nonpos != loc_nonpos:
        return f"format arguments {loc_nonpos} != English {en_nonpos} (order matters without positional indices)"
    return None


def fmt_display(tokens):
    return [t[1] if t[0] is None else f"%{t[0]}${t[1]}" for t in tokens if t[0] != "%"]


def find_line(p, key):
    try:
        for n, line in enumerate(p.read_text(errors="ignore").splitlines(), 1):
            if f'name="{key}"' in line:
                return n
    except OSError:
        pass
    return "?"


def parse_file(p):
    """{key: {"kind": tag, "slots": {slot: {"tokens": [...], "formatted": bool}}}}"""
    rel = p.relative_to(root)
    try:
        tree = ET.parse(p)
    except ET.ParseError as e:
        errors.append(f"unparsable XML: {rel}: {e}")
        return {}
    out = {}
    for el in tree.getroot():
        name = el.get("name")
        if not name:
            continue
        if name in out:
            errors.append(f"duplicate key {name} in {rel}")
            continue
        if el.tag == "string":
            out[name] = {
                "kind": "string",
                "slots": {"": {
                    "tokens": fmt_tokens("".join(el.itertext())),
                    "formatted": el.get("formatted") != "false",
                }},
            }
        elif el.tag == "plurals":
            slots = {}
            for item in el.findall("item"):
                q = item.get("quantity", "")
                if q in slots:
                    errors.append(f"{rel}: key {name} duplicate plural quantity '{q}'")
                    continue
                slots[q] = {
                    "tokens": fmt_tokens("".join(item.itertext())),
                    "formatted": item.get("formatted") != "false",
                }
            out[name] = {"kind": "plurals", "slots": slots}
        elif el.tag == "string-array":
            out[name] = {
                "kind": "string-array",
                "slots": {str(n): {
                    "tokens": fmt_tokens("".join(item.itertext())),
                    "formatted": item.get("formatted") != "false",
                } for n, item in enumerate(el.findall("item"))},
            }
    return out


def locale_code(loc_dir_name):
    m = LOCALE_RE.fullmatch(loc_dir_name)
    raw = (m.group(1) if m else loc_dir_name)
    raw = re.sub(r"-r[A-Z]{2}$", "", raw)
    if raw.startswith("b+"):
        raw = raw[2:].split("-")[0].split("+")[0]
    return raw.split("-")[0].lower()


def check_plurals(rel, key, slots, code, reference_slots=None):
    """AAPT/CLDR quantity rules. reference_slots defaults to slots itself
    (English files validate each quantity against their own 'other')."""
    if reference_slots is None:
        reference_slots = slots
    for q in slots:
        if q not in PLURAL_TAGS:
            errors.append(f"{rel}: key {key} invalid plural quantity '{q}' (allowed: {sorted(PLURAL_TAGS)})")
    required = PLURAL_REQUIRED.get(code, PLURAL_REQUIRED_DEFAULT) if reference_slots is not slots else PLURAL_REQUIRED.get(code, {"one", "other"})
    if code == "en":
        required = {"one", "other"}
    missing = required - set(slots)
    if missing:
        errors.append(f"{rel}: key {key} missing required plural quantities {sorted(missing)} for locale '{code}'")
    ref = reference_slots.get("other")
    if ref is None:
        return
    for q, slot in slots.items():
        if q not in PLURAL_TAGS:
            continue
        problem = fmt_mismatch(ref["tokens"], slot["tokens"])
        if problem:
            errors.append(
                f"{rel}: key {key} quantity {q} format {fmt_display(slot['tokens'])} != English other "
                f"{fmt_display(ref['tokens'])}: {problem}")
        if slot["formatted"] != ref["formatted"]:
            errors.append(f"{rel}: key {key} quantity {q} formatted={str(slot['formatted']).lower()} != English other")


for res in sorted(root.rglob("res")):
    if not res.is_dir() or "build" in res.parts:
        continue
    en_dir = res / "values"
    en_files, en_seen = {}, {}
    if en_dir.is_dir():
        for f in sorted(en_dir.glob("*.xml")):
            parsed = parse_file(f)
            en_files[f.name] = parsed
            for k, entry in parsed.items():
                if k in en_seen:
                    errors.append(f"duplicate English key {k}: {en_seen[k]} and {f.name} "
                                  f"in {res.relative_to(root)}")
                en_seen[k] = f.name
                if entry["kind"] == "plurals":
                    check_plurals(f.relative_to(root), k, entry["slots"], "en")
    for loc_dir in sorted(res.glob("values-*")):
        if not loc_dir.is_dir() or not LOCALE_RE.fullmatch(loc_dir.name):
            continue
        code = locale_code(loc_dir.name)
        loc_files = {}
        for f in sorted(loc_dir.glob("*.xml")):
            rel = f.relative_to(root)
            if f.name not in en_files:
                errors.append(f"{rel}: no English values/{f.name} -- translated file must "
                              f"match an English file name (Weblate maps by file name)")
                continue
            parsed = parse_file(f)
            loc_files[f.name] = parsed
            for k, entry in parsed.items():
                if k not in en_files[f.name]:
                    where = en_seen.get(k, "not defined in any English file in this module")
                    errors.append(f"{rel}: key {k} does not belong in {f.name} (defined in {where})")
                    continue
                en_entry = en_files[f.name][k]
                if entry["kind"] != en_entry["kind"]:
                    errors.append(f"{rel}: key {k} is <{entry['kind']}> but English is <{en_entry['kind']}>")
                    continue
                if entry["kind"] == "plurals":
                    check_plurals(rel, k, entry["slots"], code, en_entry["slots"])
                    continue
                en_slots = en_entry["slots"]
                for slot, slot_data in entry["slots"].items():
                    if slot not in en_slots:
                        errors.append(f"{rel}: key {k} slot {slot or '-'} has no English counterpart")
                        continue
                    en_slot = en_slots[slot]
                    problem = fmt_mismatch(en_slot["tokens"], slot_data["tokens"])
                    if problem:
                        errors.append(
                            f"{rel}: key {k} slot {slot or '-'} format {fmt_display(slot_data['tokens'])} "
                            f"!= English {fmt_display(en_slot['tokens'])}: {problem}")
                    if slot_data["formatted"] != en_slot["formatted"]:
                        errors.append(
                            f"{rel}: key {k} slot {slot or '-'} formatted={str(slot_data['formatted']).lower()} "
                            f"!= English formatted={str(en_slot['formatted']).lower()}")
                if entry["kind"] == "string-array":
                    for slot in en_slots:
                        if slot not in entry["slots"]:
                            errors.append(f"{rel}: key {k} slot {slot} missing (English array item not translated)")
        # Pseudo-plural family completeness for this locale.
        for base, suffixes in PSEUDO_PLURAL_FAMILIES.items():
            en_file_name = None
            for fname, parsed in en_files.items():
                if any(f"{base}_{s}" in parsed or (s == suffixes[0] and base in parsed) for s in suffixes):
                    if f"{base}_{suffixes[0]}" in parsed or base in parsed:
                        en_file_name = fname
                        break
            if en_file_name is None:
                continue
            en_parsed = en_files[en_file_name]
            for suffix in suffixes:
                ekey = f"{base}_{suffix}"
                if ekey not in en_parsed:
                    errors.append(
                        f"{en_dir / en_file_name}: pseudo-plural family {base} registered suffix "
                        f"'{suffix}' missing in English (add the key or unregister the family)")
            loc_parsed = loc_files.get(en_file_name, {})
            # Only enforce family completeness once a locale has translated at
            # least one key in the family (so partial new locales like values-de
            # are not blocked before they reach that module/family).
            family_keys = {base} | {f"{base}_{s}" for s in suffixes}
            if not any(k in loc_parsed for k in family_keys):
                continue
            for suffix in suffixes:
                ekey = f"{base}_{suffix}"
                if ekey in loc_parsed:
                    continue
                if (base, suffix, code) in PSEUDO_PLURAL_ALLOWLIST:
                    continue
                loc_path = (loc_dir / en_file_name).relative_to(root)
                en_ref = en_dir / en_file_name
                errors.append(
                    f"{loc_path}: pseudo-plural family {base} missing key {ekey} for locale '{code}' "
                    f"(English {en_ref.relative_to(root)}:{find_line(en_ref, ekey)})")

if errors:
    print(f"translation layout: {len(errors)} problem(s):", file=sys.stderr)
    for e in errors:
        print(f"  {e}", file=sys.stderr)
    sys.exit(1)
print("translation layout: OK")
PYEOF

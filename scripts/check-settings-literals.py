#!/usr/bin/env python3
"""Settings literal-shim coverage guard.

feature/settings renders legacy hardcoded strings through its own Text()
shadow (LocalizedText.kt), which maps exact English literals to Russian.
A new literal that is not a key in that map silently shows English to RU
users. This guard fails when:

  * a non-empty, non-templated literal passed to settings-local Text(...) or
    title = "..." of SettingSection/SettingToggle/SettingCategory in
    feature/settings/src/{main,standalone,store} is missing from
    LocalizedText.kt (exact `when` keys + russianSearchTerms), or
  * a hardcoded UI literal appears outside feature/settings (bare Text("...")
    or positional Icon(..., "...") / contentDescription = "..."), except for
    the seed allowlist below (pre-existing D10 sites; migrate to R.string).

Concatenated literals ("a " + "b") are joined before lookup, matching how
the shim sees the fully built string at runtime. Templated literals
(containing $) are skipped: they cannot be exact map keys.

Usage: check-settings-literals.py [repo-root]
"""
import re
import sys
from pathlib import Path

LIT = r'"((?:[^"\\]|\\.)*)"'
TEXT_CALL = re.compile(r"\bText\s*\(\s*")
TITLE_CALL = re.compile(
    r"\b(?:SettingSection|SettingToggle|SettingCategory)\s*\(\s*(?:title\s*=\s*)?")
ICON_CALL = re.compile(r"\bIcon\s*\(")
CD_NAMED = re.compile(r"\bcontentDescription\s*=\s*")
CHAIN_TAIL = re.compile(r"\s*\+\s*")

# Pre-existing gaps inside feature/settings: dialog bodies in
# DataExportBackupScreen that have no LocalizedText.kt entry yet (RU users
# see English; LocalizedText.kt is frozen on the guardrails stack — add the
# exact-match entries there in a follow-up and delete these allowlist rows).
INSIDE_ALLOWLIST = {
    ("feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/DataExportBackupScreen.kt",
     "Enter your existing recovery key, then choose an encrypted backup to verify it against. Future backups in your folder will be encrypted with this key."),
    ("feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/DataExportBackupScreen.kt",
     "Restoring this backup would replace the sleep data now on this device. Somn has no reachable place to save a safety copy yet, so nothing has been restored. Choose a file for the safety copy, or cancel the restore."),
    ("feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/DataExportBackupScreen.kt",
     "This backup opened with a recovery key. Use the same key for future backups, so they stay encrypted with the key you already hold?"),
    ("feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/DataExportBackupScreen.kt",
     "Somn must restart now so your data loads safely. Please restart instead of continuing here."),
}

# Pre-existing hardcoded literals outside feature/settings (audit D10).
# Migrate each to stringResource(...) and delete its entry here.
OUTSIDE_ALLOWLIST = {
    # (repo-relative path, literal)
    ("feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/ManualSessionScreen.kt", "Back"),
    ("feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/TrendsScreen.kt", "Back"),
    ("feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/VitalsScreen.kt", "Back"),
    ("feature/onboarding/src/main/java/dev/vic41148/somn/feature/onboarding/ui/PermissionsScreen.kt", "Back"),
    ("app/src/standalone/java/dev/vic41148/somn/app/updates/UpdateRestorePrompt.kt", "OK"),
    ("feature/onboarding/src/main/java/dev/vic41148/somn/feature/onboarding/ui/SleepGoalScreen.kt", "5h"),
    ("feature/onboarding/src/main/java/dev/vic41148/somn/feature/onboarding/ui/SleepGoalScreen.kt", "12h"),
}


def unescape(s):
    return s.replace('\\"', '"').replace("\\\\", "\\").replace("\\n", "\n").replace("\\t", "\t")


def line_no(text, pos):
    return text.count("\n", 0, pos) + 1


def read_literal_chain(text, start):
    """At a '"' position, read a '+''-joined literal chain. Return joined
    raw content (still escaped parts joined) and end position."""
    parts = []
    pos = start
    while True:
        m = re.match(LIT, text[pos:])
        if not m:
            break
        parts.append(m.group(1))
        pos += m.end()
        tail = CHAIN_TAIL.match(text, pos)
        if tail and text[tail.end():tail.end() + 1] == '"':
            pos = tail.end()
            continue
        break
    return "".join(parts), pos


def literal_at(text, pos):
    if pos >= len(text) or text[pos] != '"':
        return None
    raw, _end = read_literal_chain(text, pos)
    return raw


def parse_shim_keys(root):
    shim = (root / "feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/LocalizedText.kt")
    text = shim.read_text(errors="ignore")
    exact = {unescape(m.group(1)) for m in re.finditer(r'^\s*"((?:[^"\\]|\\.)*)"\s*->', text, re.M)}
    terms = {unescape(m.group(1)) for m in re.finditer(r'^\s*"((?:[^"\\]|\\.)*)"\s+to\s', text, re.M)}
    return exact | terms


def icon_positional_literals(text):
    """Yield (pos_of_quote, literal) for Icon(...) calls whose positional
    contentDescription argument is a string literal."""
    out = []
    for m in ICON_CALL.finditer(text):
        # Balanced scan from the '(' after Icon.
        depth = 0
        i = m.end() - 1  # at '('
        start = i
        in_str = False
        esc = False
        while i < len(text):
            ch = text[i]
            if in_str:
                if esc:
                    esc = False
                elif ch == "\\":
                    esc = True
                elif ch == '"':
                    in_str = False
            elif ch == '"':
                in_str = True
            elif ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
                if depth == 0:
                    break
            i += 1
        window = text[start:i]
        # Named form first.
        named = CD_NAMED.search(window)
        if named:
            qpos = start + named.end()
            lit = literal_at(text, qpos)
            if lit is not None:
                out.append((qpos, lit))
            continue
        # Positional: first top-level comma followed by a literal.
        depth = 0
        in_str = False
        esc = False
        j = start + 1
        while j < i:
            ch = text[j]
            if in_str:
                if esc:
                    esc = False
                elif ch == "\\":
                    esc = True
                elif ch == '"':
                    in_str = False
            elif ch == '"':
                in_str = True
            elif ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
            elif ch == "," and depth == 1:
                k = j + 1
                while k < i and text[k] in " \t\r\n":
                    k += 1
                if k < i and text[k] == '"':
                    lit = literal_at(text, k)
                    if lit is not None:
                        out.append((k, lit))
                    break
            j += 1
    return out


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    candidates = []
    if args:
        candidates.append(Path(args[0]))
    candidates.append(Path.cwd())
    candidates.append(Path(__file__).resolve().parent.parent)
    root = None
    for c in candidates:
        if (c / "feature/settings").is_dir():
            root = c.resolve()
            break
    if root is None:
        print("::error::could not locate repo root (feature/settings not found)")
        return 2

    errors = []
    keys = parse_shim_keys(root)

    def rel(p):
        return str(p.relative_to(root))

    # 1. Inside feature/settings: every Text/title literal must be a shim key.
    settings_base = root / "feature/settings/src"
    for srcset in ("main", "standalone", "store"):
        base = settings_base / srcset
        if not base.is_dir():
            continue
        for p in sorted(base.rglob("*.kt")):
            if p.name == "LocalizedText.kt":
                continue
            text = p.read_text(errors="ignore")
            for call_re, _label in ((TEXT_CALL, "Text"), (TITLE_CALL, "Setting*")):
                for m in call_re.finditer(text):
                    raw = literal_at(text, m.end())
                    if raw is None:
                        continue
                    lit = unescape(raw)
                    if not lit or "$" in lit:
                        continue
                    if lit not in keys and (rel(p), lit) not in INSIDE_ALLOWLIST:
                        errors.append(
                            f"{rel(p)}:{line_no(text, m.start())}: literal {lit[:80]!r} has no "
                            f"LocalizedText.kt entry — RU users will see English. Add the exact-match "
                            f"entry or use stringResource.")

    # 2. Outside feature/settings: no new hardcoded UI literals.
    for module in sorted(root.iterdir()):
        if not module.is_dir() or module.name.startswith("."):
            continue
        src = module / "src"
        if not src.is_dir():
            continue
        for srcset in ("main", "standalone", "store"):
            base = src / srcset
            if not base.is_dir():
                continue
            for p in sorted(base.rglob("*.kt")):
                r = rel(p)
                if r.startswith("feature/settings/"):
                    continue
                text = p.read_text(errors="ignore")
                for m in TEXT_CALL.finditer(text):
                    raw = literal_at(text, m.end())
                    if raw is None:
                        continue
                    lit = unescape(raw)
                    if not lit or "$" in lit:
                        continue
                    if (r, lit) in OUTSIDE_ALLOWLIST:
                        continue
                    errors.append(
                        f"{r}:{line_no(text, m.start())}: hardcoded Text({lit[:80]!r}) outside "
                        f"feature/settings bypasses Weblate — use stringResource.")
                for qpos, raw in icon_positional_literals(text):
                    lit = unescape(raw)
                    if not lit or "$" in lit:
                        continue
                    if (r, lit) in OUTSIDE_ALLOWLIST:
                        continue
                    errors.append(
                        f"{r}:{line_no(text, qpos)}: hardcoded icon contentDescription {lit[:80]!r} "
                        f"bypasses Weblate — use stringResource.")

    if errors:
        print(f"settings-literals: {len(errors)} problem(s):", file=sys.stderr)
        for e in errors:
            print(f"  {e}", file=sys.stderr)
        return 1
    print("settings-literals: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())

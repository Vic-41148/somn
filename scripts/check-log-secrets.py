#!/usr/bin/env python3
"""Log-secret and test-hygiene guard.

Fails when:
  * a Log.* call in src/{main,standalone,store} Kotlin interpolates a
    sensitive identifier (passphrase, password, recoveryKey, dbKey,
    credential, secret) or a filesystem `.path` / `.absolutePath`
    (log the File.name instead);
  * any Kotlin file (main or test) references GlobalScope, io.mockk, or
    org.mockito (zero occurrences today; keep it that way).

String *text* mentioning those words is fine (e.g. "no passphrase set");
only interpolated values are flagged.

Usage: check-log-secrets.py [repo-root]
"""
import re
import sys
from pathlib import Path

LOG_CALL = re.compile(r"(?:android\.util\.)?\bLog\.(v|d|i|w|e|wtf)\s*\(")
SENSITIVE_INTERP = re.compile(
    r"\$\{?\s*([A-Za-z_][A-Za-z0-9_]*)")
SENSITIVE_WORDS = ("passphrase", "password", "recoverykey", "dbkey", "credential", "secret")
PATH_ACCESS = re.compile(r"\.(absolutePath|path)\b")
BANNED = [
    (re.compile(r"\bGlobalScope\b"), "GlobalScope (use a scoped coroutine owner)"),
    (re.compile(r"io\.mockk|MockK"), "MockK (fakes/stubs only, see existing test style)"),
    (re.compile(r"org\.mockito|Mockito"), "Mockito (fakes/stubs only, see existing test style)"),
]
SRCSETS = ("main", "standalone", "store")


def call_window(text, start, limit=600):
    """Text from a Log call start to its balanced closing paren (string-aware)."""
    depth = 0
    in_str = False
    esc = False
    i = start
    end = min(len(text), start + limit)
    while i < end:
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
                return text[start:i + 1]
        i += 1
    return text[start:end]


def strip_string_literals(window):
    """Replace double-quoted literals with spaces so non-template Kotlin code
    (e.g. `"Missing " + dbFile.path`) can be inspected directly."""
    return re.sub(r'"(?:[^"\\]|\\.)*"', '""', window)


def path_exposure(window):
    """Return 'path'/'absolutePath' when exposed via template interpolation
    ($x.path / ${x.path}) or concatenation outside quotes (+ dbFile.path)."""
    if "$" in window:
        pm = PATH_ACCESS.search(window)
        if pm:
            return pm.group(1)
    outside = strip_string_literals(window)
    pm = PATH_ACCESS.search(outside)
    return pm.group(1) if pm else None


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    candidates = []
    if args:
        candidates.append(Path(args[0]))
    candidates.append(Path.cwd())
    candidates.append(Path(__file__).resolve().parent.parent)
    root = None
    for c in candidates:
        if (c / "settings.gradle.kts").is_file() or (c / "core").is_dir():
            root = c.resolve()
            break
    if root is None:
        print("::error::could not locate repo root")
        return 2

    errors = []

    def rel(p):
        return str(p.relative_to(root))

    for p in sorted(root.rglob("*.kt")):
        r = rel(p)
        parts = Path(r).parts
        if "build" in parts:
            continue
        try:
            si = parts.index("src")
        except ValueError:
            continue
        srcset = parts[si + 1] if si + 1 < len(parts) else ""
        text = p.read_text(errors="ignore")

        # Banned references everywhere (main + test + androidTest).
        for n, line in enumerate(text.splitlines(), 1):
            stripped = line.strip()
            if stripped.startswith("//"):
                continue
            for pat, label in BANNED:
                if pat.search(line):
                    errors.append(f"{r}:{n}: banned reference {label}")

        if srcset not in SRCSETS:
            continue
        for m in LOG_CALL.finditer(text):
            window = call_window(text, m.start())
            line_no = text.count("\n", 0, m.start()) + 1
            for im in SENSITIVE_INTERP.finditer(window):
                ident = im.group(1)
                if any(w in ident.lower() for w in SENSITIVE_WORDS):
                    errors.append(
                        f"{r}:{line_no}: Log call interpolates sensitive value '{ident}' — "
                        f"log the exception class or a redacted marker instead")
            exposed = path_exposure(window)
            if exposed:
                errors.append(
                    f"{r}:{line_no}: Log call exposes '.{exposed}' — log File.name instead")

    if errors:
        print(f"log-secrets: {len(errors)} problem(s):", file=sys.stderr)
        for e in errors:
            print(f"  {e}", file=sys.stderr)
        return 1
    print("log-secrets: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Release-metadata sync guard.

Validates that the three release surfaces agree before a tag is cut:
  * version.properties  (versionName x.y.z, versionCode derived below)
  * CHANGELOG.md        (exactly one ## header naming v<versionName>)
  * fastlane/metadata/android/en-US/changelogs/<versionCode>.txt
                        (exists, non-empty, <= 500 bytes for the current code)

The versionCode derivation mirrors app/build.gradle.kts exactly:
  major * 1_000_000 + minor * 1_000 + patch     (0.2.9 -> 2009)

Historical changelogs over 500 bytes are warnings, not failures, except the
current versionCode whose file must satisfy the limit. Four pre-guardrail
files are allowlisted by name below.

Usage:
  check-release-metadata.py [--tag vX.Y.Z] [repo-root]

--tag additionally verifies the tag equals v<versionName> and prints a
non-fatal ::warning:: when fdroid/dev.vic41148.somn.yml CurrentVersion lags
(the F-Droid submission snapshot is bumped manually per release).
"""
import re
import sys
from pathlib import Path

MAX_CHANGELOG_BYTES = 500
# Pre-guardrail oversize files (published before this check existed).
HISTORICAL_OVERSIZE_ALLOWLIST = {
    "2",     # 585 B, v0.1.0-era hotfix notes
    "3",     # 1235 B, v0.1.2 notes
    "2000",  # 613 B, v0.2.0 notes
    "2004",  # 520 B, v0.2.4 notes
}


def repo_root(arg):
    candidates = []
    if arg:
        candidates.append(Path(arg))
    candidates.append(Path.cwd())
    candidates.append(Path(__file__).resolve().parent.parent)
    for c in candidates:
        if (c / "version.properties").is_file():
            return c.resolve()
    return candidates[0].resolve()


def derived_version_code(version_name):
    parts = version_name.split(".")
    if len(parts) != 3 or not all(p.isdigit() for p in parts):
        return None
    major, minor, patch = (int(p) for p in parts)
    return major * 1_000_000 + minor * 1_000 + patch


def main():
    args = [a for a in sys.argv[1:]]
    tag = None
    if "--tag" in args:
        i = args.index("--tag")
        if i + 1 >= len(args):
            print("::error::--tag requires a value")
            return 2
        tag = args[i + 1]
        del args[i:i + 2]
    root = repo_root(args[0] if args else None)

    errors = []
    warnings = []

    props = {}
    vp = root / "version.properties"
    if not vp.is_file():
        errors.append("version.properties missing at repo root")
    else:
        for line in vp.read_text(errors="ignore").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()

    version_name = props.get("versionName", "")
    code_raw = props.get("versionCode", "")
    derived = derived_version_code(version_name) if version_name else None
    if derived is None:
        errors.append(f"version.properties versionName={version_name!r} is not numeric major.minor.patch")
    declared = int(code_raw) if code_raw.isdigit() else None
    if declared is None:
        errors.append(f"version.properties versionCode={code_raw!r} is not numeric")
    elif derived is not None and declared != derived:
        errors.append(
            f"version.properties versionCode={declared} but versionName={version_name} "
            f"derives {derived} (major*1000000 + minor*1000 + patch, app/build.gradle.kts)")

    version_code = declared if declared is not None else derived

    if version_name:
        changelog = root / "CHANGELOG.md"
        if not changelog.is_file():
            errors.append("CHANGELOG.md missing at repo root")
        else:
            headers = [ln for ln in changelog.read_text(errors="ignore").splitlines()
                       if ln.startswith("## ") and f"v{version_name}" in ln]
            if len(headers) != 1:
                errors.append(
                    f"CHANGELOG.md must have exactly one '## ...v{version_name}...' header, found {len(headers)}")

    changelog_dir = root / "fastlane/metadata/android/en-US/changelogs"
    if version_code is not None:
        current = changelog_dir / f"{version_code}.txt"
        if not current.is_file():
            errors.append(f"release-metadata: {current.relative_to(root)} missing for "
                          f"versionCode={version_code} (versionName={version_name}) — "
                          f"F-Droid will not publish a changelog for this versionCode")
        else:
            size = current.stat().st_size
            if size == 0:
                errors.append(f"{current.relative_to(root)} is empty")
            elif size > MAX_CHANGELOG_BYTES:
                errors.append(f"{current.relative_to(root)} is {size} bytes > {MAX_CHANGELOG_BYTES} "
                              f"(F-Droid changelog limit) — trim it before tagging")
    if changelog_dir.is_dir():
        for f in sorted(changelog_dir.glob("*.txt")):
            if version_code is not None and f.name == f"{version_code}.txt":
                continue
            size = f.stat().st_size
            if size > MAX_CHANGELOG_BYTES:
                stem = f.stem
                if stem in HISTORICAL_OVERSIZE_ALLOWLIST:
                    warnings.append(f"{f.relative_to(root)} {size} B exceeds {MAX_CHANGELOG_BYTES} B "
                                    f"(pre-guardrail allowlisted historical file)")
                else:
                    warnings.append(f"{f.relative_to(root)} {size} B exceeds {MAX_CHANGELOG_BYTES} B "
                                    f"(historical file; trim or allowlist deliberately)")

    if tag is not None:
        expected_tag = f"v{version_name}" if version_name else None
        if expected_tag is not None and tag != expected_tag:
            errors.append(f"tag {tag} does not match version.properties versionName={version_name} "
                          f"(expected {expected_tag})")
        fdroid = root / "fdroid/dev.vic41148.somn.yml"
        if fdroid.is_file() and version_name:
            text = fdroid.read_text(errors="ignore")
            cur_name = re.search(r"^CurrentVersion:\s*(\S+)", text, re.M)
            cur_code = re.search(r"^CurrentVersionCode:\s*(\S+)", text, re.M)
            if cur_name and cur_name.group(1) != version_name:
                warnings.append(f"fdroid/dev.vic41148.somn.yml CurrentVersion={cur_name.group(1)} "
                                f"lags version.properties {version_name} — bump the F-Droid submission snapshot")
            if cur_code and version_code is not None and cur_code.group(1) != str(version_code):
                warnings.append(f"fdroid/dev.vic41148.somn.yml CurrentVersionCode={cur_code.group(1)} "
                                f"lags version.properties {version_code}")

    for w in warnings:
        print(f"::warning::{w}")
    if errors:
        for e in errors:
            print(f"::error::{e}")
        print(f"release-metadata: {len(errors)} problem(s)")
        return 1
    print(f"release-metadata: OK (versionName={version_name} versionCode={version_code})")
    return 0


if __name__ == "__main__":
    sys.exit(main())

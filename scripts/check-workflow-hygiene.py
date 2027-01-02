#!/usr/bin/env python3
"""Workflow hygiene guard for .github/workflows/*.yml.

Enforces:
  * every `uses:` is pinned to a full 40-hex commit SHA;
  * each action repository uses ONE consistent SHA across all workflows
    (no silent pin drift between files);
  * every actions/checkout step sets `persist-credentials: false`, except
    allowlisted push-enabled jobs (they need the persisted token to push);
  * no `${{ github.event.* }}` / `${{ github.head_ref }}` interpolation
    inside `run:` blocks (script-injection pattern; pass values via env:).

Usage: check-workflow-hygiene.py [repo-root]
"""
import re
import sys
from pathlib import Path

SHA_RE = re.compile(r"^([0-9a-f]{40})$")
USES_RE = re.compile(r"^\s*(?:-\s*)?uses:\s*(\S+)\s*(?:#.*)?$")
PERSIST_RE = re.compile(r"persist-credentials:\s*(\S+)")
EVENT_EXPR_RE = re.compile(r"\$\{\{\s*github\.(event\.|head_ref\b)")

# (workflow file, job id) whose checkout must retain credentials because the
# job publishes/pushes with them:
#   nightly.yml `nightly` force-pushes the rolling `nightly` tag (git push).
#   release.yml `release` publishes the GitHub Release and uploads assets.
PERSIST_ALLOWLIST = {
    ("nightly.yml", "nightly"),
    ("release.yml", "release"),
}


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    candidates = []
    if args:
        candidates.append(Path(args[0]))
    candidates.append(Path.cwd())
    candidates.append(Path(__file__).resolve().parent.parent)
    root = None
    for c in candidates:
        if (c / ".github/workflows").is_dir():
            root = c.resolve()
            break
    if root is None:
        print("::error::could not locate repo root (.github/workflows not found)")
        return 2

    errors = []
    action_shas = {}  # repo -> {(sha, file, line)}

    wf_dir = root / ".github/workflows"
    for wf in sorted(wf_dir.glob("*.yml")):
        lines = wf.read_text(errors="ignore").splitlines()
        rel = f".github/workflows/{wf.name}"

        # Track current job id (two-space keys under the top-level jobs:).
        jobs_started = False
        current_job = None

        i = 0
        while i < len(lines):
            line = lines[i]
            if re.match(r"^jobs:\s*$", line):
                jobs_started = True
                i += 1
                continue
            if jobs_started:
                jm = re.match(r"^  ([\w][\w-]*):\s*$", line)
                if jm:
                    current_job = jm.group(1)
                elif re.match(r"^\S", line):
                    jobs_started = False

            um = USES_RE.match(line)
            if um:
                ref = um.group(1)
                if "@" not in ref:
                    errors.append(f"{rel}:{i + 1}: action '{ref}' has no @ref (must be SHA-pinned)")
                else:
                    repo, sha = ref.rsplit("@", 1)
                    if not SHA_RE.match(sha):
                        errors.append(f"{rel}:{i + 1}: action '{ref}' is not pinned to a 40-hex SHA")
                    else:
                        action_shas.setdefault(repo, set()).add((sha, rel, i + 1))

            if "actions/checkout@" in line:
                # Scan the step block for persist-credentials.
                indent = len(line) - len(line.lstrip())
                value = None
                j = i + 1
                while j < len(lines) and j < i + 12:
                    nxt = lines[j]
                    if nxt.strip() == "":
                        j += 1
                        continue
                    nindent = len(nxt) - len(nxt.lstrip())
                    if nindent <= indent and re.match(r"\s*-\s", nxt):
                        break
                    pm = PERSIST_RE.search(nxt)
                    if pm:
                        value = pm.group(1)
                        break
                    if nindent <= indent and nxt.strip():
                        break
                    j += 1
                allow = (wf.name, current_job) in PERSIST_ALLOWLIST
                if value != "false" and not allow:
                    errors.append(
                        f"{rel}:{i + 1}: actions/checkout without 'persist-credentials: false' "
                        f"(job '{current_job}') — persisted tokens must not survive read-only jobs; "
                        f"if this job pushes to git, allowlist it in check-workflow-hygiene.py")

            # run: blocks — flag github.event/head_ref interpolation.
            run_m = re.match(r"^(\s*)(?:-\s*)?run:\s*(.*)$", line)
            if run_m:
                base_indent = len(run_m.group(1))
                rest = run_m.group(2).strip()
                block_lines = []
                if rest in ("|", ">", "|-", ">-", "|+", ">+"):
                    j = i + 1
                    while j < len(lines):
                        nxt = lines[j]
                        if nxt.strip() == "":
                            block_lines.append(nxt)
                            j += 1
                            continue
                        nindent = len(nxt) - len(nxt.lstrip())
                        if nindent > base_indent:
                            block_lines.append(nxt)
                            j += 1
                        else:
                            break
                    start_line = i + 2
                else:
                    block_lines = [line]
                    start_line = i + 1
                for off, bl in enumerate(block_lines):
                    if EVENT_EXPR_RE.search(bl):
                        errors.append(
                            f"{rel}:{start_line + off}: unsafe interpolation in run: block "
                            f"({bl.strip()[:100]}) — pass event values via env: instead")
            i += 1

    for repo, pins in sorted(action_shas.items()):
        shas = {sha for sha, _f, _l in pins}
        if len(shas) > 1:
            detail = ", ".join(f"{sha[:12]} at {f}:{n}" for sha, f, n in sorted(pins))
            errors.append(f"action '{repo}' pinned to {len(shas)} different SHAs ({detail}) — "
                          f"update every workflow to a single pin")

    if errors:
        print(f"workflow-hygiene: {len(errors)} problem(s):", file=sys.stderr)
        for e in errors:
            print(f"  {e}", file=sys.stderr)
        return 1
    print("workflow-hygiene: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())

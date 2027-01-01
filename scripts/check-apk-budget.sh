#!/usr/bin/env bash
# APK content budget guard: the YAMNet model is runtime-downloaded and
# checksum-pinned (core/data YamnetModelRepository), never bundled, and
# assets/ stays small. Fails on any .tflite entry, total assets over
# 256 KiB, or a single assets/ entry over 1 MiB.
# Usage: check-apk-budget.sh <apk> [apk ...]
set -euo pipefail

if [ "$#" -lt 1 ]; then
  echo "usage: check-apk-budget.sh <apk> [apk ...]" >&2
  exit 2
fi

python3 - "$@" <<'PYEOF'
import sys, zipfile

MAX_TOTAL_ASSETS = 262_144       # 256 KiB
MAX_SINGLE_ASSET = 1_048_576     # 1 MiB
fail = False

for apk in sys.argv[1:]:
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        bundled = [n for n in names if n.lower().endswith(".tflite")]
        if bundled:
            print(f"::error::{apk}: bundled model file(s) {bundled} — the YAMNet model is "
                  f"runtime-downloaded and checksum-pinned, never packaged", file=sys.stderr)
            fail = True
        assets = [(i.file_size, i.filename) for i in z.infolist()
                  if i.filename.startswith("assets/") and not i.filename.endswith("/")]
        total = sum(s for s, _ in assets)
        largest = max(assets, default=(0, "-"))
        print(f"{apk}: assets total={total} B largest={largest[1]} ({largest[0]} B)")
        if total > MAX_TOTAL_ASSETS:
            print(f"::error::{apk}: assets total {total} B > {MAX_TOTAL_ASSETS} B budget", file=sys.stderr)
            fail = True
        if largest[0] > MAX_SINGLE_ASSET:
            print(f"::error::{apk}: single asset {largest[1]} is {largest[0]} B > {MAX_SINGLE_ASSET} B budget",
                  file=sys.stderr)
            fail = True

sys.exit(1 if fail else 0)
PYEOF

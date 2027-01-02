#!/usr/bin/env bash
# ─────────────────────────────────────────────────────────────────────────────
# seed-somn-demo.sh — RETIRED. Fails fast before touching any device.
#
# The app database is now SQLCipher-encrypted, so host sqlite3/python cannot
# open the pulled DB this script used to edit. It used to fail mid-run at the
# seed step, after already uninstalling and reinstalling the app. Use the
# supported in-app seeder instead:
#
#   bash scripts/seed-debug.sh [--yes]
#
# seed-debug.sh broadcasts to the debug-only DebugSeeder, which inserts demo
# data through the app's own repositories against the encrypted DB. The shape
# differs from the retired seeder: DebugSeeder seeds 30 nights and does not
# fabricate user profiles, so the old --profile cycling|default variants (and
# seed-demo.sh / reset-demo.sh, which wrapped this script) have no equivalent
# until DebugSeeder grows profile support. seed-somn-demo.py remains in the
# repo only as a record of the retired fabricated dataset.
# ─────────────────────────────────────────────────────────────────────────────
set -euo pipefail

echo "seed-somn-demo.sh is retired: the Somn database is SQLCipher-encrypted and" >&2
echo "host sqlite3/python cannot open it. Nothing was changed on any device." >&2
echo >&2
echo "Use the supported in-app seeder instead:" >&2
echo "  bash scripts/seed-debug.sh [--yes]" >&2
echo >&2
echo "Note: DebugSeeder seeds 30 nights and does not fabricate user profiles, so the" >&2
echo "old --profile cycling|default variants are not supported by seed-debug.sh." >&2
exit 1

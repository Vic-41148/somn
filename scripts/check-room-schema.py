#!/usr/bin/env python3
"""Room schema invariant guard (structural half; CI also diffs the
regenerated schema directory after assemble).

Verifies:
  * SleepDatabase @Database(version = N) == SCHEMA_VERSION == N
  * core/data/schemas/<fqcn>/<N>.json exists and database.version == N
  * @Database(entities = [...]) count == schema JSON entities count
  * Migration(k, k+1) pairs are contiguous from 2 to N in Migrations.kt
  * every Migration val is registered in ALL_MIGRATIONS

Usage: check-room-schema.py [repo-root]
"""
import json
import re
import sys
from pathlib import Path

DB_REL = "core/data/src/main/java/dev/vic41148/somn/core/data/database/SleepDatabase.kt"
MIG_REL = "core/data/src/main/java/dev/vic41148/somn/core/data/database/Migrations.kt"
FQCN = "dev.vic41148.somn.core.data.database.SleepDatabase"


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    candidates = []
    if args:
        candidates.append(Path(args[0]))
    candidates.append(Path.cwd())
    candidates.append(Path(__file__).resolve().parent.parent)
    root = None
    for c in candidates:
        if (c / DB_REL).is_file():
            root = c.resolve()
            break
    if root is None:
        print("::error::could not locate repo root (SleepDatabase.kt not found)")
        return 2

    errors = []
    db_text = (root / DB_REL).read_text(errors="ignore")

    vm = re.search(r"@Database\([\s\S]*?version\s*=\s*(\d+)", db_text)
    if not vm:
        errors.append(f"{DB_REL}: @Database(version = N) not found")
        version = None
    else:
        version = int(vm.group(1))

    sm = re.search(r"const\s+val\s+SCHEMA_VERSION\s*=\s*(\d+)", db_text)
    schema_version = int(sm.group(1)) if sm else None
    if schema_version is None:
        errors.append(f"{DB_REL}: SCHEMA_VERSION not found")
    if version is not None and schema_version is not None and version != schema_version:
        errors.append(f"{DB_REL}: @Database version={version} != SCHEMA_VERSION={schema_version} — bump both")

    # Entity count from @Database(entities = [ ... ]).
    em = re.search(r"entities\s*=\s*\[([\s\S]*?)\]", db_text)
    entity_names = re.findall(r"(\w+)::class", em.group(1)) if em else []
    if not entity_names:
        errors.append(f"{DB_REL}: could not parse @Database entities list")

    if version is not None:
        schema_path = root / f"core/data/schemas/{FQCN}/{version}.json"
        if not schema_path.is_file():
            errors.append(f"{schema_path.relative_to(root)} missing for database version {version} — "
                          f"entity changed without committing the regenerated schema (or version not bumped)")
        else:
            try:
                data = json.loads(schema_path.read_text(errors="ignore"))
                db = data.get("database", {})
                if db.get("version") != version:
                    errors.append(f"{schema_path.relative_to(root)}: database.version={db.get('version')} != {version}")
                schema_entities = db.get("entities", [])
                if len(schema_entities) != len(entity_names):
                    errors.append(
                        f"{schema_path.relative_to(root)}: {len(schema_entities)} entities != "
                        f"{len(entity_names)} @Database entities in {DB_REL} ({', '.join(entity_names)})")
            except (json.JSONDecodeError, OSError) as e:
                errors.append(f"{schema_path.relative_to(root)}: unparsable schema JSON: {e}")

    mig_path = root / MIG_REL
    if not mig_path.is_file():
        errors.append(f"{MIG_REL} missing")
    else:
        mig_text = mig_path.read_text(errors="ignore")
        pairs = {(int(a), int(b)) for a, b in re.findall(r"Migration\(\s*(\d+)\s*,\s*(\d+)\s*\)", mig_text)}
        if version is not None:
            expected = {(k, k + 1) for k in range(2, version)}
            missing = sorted(expected - pairs)
            extra = sorted(pairs - expected)
            if missing:
                errors.append(f"{MIG_REL}: missing migration(s) {missing} for database version {version} "
                              f"(contiguous chain 2..{version} required)")
            if extra:
                errors.append(f"{MIG_REL}: migration(s) {extra} outside the 2..{version} chain")
        declared = set(re.findall(r"val\s+(MIGRATION_\d+_\d+)\b", mig_text))
        am = re.search(r"val\s+ALL_MIGRATIONS[\s\S]*?arrayOf\(([\s\S]*?)\)", mig_text)
        registered = set(re.findall(r"\b(MIGRATION_\d+_\d+)\b", am.group(1))) if am else set()
        unregistered = sorted(declared - registered)
        if unregistered:
            errors.append(f"{MIG_REL}: migration(s) {unregistered} declared but not in ALL_MIGRATIONS")
        phantom = sorted(registered - declared)
        if phantom:
            errors.append(f"{MIG_REL}: ALL_MIGRATIONS references undeclared migration(s) {phantom}")

    if errors:
        print(f"room-schema: {len(errors)} problem(s):", file=sys.stderr)
        for e in errors:
            print(f"  {e}", file=sys.stderr)
        return 1
    print(f"room-schema: OK (version={version} entities={len(entity_names)})")
    return 0


if __name__ == "__main__":
    sys.exit(main())

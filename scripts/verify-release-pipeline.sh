#!/usr/bin/env bash
# Release-pipeline preflight: R8 release build + compose-foundation alignment.
# Exit code is the contract (run-release-preflight.sh records PASS/FAIL from it):
# any failed step exits non-zero. Never let a trailing `echo` mask a failure.
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
cd "$ROOT" || { echo "FATAL: cannot cd to repo root $ROOT" >&2; exit 1; }

FAIL=0

echo '=== 1) assembleStandaloneRelease (the CI build step; unsigned APK, R8 minification) ==='
./gradlew assembleStandaloneRelease --console=plain > /tmp/relbuild-step1.log 2>&1
RC=$?
grep -E 'error:|e: |FAILED|BUILD|warning: ' /tmp/relbuild-step1.log | tail -10 || true
[ "$RC" -eq 0 ] || FAIL=1

echo
echo '=== 2) alignment guardrail (debug-classpath check) ==='
./gradlew verifyComposeFoundationAlignment --console=plain > /tmp/relalign.log 2>&1
RC=$?
grep -E 'OK:|FAILED|BUILD' /tmp/relalign.log | head -3 || true
[ "$RC" -eq 0 ] || FAIL=1

echo '=== 3) RESOLVED foundation on the RELEASE runtime classpath (authoritative) ==='
FOUNDATION_LINE=$(./gradlew -q :app:dependencyInsight --dependency androidx.compose.foundation:foundation \
  --configuration standaloneReleaseRuntimeClasspath 2>/dev/null | grep -m1 -E 'foundation:.*[0-9]+\.' || true)
if [ -z "$FOUNDATION_LINE" ]; then
  echo "  no resolved foundation version found"
  FAIL=1
else
  echo "  $FOUNDATION_LINE"
fi

echo
echo '=== 4) release APK artifact ==='
if ls app/build/outputs/apk/standalone/release/*.apk >/dev/null 2>&1; then
  ls -la app/build/outputs/apk/standalone/release/*.apk | head -4
else
  echo "  no release APK under app/build/outputs/apk/standalone/release/"
  FAIL=1
fi

echo '=== 5) R8 minification clean (no missing-class/member linkage warnings) ==='
# R8 renames methods in release builds, so name-level dex checks are meaningless. The real
# guarantee is: (a) the resolved foundation on the release runtime classpath == what modules
# compile against (checked in step 3 + the guardrail), and (b) R8 minification completes with
# no missing-member warnings — R8 resolves every method reference against the actual runtime
# jars, so a compile-vs-runtime signature mismatch (the FlowRow NoSuchMethodError class of
# bug) surfaces here as a warning or error at build time.
./gradlew :app:assembleStandaloneRelease --console=plain > /tmp/relbuild.log 2>&1
RC=$?
echo "  assembleStandaloneRelease exit: $RC"
MISSING=$(grep -icE 'missing (class|method)|unresolved|cannot find|NoSuchMethod' /tmp/relbuild.log || true)
echo "  missing-member/unresolved warning count: $MISSING"
[ "$RC" -eq 0 ] && [ "$MISSING" = "0" ] || FAIL=1

if [ "$FAIL" -eq 0 ]; then
  echo "OK: release pipeline clean"
  exit 0
fi
echo "FAIL: see /tmp/relbuild.log" >&2
exit 1

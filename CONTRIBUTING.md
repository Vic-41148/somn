# Contributing to Somn

Welcome! We're glad you're here. Somn is a privacy-first, open-source sleep
tracker for Android, and it is built by people like you — contributors of every
level are welcome, whether you're fixing a typo, squashing a bug, or building a
whole feature.

**No experience required.** If you've never opened a pull request before,that's fine — this document walks you through the whole flow, and the maintainer is
friendly. Ask for help on any open issue; nobody expects you to know everything
upfront.

---

## Table of contents

- [What we're building](#what-were-building)
- [Ground rules](#ground-rules)
- [Ways to contribute](#ways-to-contribute)
- [Getting started](#getting-started)
- [Finding something to work on](#finding-something-to-work-on)
- [Making a change (step by step)](#making-a-change-step-by-step)
- [Branch protection & CI](#branch-protection--ci)
- [Code style & conventions](#code-style--conventions)
- [Testing](#testing)
- [Privacy guardrails](#privacy-guardrails)
- [Reporting a security issue](#reporting-a-security-issue)
- [Code of conduct](#code-of-conduct)
- [License](#license)

---

## What we're building

Somn tracks sleep using nothing but your phone's accelerometer — no wearable
required. It scores sleep with age-calibrated algorithms, adjusts for biological
profile (menstrual cycle, pregnancy, neurodivergent profiles), and keeps every
byte of data on-device.

The thing that makes Somn different: **privacy is the product**. No accounts, no
cloud, no telemetry, no Google Play Services. Everything you record stays on your
phone unless you explicitly set up encrypted NAS backup.

You can read the full feature list and architecture in the
[README](README.md).

## Ground rules

- **License:** Somn is GPL-3.0. Contributions are made under that license, so by
  submitting a pull request you agree to release your work under it.
- **Privacy first:** never add analytics, crash reporting, advertising, or any
  code that phones home. If a change needs the `INTERNET` permission, it has to
  justify itself — see [Privacy guardrails](#privacy-guardrails).
- **No AI attribution:** commits must never include AI co-author credit or
  "Generated with ..." trailers. Just your real name and your work.
- **Source only:** `docs/` and `.planning/` are intentionally not tracked in git.
  Don't add files from those directories to a pull request.

## Ways to contribute

You don't have to write Kotlin to help:

- **Report bugs** — open an issue with the device, Android version, and what you
  were doing. If you can, attach a log or a screenshot.
- **Suggest features or ideas** — open an issue with the `enhancement` label.
  Ideas are cheap; good reasoning about *why* is gold.
- **Write code** — bugs, tests, and roadmap items (see below).
- **Improve documentation** — the README, this file, or in-code docs.
- **Test on real hardware** — sleep tracking is only as good as the phones it
  runs on. If you have a device, help verify behavior in the real world.
- **Review others' pull requests** — even a "looks good, tested on my Pixel" is
  genuinely valuable.
- **Translate** — the app's strings live in `app/src/main/res/values*/`.

## Getting started

### Prerequisites

- **JDK 17** (required — the build is pinned to it)
- **Android Studio** Meerkat or later, **or** the Android SDK with build tools 35
- An Android device or emulator running **API 26+**

> Note: `gradle.properties` pins `org.gradle.java.home` to a local JDK path. If
> your JDK 17 lives elsewhere, override it per-invocation with
> `-Dorg.gradle.java.home="$JAVA_HOME"` rather than editing the file.

### Building

```bash
git clone https://github.com/Vic-41148/somn.git
cd somn
./gradlew assembleStandaloneDebug   # debug APK (standalone channel)
./gradlew testStandaloneDebugUnitTest testDebugUnitTest   # full unit-test suite (498)
./gradlew lintStandaloneDebug       # Android Lint
```

Open the project in Android Studio, sync Gradle, and run on your device.

Two `channel` flavors ship: `standalone` (default — self-updater reads GitHub Releases)
and `store` (F-Droid/Izzy — no updater code). The tasks above use the `standalone`
channel. To target the store channel, replace `standalone` with `store` throughout
(e.g. `assembleStoreDebug`, `testStoreDebugUnitTest`).

### Seeding demo data (development)

`scripts/seed-somn-demo.sh` installs the debug build on a connected device. It seeds
**fabricated** state: a demo profile, 7 nights of sleep sessions with sleep epochs, audio
events, habit logs, external vitals (HR/HRV/SpO2 as if written by a paired wearable via
Health Connect), tags and a couple of smart alarms. The script writes the Room DB directly
via `run-as`. **It uninstalls any existing Somn install on the device first.** It refuses to
run in CI. It requires exactly one connected device:

```bash
bash scripts/seed-somn-demo.sh --yes                  # baseline MALE profile
bash scripts/seed-somn-demo.sh --yes --profile cycling  # FEMALE + CYCLING (cycle UI)
```

Re-runs produce the same state every time. See
`scripts/seed-somn-demo-checklist.md` for the full procedure and verification steps.

## Finding something to work on

- Check the **open issues** — anything labeled `good first issue` is a great
  starting point.
- The **On the Roadmap** section of the README lists upcoming work. If you see
  something you'd like to build, say so in the issue tracker first so work isn't
  duplicated.
- **Tests are always welcome.** The algorithmic core (sleep score, stage
  classification, sleep debt, correlations) has grown solid coverage, but more is
  better — and tests don't need design approval.

## Making a change (step by step)

The short version: fork, branch, commit, open a pull request to `dev`.

```bash
# 1. Fork the repo on GitHub, then:
git clone https://github.com/<your-username>/somn.git
cd somn
git remote add upstream https://github.com/Vic-41148/somn.git

# 2. Branch off the latest dev
git fetch upstream
git checkout -b feature/my-feature upstream/dev

# 3. Make your changes, then run the checks
./gradlew testStandaloneDebugUnitTest testDebugUnitTest -Dorg.gradle.java.home="$JAVA_HOME"
./gradlew lintStandaloneDebug -Dorg.gradle.java.home="$JAVA_HOME"

# 4. Commit with a clear message (conventional commits preferred)
git add .
git commit -m "feat(tracking): add widget summary of last night's sleep"

# 5. Push and open a pull request against main
git push -u origin feature/my-feature
```

Then open a pull request **against `main`**. `main` is both the integration
and the release branch: every change lands there by pull request, and releases
are tags cut from it.

### Commit message style

We use conventional commit prefixes so the history stays readable:

- `feat(scope):` — a new feature
- `fix(scope):` — a bug fix
- `docs:` — documentation only
- `test:` — tests only
- `refactor:` — no behavior change
- `chore:` / `ci:` — housekeeping or CI

Example scopes: `tracking`, `alarm`, `analytics`, `habits`, `settings`,
`onboarding`, `audio`, `data`, `notifications`, `privacy`.

## Cutting a release

Releases are driven by tags, not by hand. The `Release` workflow builds and signs
per-ABI standalone APKs (`Somn-<tag>-arm64-v8a.apk`, `Somn-<tag>-armeabi-v7a.apk`), the universal
fallback (`Somn-<tag>.apk`), and `Somn-store-<tag>.apk` on every `v*` tag push and publishes the
GitHub Release automatically; the release title and body are read from `CHANGELOG.md` (the
section whose header contains the tag name), so there is no separate notes file
to maintain.

1. Add a section to the top of `CHANGELOG.md` whose header contains the tag, for
   example `## Somn v0.2.0 — ...`. The release body will be exactly that section;
   use `### ` (or deeper) for subheadings inside it, since the next `## `-level
   header is what terminates the section.
2. Set `versionName` and `versionCode` in `version.properties` (for example
   `0.2.0` and `2000`). `versionCode` must equal
   `major * 1_000_000 + minor * 1_000 + patch`; the Gradle build fails if the
   literal and the value derived from `versionName` disagree. The `Release`
   workflow refuses to publish when the pushed tag and this file disagree. Add the
   store changelog under `fastlane/metadata/android/en-US/changelogs/` as
   `<versionCode>.txt` (for example `2000.txt`).
3. Run the release preflight: `scripts/run-release-preflight.sh`.
4. Land the release changes on `main` through a pull request, then push the tag from `main` (for example
   `git push origin v0.2.0`). The workflow builds, signs, attaches
   `Somn-<tag>-arm64-v8a.apk`, `Somn-<tag>-armeabi-v7a.apk`, `Somn-<tag>.apk`,
   `Somn-store-<tag>.apk`, and `SHA256SUMS.txt`, and fills the release body from the
   matching `CHANGELOG.md` section. If no section matches the tag, the workflow
   fails instead of publishing an empty release.

## Branch protection & CI

`main` is protected on GitHub:

- **Direct pushes are blocked for non-admins.** All changes land via pull
  requests, which the maintainer reviews and merges for you.
- **Commits must be signed.** Branch protection on `main` requires verified
  signatures (GPG or SSH), so sign your commits. Unsigned commits cannot merge
  through the normal path.
- **CI must pass.** The following checks run on every PR and must be green:
  - `Build, test & lint` — `assembleStandaloneDebug`, unit tests, and Android Lint. The
    unit-test step also fails if the test count advertised in this file or in
    README.md no longer matches the suite total
  - `Privacy guardrails` — automated checks that protect the privacy promises
    (details below)
  - `Changelog kept in sync` — a commit that touches `app/`, `feature/`,
    `core/` or `build-logic/` must change `CHANGELOG.md` in the same commit
  - `Secrets scan` — fails the build if anything key- or token-shaped appears
    in the history reachable from the branch
  - `Style guardrails` — fails the build if emoji appear anywhere in tracked
    source or docs (see the no-emoji rule under code style below)
  - `Dependency Review` — fails the build if a new dependency carries a known
    vulnerable version
- **Branches must be up to date** before merging, and **force pushes** are
  blocked on protected branches.

If CI fails on your PR, don't worry — read the log, fix the issue, and push
again. The check names appear directly on the PR page.

## Code style & conventions

- **Kotlin + Jetpack Compose + Material 3.** Follow the style you see in the
  existing code.
- **Clean architecture, multi-module.** Keep changes inside the existing module
  boundaries — `core/*` for shared infrastructure, `feature/*` for screens.
  Don't introduce new architectural patterns or new charting/DI/DB libraries
  without discussing it first.
- **No emoji in source or user-facing text.** We deliberately removed them; keep
  it that way. This is enforced by CI — the `Style guardrails` check fails the
  build if any emoji (including symbols from the Miscellaneous Symbols block and
  emoji variation selectors) appears in a tracked file.
- **Kotlin-first APIs.** Prefer idiomatic Kotlin (immutability, `Flow`, coroutines)
  over Java-style patterns.
- **Accessibility matters.** New UI should have content descriptions and support
  screen readers, matching existing patterns.

When in doubt, match the surrounding code — consistency beats cleverness.

## Testing

Every pull request is expected to keep the test suite green:

```bash
./gradlew testStandaloneDebugUnitTest testDebugUnitTest
```

The suite currently runs 1259 unit tests — a number enforced by CI: if you add
or remove a test, update this line and the count in README.md in the same PR,
or the build fails. If you add a feature, add tests for it — especially for
pure logic like scoring, classification, and parsing. Pure functions with
well-defined inputs are the cheapest, highest-value tests you can write.

Two more suites run only in the nightly workflow (`.github/workflows/nightly.yml`),
not on PRs — they are slow, and a red nightly is the signal they exist:

- **Instrumented tests** (`instrumented-tests` job): the `core:data` backup/restore
  suite and the YAMNet synthetic-tone smoke test run on an Android emulator. Run them
  locally with `./gradlew :core:data:connectedStandaloneDebugAndroidTest` (the audio
  test needs `adb push model/yamnet.tflite /data/local/tmp/yamnet.tflite` first).
- **Coverage** (`coverage` job): `./gradlew koverHtmlReport` merges unit-test coverage
  across the Kover-applied modules (merged baseline ≈20% lines; `core:domain` ≈78%).
  Informational only — no gate. New code in pure modules should not drag their module
  percentage down.

## Privacy guardrails

Somn's privacy claims (see [PRIVACY.md](PRIVACY.md)) are enforced by CI, not
just by memory. A pull request fails the build if:

- any Google Play Services artifact reappears on the release classpath
- the Auto Backup / device-transfer opt-out is dropped
- `INTERNET` starts being contributed by any module other than `core:data`

These rules exist because a transitive dependency can silently reintroduce any of
these. If your change seems to trip one, read the failing check's log — it
usually names the offending artifact or module.

## Reporting a security issue

Somn is a health app; treat security seriously. **Do not open a public issue for
a vulnerability.** Instead, open a GitHub security advisory or reach out to the
maintainers privately, and we'll handle disclosure responsibly.

## Code of conduct

Be kind. This is a small, friendly open-source project. Harassment, hate speech,
and personal attacks have no place here — in issues, PRs, or comments. Everyone
is here to make sleep tracking better, and disagreement should always stay
technical and respectful.

## License

By contributing you agree that your contributions are licensed under the
[GNU General Public License v3.0](LICENSE), the same license as the project.

---

*Thank you for helping make Somn better. Every contribution counts, no matter
how small.*

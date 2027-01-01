<p align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" width="128" alt="Somn app icon">
</p>

<h1 align="center">Somn</h1>

<p align="center">
  <strong>A privacy-first, open-source sleep tracker for Android.</strong>
</p>

<p align="center">
  <strong>Free · Open source · No ads · No account · No wearable needed</strong>
</p>

<p align="center">
  <a href="https://github.com/Vic-41148/somn/releases/latest"><img src="https://img.shields.io/badge/Download_for_Android-4F6B92?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android"></a>
  <a href="https://f-droid.org/packages/dev.vic41148.somn/"><img src="https://img.shields.io/badge/Get_it_on_F--Droid-1976D2?style=for-the-badge&logo=f-droid&logoColor=white" alt="Get it on F-Droid"></a>
</p>

<p align="center">
  <a href="https://github.com/Vic-41148/somn/actions/workflows/ci.yml"><img src="https://github.com/Vic-41148/somn/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-blue.svg" alt="License: GPL v3"></a>
  <a href="https://github.com/Vic-41148/somn/releases"><img src="https://img.shields.io/github/v/release/Vic-41148/somn" alt="Latest release"></a>
  <a href="https://github.com/Vic-41148/somn/releases"><img src="https://img.shields.io/badge/Android-8.0%2B-green.svg" alt="Android 8.0+"></a>
  <a href="https://github.com/Vic-41148/somn"><img src="https://img.shields.io/github/languages/top/Vic-41148/somn" alt="Kotlin"></a>
  <a href="https://hosted.weblate.org/engage/somn/"><img src="https://hosted.weblate.org/widget/somn/svg-badge.svg" alt="Translation status"></a>
</p>

<p align="center"><em>"somn" — from Latin somnus, meaning sleep.</em></p>

Somn uses the built-in accelerometer to track sleep stages overnight. You do not need a
wearable. It scores sleep with age-calibrated algorithms, adjusts for your biological
profile, and keeps every byte of data on your device.

---

## Screenshots

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-home.png" width="220" alt="Home and tracking screen">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6-Detail.png" width="220" alt="Session detail with score ring">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3-History.png" width="220" alt="Sleep history and trends">
</p>
<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2-Habits.png" width="220" alt="Habit logging">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4-Alarms.png" width="220" alt="Smart alarms">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5-Settings.png" width="220" alt="Settings">
</p>

<!-- Same files double as the F-Droid store listing (see phoneScreenshots/README.txt). -->

---

## Highlights

| | |
|---|---|
| <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-home.png" width="180" alt="Home and tracking screen"> | ### Phone on the bed, stages by morning<br>The built-in accelerometer watches movement in 30-second epochs all night. Wake, light, deep, and REM land on your home screen by morning. No wearable, no pairing. |
| <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6-Detail.png" width="180" alt="Session detail with score ring"> | ### A score calibrated to your biology<br>Age, cycle phase, pregnancy, and ADHD or ASD modes adjust the scoring and the targets. The morning review shows the ring, the stages, and the data behind the number. |
| <img src="docs/readme/alarm-editor.png" width="180" alt="Smart alarm editor"> | ### Wake in light sleep, not mid-REM<br>The smart alarm eases the volume up inside your wake window. Set the window to zero and it rings at the set time only. |
| <img src="docs/readme/profile-settings.png" width="180" alt="Profile settings"> | ### Your profile, your switches<br>Date of birth, biological sex, life stage, and the ADHD and ASD modes stay editable in Settings. Everything lives on this device, and data leaves only through your own encrypted NAS backup. |

<p align="center">
  <strong><a href="#download">Download</a> · <a href="#first-night">First night</a> · <a href="#features">Features</a> · <a href="#privacy">Privacy</a> · <a href="#faq">FAQ</a> · <a href="#build--run">Build &amp; run</a></strong>
</p>

---

## Download

1. Open the [latest release](https://github.com/Vic-41148/somn/releases/latest) or [F-Droid](https://f-droid.org/packages/dev.vic41148.somn/). Download the APK. Through F-Droid, the app installs and updates itself.
2. Open the file. Allow installs from unknown sources if asked.
3. Open Somn. Pick a language and a time format, then follow the short onboarding. Every step can be skipped.

<!-- TODO: Obtainium badge once the app is submitted there. -->

> **Do not install v0.1.0.** It is deprecated and its release was removed. Tapping the
> Sleep button (and in some cases Settings) can close the app on Android 14+. Use v0.2.0
> or newer instead.

<details>
<summary>Verify your download</summary>

Every release ships `SHA256SUMS.txt`, a CycloneDX SBOM (`somn-bom.json`), and a
Sigstore bundle (`SHA256SUMS.txt.cosign.bundle`):

```
sha256sum -c SHA256SUMS.txt
cosign verify-blob --bundle SHA256SUMS.txt.cosign.bundle \
  --certificate-identity-regexp 'https://github.com/Vic-41148/somn/.github/workflows/release.yml@.*' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  SHA256SUMS.txt
```

</details>

---

## First night

| Want to | Do this |
|---|---|
| Track tonight | Home tab, tap the moon before bed. Leave the phone on the bed. |
| Wake gently | Alarms tab, tap +, set the time and the smart wake window. Zero means the alarm rings at the set time only. |
| Read your night | Dismiss the alarm for the morning review. Open History for trends and the hypnogram. |
| Edit your profile | Settings, Profile: date of birth, biological sex, life stage, ADHD and ASD modes. |
| Take your data out | Settings, Data: export CSV or JSON, or set up encrypted NAS backup. |

---

## Features

**Track & understand**

- **Overnight sleep tracking** — phone-on-bed accelerometer analysis in 30-second epochs. No wearable needed
- **Sleep stages** — Wake, Light, Deep and REM from movement magnitude & variability
- **Smart scoring** — weighted, age-calibrated, and aware of your biological profile (cycle phase, pregnancy, ADHD leniency)
- **History & hypnogram** — session list, detailed breakdowns, retroactive creation and editing
- **Morning review** — score ring plus stage breakdown after every night
- **Habits, debt & rhythm** — caffeine/alcohol/exercise/stress correlations, running sleep debt with recovery guidance, chronotype and social-jet-lag analysis
- **Consistency streaks** — grace nights and step-down, surfaced in a streak ledger
- **Home widgets** — Morning Briefing, Last Night, Weekly, Sleep Debt, Alarm, and Weekly Rhythm, plus a one-tap tracking widget

**Wake up & wind down**

- **Smart alarm** — gradual volume increase inside a configurable wake window
- **Wind-down exercises** — breathing routines, cognitive shuffle, ADHD cooldown — plus a gentle anti-snore vibration nudge and an adaptive bedtime reminder

**Open & private**

- **Audio monitoring** — snore, cough and sleep-talk detection with optional on-device YAMNet classification and breathing-rate estimation
- **Health Connect** — optional and off by default. Reads vitals from your other apps, writes Somn sessions back
- **Take your data with you** — CSV & JSON export, Sleep-as-Android import, encrypted NAS backup to your own server

The complete inventory lives in [FEATURES.md](FEATURES.md).

---

## Privacy

- **No analytics, no crash reporting, no ads, no account** — Somn uploads nothing unless you explicitly set up NAS backup
- **Everything stays on-device** — Room database, excluded from Google Auto Backup; recordings auto-expire after 7 days
- **Zero Google Play Services** in the release build; a single module declares `INTERNET`, used only for NAS backup, opt-in model download, and (standalone builds) update checks

Full details — every stored field, every permission, how to delete anything — are in
[PRIVACY.md](PRIVACY.md).

---

## FAQ

**Do I need a wearable or an account?**  
No. The phone accelerometer does the tracking, and Somn has no account system. Everything stays on this device unless you set up NAS backup yourself.

**Does tracking need internet?**  
No. Tracking, scoring, and alarms work offline. The network serves only optional features: encrypted NAS backup, the opt-in YAMNet model download, and update checks in standalone builds.

**Tracking stopped overnight. Why?**  
Battery optimization often kills overnight tracking. Somn warns you on the Home screen. Set Somn battery use to unrestricted in system settings.

**Which Android versions work?**  
Android 8.0 (API 26) and newer.

**Is there an iOS version?**  
No. Somn is Android only.

---

## Architecture

A multi-module Android app that follows clean architecture and unidirectional data flow.

```
app/                    → Application entry point, navigation, DI
core/
  ├── data/             → Room database, DAOs, entities, repositories, NAS backup, retention
  ├── domain/           → Models, use cases (pure Kotlin)
  ├── audio/            → Mic/sonar collectors, audio-event classification, breathing rate
  ├── health/           → Health Connect integration
  ├── notifications/    → Notification builders, weekly report worker
  └── ui/               → Design system, theme, shared composables
feature/
  ├── tracking/         → Sleep tracking service, accelerometer, home screen
  ├── alarm/            → Smart alarm system, receivers, firing UI
  ├── analytics/        → History, session detail, charts
  ├── habits/           → Habit logging, correlation & sleep-debt insights
  ├── winddown/         → Pre-sleep breathing and cognitive exercises
  ├── onboarding/       → Multi-step profile setup flow
  └── settings/         → App preferences
```

---

## Tech Stack

| Layer | Tech |
|---|---|
| Language | Kotlin |
| UI | Jetpack Compose + Material 3 |
| Navigation | Compose Navigation |
| DI | Hilt |
| Database | Room |
| Async | Kotlin Coroutines + Flow |
| Build | Gradle 9.9.0 (Kotlin DSL) + Version Catalog |
| Kotlin | 2.3.21 |
| Min SDK | 26 (Android 8.0) |
| Target SDK | 36 |
| AGP | 9.3.2 |

---

## Build & Run

Prerequisites: **JDK 17**, **Android Studio** Meerkat or later (or Android SDK with build
tools 35), a device or emulator on **API 26+**.

```bash
git clone https://github.com/Vic-41148/somn.git
cd somn
./gradlew assembleStandaloneDebug
```

The APK lands at `app/build/outputs/apk/standalone/debug/app-standalone-debug.apk`.
Build flavors, the JDK-path override, tests, lint and demo-data seeding are all covered
in [CONTRIBUTING.md](CONTRIBUTING.md). The full unit test suite must stay green --
run `./gradlew testStandaloneDebugUnitTest testDebugUnitTest`.

---

## Contributing

Contributions are welcome. This is an early-stage project — see the
[open issues](https://github.com/Vic-41148/somn/issues) for what is next.

Read [**CONTRIBUTING.md**](CONTRIBUTING.md) first. It covers how to build the project, how
to open a pull request against `main`, which CI checks must pass, and the coding and privacy
conventions of the project.

Quick start:

1. Fork the repo
2. Create a feature branch (`git checkout -b feature/my-feature`)
3. Commit your changes
4. Push and open a PR against `main`

### Translations

<a href="https://hosted.weblate.org/engage/somn/"><img src="https://hosted.weblate.org/widget/somn/horizontal-auto.svg" alt="Translation status"></a>

Somn uses [Hosted Weblate](https://hosted.weblate.org/projects/somn/) for community
translations. Sign in with a GitHub account to translate directly in your browser — no
git setup needed.

---

## License

The GNU General Public License v3.0 covers this project. See [LICENSE](LICENSE).

---

<p align="center">
  <sub>Built by <a href="https://github.com/Vic-41148">Vic-41148</a></sub>
</p>

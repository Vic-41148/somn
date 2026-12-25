# Changelog

All notable changes, newest first. The `Release` workflow publishes a GitHub
Release for every `v*` tag using the section of this file whose header contains
the tag — keep section headers unique and tag-containing (for example
`## Somn v0.2.3 — ...`).

## Unreleased

- **NAS sync no longer deletes your clips.** Uploading a recording to your server used to remove the copy on your phone, and the app cannot download it back, so the recording could no longer be played. Uploads are now backup copies only; clips are deleted only by the retention setting, as before. Clips already removed by earlier versions are not restored.
- **Backups no longer overwrite older backups.** Every backup now writes a new dated file stamped with this install, instead of replacing one shared file, so a fresh install pointed at an old backup folder can no longer erase the history in it. Files from before this change stay untouched (an old unencrypted copy in the folder now comes with a warning to move or delete it yourself), and only this install's own backups rotate — the newest per day for seven days. A device with no recorded data yet backs up nothing rather than writing an empty database over a folder's history. Every name is unique per run and never reuses a previous file, the written backup is read back and verified in full before any older backup is rotated out, and the settings copy in the folder is now dated the same way instead of being rewritten in place.
- **Restoring keeps the same recovery key.** After restoring an encrypted backup you can adopt the key you just used for future backups, and an existing key can be re-entered directly — it is verified against a backup you choose before it is saved. A backup problem right after dismissing an alarm also no longer crashes the alarm flow.
- **NAS snapshots no longer replace each other.** The server database snapshot used to be one fixed file, so a fresh install's first sync could overwrite the only remote copy of your history with an empty database. Snapshots now carry the install and a timestamp — so even two syncs on the same day cannot replace each other — an empty database uploads nothing, and nothing on the server is deleted by sync.
- **Restoring cannot strand your current data.** Before a restore replaces anything, Somn saves a copy of the data on the device — to your backup folder, or to a file you choose when no folder is set up — and refuses to continue when neither works, leaving the database untouched. Backups from a newer Somn version, from before schema 2, or files without a sleep database are refused before anything is touched, and old raw-format restores now copy through a temporary file instead of deleting the live database first.
- **After a restore, Somn restarts itself.** The app relaunches instead of asking you to close it by hand — including when the swap fails after the database was closed — and alarms belonging to the replaced data are switched off before the swap, so they cannot ring for data that is no longer there.
- **The backup after dismissing an alarm no longer keeps the alarm service waiting.** It used to run inline before the ringing service stopped, which could delay or lose the next alarm. The backup is now handed to background work and the service stops immediately — stopping the alarm no longer waits for its history write either, so a following alarm can never be stopped by the previous dismiss.
- **The backup made before an update can actually be restored now.** It used to be a spreadsheet-style export the restore prompt could not read back — it reported success with zero nights restored and deleted the backup anyway. The pre-update backup is now a full database snapshot and the prompt restores it through the normal restore path. The file is only deleted after a verified restore: "Not now" and failures keep it for the next launch, a new backup never replaces the previous one until it has been verified, and a device with no data yet backs up nothing. When a recovery key is set, an encrypted copy is also kept in visible storage so a reinstall can find it.
- **A generated recovery key is not active until you say you saved it.** Dismissing the show-once dialog used to leave the new key active with no copy left anywhere, so later backups were encrypted behind a key nobody held. The key now becomes active only when you tap "I saved it" or save it to a file; dismissing it leaves your previous key in place.
- **Database trouble no longer destroys the database or its key.** Any failure opening the database used to move it aside under a name no file picker can reach, delete its key, and start over with a fresh empty database. Both files are now left untouched so the data stays recoverable, the old-plaintext upgrade swaps in its verified encrypted copy without deleting the original first, and the post-update restore prompt now appears only after the app lock is unlocked.
- **"Delete everything" actually deletes everything on this device.** It used to delete your recordings first and then fail before clearing any data, leaving rows pointing at missing files. Alarms are now switched off first so none stay armed, the tables are cleared, and only then are recordings — including ones no longer referenced by any session — and backup copies held in app storage (the pre-update snapshot, staging files) removed. The encrypted copy Somn kept in your Downloads folder before an update is deleted too, so wiped data cannot be offered straight back after a reinstall. Copies you keep outside the app, in your chosen backup folder or on your server, are untouched.
- **Releases now run the tests before signing anything.** A tagged release first runs the full unit-test suites and the backup/restore and update-restore emulator suites; building, signing, and publishing only start when they pass.
- **Internal lint cleanup** in the sleep-stage chart summary (no user-facing change), so the full lintDebug run is green again.
- **Internal only:** extracted the app-lock first gate check and the wipe alarm cancellation into testable helpers, with tests for the lock gate and the release workflow gate (no user-facing change).
- **Internal only:** extracted the update-restore outcome decisions and the recovery-key activation state into testable helpers, with behavioural tests (no user-facing change).
- **The post-update restore restart can't be waved away.** The result dialog after a pre-update restore could be dismissed by tapping outside it, leaving the app running on a closed database with the restored alarms never switched back on. It now stays until you tap Restart, and a recovery key typed into that prompt is saved before the restart is offered, so later backups stay encrypted with the key you hold. The safety copy taken before a restore is likewise encrypted with the key you just entered.
- **Backups work again after a restore.** If your backups had stopped working after you restored an old backup, updating fixes them on their own — the nights you restored are kept, no second restore is needed, and new backups save normally again. (Exports now skip a framework bookkeeping table that restored databases carry.) Restores also open the candidate file with the real database engine before swapping anything in, so a file with the right table names but wrong columns is refused instead of crash-looping the app, and old spreadsheet-style export files are no longer offered as restorable (they stay in your Downloads folder, untouched).
- **A following alarm can't be switched off by the previous one's dismiss.** Dismissing an alarm suspended while reading settings; an alarm starting on the same service in that window could be stopped by the stale dismiss. Dismissals now carry the episode they belong to and stand down if a newer alarm has taken over.
- **Internal only:** restore and delete-everything now run under the same lock as backup writes, and a failed database probe is reported as a backup failure instead of being mistaken for an empty database (no user-facing change).
- **Internal only:** the backup taken before an update now passes a full integrity check before any older backup is replaced, and snapshot writing takes the same lock as other backups (no user-facing change).
- **Internal only — recorded follow-ups, deliberately not fixed in this round:** a failed delete of the visible Downloads mirror after a reinstall is currently swallowed, so a mirror can theoretically survive "Delete everything" and be offered again; the restore column check has no automated sync test against the database schema and one must land before the next schema version; a backup holds its lock for the whole written-file read-back with no timeout, so a stalled backup folder can make a restore or wipe wait indefinitely; and alarm dismissals dropped as stale are not logged. None has a known user-visible trigger today.

## Somn v0.2.4 — bugfix release

- **Downgrade button removed from Updates.** Version history offered a downgrade that downloaded the older release, then asked you to uninstall — but the uninstall also deletes the backup the flow had just made (it lived in app-private storage), so anyone without NAS sync or a manual export could lose their data. Older releases in the list are now informational only.
- **Health Connect sync heals itself.** Every finished night now goes through one sync path, whichever way tracking ended — including notification-stop and recovered interrupted nights, which previously never exported. Nights that could not reach Health Connect retry automatically the next time the app opens, and re-running sync never duplicates a night. (#114)
- **Translation pull requests land gradually.** CI exempts translated string files from the changelog rule, and partly translated locales now warn in lint instead of failing, so Weblate contributions can merge before they are complete. Extra keys and broken format strings still fail. (#168)
- **Translation files tidied for Weblate.** Korean and Russian onboarding strings moved into the files Weblate maps by name, so translators see them as translated instead of missing; a CI check now guards the layout and format arguments. (#168)
- **Sleep exports survive pickups.** A lift or big movement mid-night no longer invalidates the whole Health Connect record. Accidental sessions under 10 minutes stay unexported. Skipped exports now log the reason. (#114)
- **Edit your profile in Settings.** Date of birth, biological sex, life stage, and the ADHD and ASD modes are now editable after onboarding, without resetting your data. (#115)
- **Bottom dock slides in again.** The menu bar now slides up when it appears — app start, after onboarding, and returning from a detail screen — and slides away when a screen hides it, instead of popping in place.
- **Dock bubble glide is back.** The bubble pops up on touch and glides while you drag across the dock, instead of waiting for a press-and-hold; Settings → Appearance → “Dock bubble on press” turns it off for the hold-only behavior. Tab commits still happen on release either way.
- **Tapping the current tab does nothing.** The dock no longer re-navigates to the tab you are already on, which popped that tab and pushed a fresh copy, resetting its scroll and state.
- **Cancelled updates stay available.** Starting the system installer no longer marks that version as skipped, so a blocked or cancelled install can be retried from Settings. (#145)
- **Alarms no longer crash with NFC off.** NFC foreground dispatch now runs only for an NFC captcha alarm, only while NFC is on, and with a valid pending intent. Math and other captcha alarms open normally with NFC disabled. (#128)
- **Smart wake can be turned off per alarm.** The wake-window slider now reaches zero, which means the alarm rings only at the set time instead of trying to wake you during light sleep beforehand. (#170)
- **Clock format is now your choice.** A new System / 12-hour / 24-hour preference (set right after the language choice in first-run setup, and in Settings) applies everywhere times are shown — alarm times, history, home, widgets, reminders — and to the alarm time picker itself, instead of the previous mix of locale-based rules. (#167)
- **Nightly runs the instrumented suites.** The nightly workflow now boots an emulator and actually runs the backup/restore and YAMNet smoke suites (previously only assembled in CI), and publishes an informational Kover coverage report (no gate).
- **Alarms ring more reliably.** The alarm receiver now holds the CPU awake until the ringing service is foreground and falls back to a tap-to-start notification if the system refuses the background start; the ringing sound requests audio focus and holds a wake lock while playing. Fixes alarms that never rang (or only vibrated) on stricter Android builds. (#171)
- **Russian localization.** App, core and feature strings now have Russian translations, including settings, analytics, onboarding, habits, alarms, widgets, notifications, domain-generated insights and PDF reports. Russian uses 24-hour time, locale-aware dates and decimal commas.
- **Korean onboarding.** Setup and permission flows are now available in Korean (first per-module localization contribution; the rest of the app stays in English for Korean-speaking users until followed-up modules land).
- **Language picker on first launch.** Onboarding now starts with a language choice (English, Русский, 한국어), and Settings keeps the same selector. The choice applies immediately and is stored by AppCompat.
- **Consistent copy.** Section headers and labels follow one sentence-case style, with unified session terminology and SpO2/REM naming instead of mixed English/Russian labels.
- **Home tab returns from Alarms.** The "Set an alarm" card switches tabs instead of stacking Alarms over Home, so tapping Home always returns to Home.

## Somn v0.2.3 — bugfix release

- **Live tracking shows its epochs again.** The tracking screen now observes the running session's epochs on its own ViewModel instead of relying on Home's instance, so the epoch count and live hypnogram update during tracking instead of staying at zero.
- **Upgrades open correctly.** Adds the missing database migration for the alarm-history table, so installs on the previous database version upgrade in place instead of failing to open.
- **Alarms survive clock changes.** Enabled alarms are recomputed after time, timezone, date, reboot, and app-update events, and re-armed on every app start — including after a backup restore.
- **Smart wake ends the night properly.** An early smart-alarm wake now finalizes, scores, and backs up the session like a manual stop, instead of leaving it incomplete. The smart-wake target also honors repeat days, so a weekday-only alarm is no longer watched on the wrong day.
- **Movement bursts reliably trigger smart wake.** Significant-motion samples are debounced to one awake epoch per window (previously hundreds of per-sample rows during shaking), and the smart-wake check also runs on the motion path, so sustained movement inside the window no longer misses the early wake because its regular epoch was skipped.
- **Still phones actually sleep — staging changes for everyone.** Movement is now measured against each device's own resting accelerometer baseline instead of a fixed 9.81 m/s², so a sensor rest-offset no longer classifies every epoch as awake (solid-orange hypnograms and spurious early wakes on affected phones). Because baseline-relative movement feeds sleep staging, hypnograms and scores for a given night may differ from previous versions — on affected devices they will now show the deep/light sleep that was previously masked as awake all night.
- **Bottom bar returns to tab roots.** Tapping a bottom-bar tab no longer restores its last inner page, which could make Home look dead after visiting a detail screen.
- **Based on DevonHope/somn.** The gravity-baseline movement detection, repeat-day-aware smart wake, alarm-ended session recovery, wake-lock length, alarm vibration tagging, and tab behavior follow the fork's fixes — thanks, DevonHope.
- **Sonar without the microphone falls back.** Starting sonar tracking with the mic permission denied switches to accelerometer tracking instead of recording silence and saving degenerate stillness nights.
- **Alarm history actually records.** Rang, snoozed, dismissed, confirmed-awake, and missed (wake-confirmation cap) events are now written to history.
- **The ringing screen is private.** Another app can no longer open the alarm screen when no alarm is ringing, and math captchas no longer ask for negative answers the number keyboard cannot type.
- **Backups tell the truth.** Local backup failures are reported and retried instead of shown as success; NAS sync retries incomplete clip/database uploads instead of completing green; a backup made without a recovery key is a restorable export again (it previously copied the device-encrypted file); and restore now cancels before touching your data if its safety copy cannot be saved.
- **Low breathing-rate alert works.** Estimates below 8 breaths/min are no longer discarded before the alert check, and the alert is rate-limited so a sustained low reading cannot re-post every second.
- **Audio events scale to a full night.** Snoring breaths separated by short quiet gaps now merge into one event per bout instead of one saved clip per breath, the recordings list pages instead of composing thousands of rows at once, and the timeline buckets markers instead of overdrawing them into a solid block.
- **Exports stay honest.** CSV numbers keep dot decimals in comma-decimal locales (previously corrupting columns), clip exports report clips that could not be written, and long rows in the doctor PDF report no longer overflow into the page footer.
- **Dead settings removed.** The "Auto Do Not Disturb" and "Battery Threshold" settings never persisted or did anything, so they are gone until they are implemented for real.
- **Widgets stop showing sample data.** Six home-screen widgets used fake preview data as their first layout; they now start from the live layout and update to your real numbers.
- **Reproducible builds stay reproducible.** The build-tools version is pinned to 36.0.0 so release APK padding matches F-Droid's build container even as CI runner images roll forward (build-tools 37 changed zipalign padding and broke F-Droid's copied-signature comparison).

## Somn v0.2.2 — portable NAS backup & Health Connect fixes

- **Weekly Rhythm files sleep under the wake day.** Sessions that cross midnight are now grouped by the morning they end (main sleep only), so an overnight session no longer shows as "no data" on the wake day or hides an earlier same-day session. Fixes #143.
- **NAS backup restores after reinstall.** The uploaded snapshot is now a plaintext database export encrypted with the recovery key, not the device-bound SQLCipher file, so it opens after a wipe, a reinstall, or on a new phone. The settings copy now says the same.
- **LiteRT 1.0.1.** The audio runtime no longer pulls `com.google.android.play:ai-delivery`, so the store build has no Play/GMS/Firebase artifacts. This replaces the previous LiteRT pin and its dependency exclude.
- **BODY_SENSORS removed.** Sleep tracking uses the raw accelerometer, which needs no runtime permission; onboarding no longer asks for Body Sensors, and the foreground service uses the microphone or special-use type.
- **Health Connect connects again.** The health module now declares `READ_STEPS` and `READ_EXERCISE`, the two permissions the client requests but the manifest was missing, so granting access no longer leaves the connection unusable.
- **Cycle settings stay out of non-cycle profiles.** The “Cycle & hormones” card is hidden for male and not-specified profiles, and it only appears when there is check-in content, so cycling and pregnant profiles no longer see an empty section. Fixes #116.
- **Backups report what actually happened.** Restoring now warns that it replaces all data and writes a snapshot of the current database first, and a backup that could not be written says why (missing folder, revoked grant, failed write) instead of a green “Backup successful!”.
- **The recovery key can be saved to a file.** The key shown after setup is the only way into encrypted backups, so it can now be written to a document you pick instead of existing only on screen.
- **Tracking stops cleanly from the notification.** Stop finalizes the session in the service, so the night is no longer left incomplete, and the app moves on to Morning Review. Start also ignores double taps.
- **Audio-less nights are labelled.** If the microphone permission is denied, the app says so before starting and the morning report notes that audio was unavailable instead of looking like a quiet night.
- **NAS settings keep what you type.** Fast typing in the host, username and path fields no longer drops characters, the values survive a force-stop, and Sync Now shows queued, running and complete states.
- **Menopause check-in saves visibly.** Save now confirms the write, then returns to Settings instead of appearing to do nothing.
- **Nightly cleanup fails loudly.** The rolling-release job no longer swallows a failed asset delete, so a broken cleanup cannot finish green with two assets.
- **Version metadata is cross-checked.** `versionCode` is now declared in `version.properties` next to `versionName`, and the build fails if the two disagree, so F-Droid can read the code from the same file the tag is validated against.
- **Nightly previews are signed and installable alongside stable.** The nightly build is now a non-debuggable `store` build with its own application ID (`dev.vic41148.somn.nightly`) and a dedicated nightly signing key, so it keeps separate data and Health Connect grants from stable Somn and never uses the release key. Testers on an older debug nightly (`dev.vic41148.somn`) must uninstall it before installing stable Somn.

## Somn v0.2.1 — F-Droid unblock & import fix

- **In-app updater fix.** Allow GitHub release asset CDN hosts and ignore store APKs in the standalone updater.
- **F-Droid scanner fix.** Release APKs no longer carry AGP's `Dependency metadata` signing block (`0x504b4453`), which F-Droid's `check apk` rejects. The block is disabled in `app/build.gradle.kts` through `dependenciesInfo`.
- **Idempotent Sleep as Android import.** Re-importing the same `sleep-export.csv` now skips sessions whose start and end timestamps already exist, and reports how many duplicates were skipped. Fixes #113.
- **Reproducible versioning.** `versionName` now lives in `version.properties` (with `versionCode` derived from it) instead of `git describe`, so source-tarball builds such as F-Droid's get the real version. The release workflow rejects a tag that disagrees with the file.

## Somn v0.2.0 — widgets & consistency

- **Widget suite.** Morning Briefing, Last Night, Weekly, Sleep Debt, Alarm, and Weekly Rhythm widgets, with score rings and picker previews.
- **Morning Briefing widget opens Somn on tap.** The whole widget is clickable now, including the no-data and error states.
- **One-tap tracking widget.** Start or stop tracking and refresh the glance without opening the app.
- **Consistency engine.** Streak tracking with grace nights and step-down, surfaced in a new streak ledger.
- **Gamification toggle.** Scores can be hidden, including in Analytics.
- **Home cards.** Rhythm, debt tip, wind-down, and alarm cards now show on Home.
- **Adaptive wind-down reminder.** The nudge follows the bedtime you actually revealed.
- **System / Light / Dark theme.** Persisted and applied app-wide.
- **Battery warning dismissal no longer snaps the Home layout.** The banner collapses with the same spring/fade motion as the other expandable cards, so the Session Type card slides up instead of jumping.
- **Sliding pill fix.** The thumb snaps to the nearest segment on release.
- **Release and toolchain hardening.** Jackson 2.22.4, Bouncy Castle 1.86, SQLCipher 4.17.0, Gradle 9.8.2, Kotlin 2.3.21, KSP 2.3.12, WorkManager 2.12.0, and refreshed Actions; all dependency and code-scanning alerts are clear.

## Somn v0.1.3 — brand refresh, crash export, pipeline hardening

- **Code-scanning triage.** Least-privilege tokens on all workflows, AppLockGate accepted-risk note, AlarmReceiver explicit-intent note; false-positive/accepted alerts dismissed with reasons. Scorecard meta-alerts clear on its next run.

- **STE-copy fallout fixed.** The copy pass capitalized two cycle-coaching notes; the case-sensitive test assertions still expected lowercase. Tests now match the shipped copy.

- **CI fixes.** JDK pin moved out of the repo `gradle.properties` into per-machine `~/.gradle` (the repo pin broke every GitHub-managed workflow), release attestations got their missing permission, Gitleaks got its token, and SDK-37-only deps are ignored by Dependabot until the bump. Scorecard runs on `main` only (it refuses other branches).

- **Batch 4: a11y, Maestro, MobSF, lint-zero.** Static a11y audit clean (all IconButtons labeled, dock carries Role.Tab semantics); alarm repeat days and pill selectors now expose full 48dp touch targets. Three Maestro smoke flows green on-device (`maestro/flows/`: tabs, alarm-create, settings-export). Full MobSF static scan triaged: score 51, one HIGH (CBC in third-party defpackage code — ours is AES/GCM throughout), exported-component warnings all required-by-platform, zero trackers, zero shipped CVEs. Release lint has zero findings left (dead resources/strings removed, stale-DB and phones-only findings suppressed with reasons, duplicate org.json alias merged).
- **Supply-chain hardening (Batch 2+3).** All GitHub Actions pinned to commit SHAs (Dependabot keeps them fresh), Dependency Review on PRs, OpenSSF Scorecard workflow, and Sigstore-adjacent GitHub attestations next to cosign on releases. SECURITY.md, CODE_OF_CONDUCT, CODEOWNERS, .editorconfig added; bug template now prompts for the on-device crash log. Lint is fully clean (removed dead colors.xml, widget strings extracted). APK size baseline captured in APP-SIZE-BASELINE.txt.
- **Pre-release pipeline, first slice.** CI now assembles the minified standalone release (the compileSdk 35/36 split proved debug-green means nothing), runs release lint alongside debug lint, and fails only on CVEs whose classes are actually in the shipped DEX (`scripts/verify-shipped-cve.sh` over the CycloneDX BOM — today's scan: 16 BOM entries, all build-time Netty/Bouncy Castle/HttpClient, zero in the APK). Debug builds gain StrictMode tripwires (main-thread IO, leaked SQLite/closables, penaltyLog only). Gitleaks history scan clean across 218 commits; MobSF static scan triaged (task-hijacking flag is a false positive at targetSdk 36, no hard-coded keys in real source).
- **History range pills are centered.** The Week/Month/3 mo/All chips were left-aligned with dead space on the right; they now sit centered with even gaps.
- **History and Alarms headers match the other tabs.** Both screens had their own `TopAppBar`, which painted a surface band across the top and double-applied the status-bar inset so they sat lower than Home/Habits/Settings. They now use the same plain headline row in content (bulk-select/delete/export and add/history actions kept), with zero inner insets like Settings.
- **Settings search.** A search field under the Settings title filters the ~20 sections by title and keywords (try "backup", "vibrate", or "QR"); sections that don't match leave the list, footers stay out of results, and a clear button resets. Query survives scrolling and rotation.
- **Bottom bar is a floating dock.** The stock tab bar is replaced by a pill dock: press or drag and a bubble carrying the tab icon pops out under the finger (morphing circle to squircle), release and it sinks back. Drag scrub-selects across tabs with haptics; taps, back navigation, and TalkBack keep working as before.
- **Dock keeps no dead band over content.** The press bubble used to sit in a reserved strip above the pill, which read as a black band slicing the card above it. The dock now floats over content with no slot reserve at all — the bubble overflows only while pressed, and tab screens end with clearance so nothing hides under the pill.
- **Settings entry no longer hitches the tab animation.** The 900-line screen is a `LazyColumn` so cold entry composes visible rows only, the 30-collector state burst is debounced, and `PackageManager` lookups moved off the main thread. Cold entry dropped from ~1300ms of hitches to ~800ms, warm from ~800ms to ~400ms.
- **Release-only crash on Settings entry.** Init-launched coroutines could resume before later-declared state finished constructing on cold entry (main thread busy verifying classes), NPEing under R8. State written from init is now declared first; retrace-verified on-device.

- **Encrypted backup paths rebuilt without ATTACH.** sqlcipher-android runs every statement on a pooled connection, so `ATTACH` never survives to the next call and the old export/migration/restore silently produced empty files. All three paths now copy schema plus rows in pages with no cross-statement state, verify without mutating the file version, and allow Room's own indices through the schema gate.
- **Plaintext migration steps its export.** `sqlcipher-android` does not execute a `SELECT sqlcipher_export` passed to `rawExecSQL`, so upgrades from pre-encryption installs produced an empty file and crashed on launch. Both export sites now step the query.
- **Licenses screen covers the YAMNet model.** The runtime-downloaded model is not a Gradle dependency, so it gets its own attribution line below the generated list.
- **YAMNet download names its license.** The opt-in consent dialog now says the model is open-source Apache-2.0, alongside the existing size, HTTPS, and checksum disclosure.
- **Instrumented backup tests match production.** The restore suite now runs against an encrypted live database, covers a valid-but-foreign schema (unknown tables and triggers are refused), and CI compiles the test APK so this rot cannot recur silently.
- **Updater signer check works back to API 26.** The authenticity gate used an API-28-only API unconditionally; it now falls back to the v1 signature path on older devices instead of crashing.
- **Opt-in app lock.** *Settings → About → Lock Somn on start* gates the UI behind biometrics or the device credential at cold start; tracking, alarms, and workers keep running by design.
- **Full wipe.** *Settings → Delete everything* clears all sessions, habits, tags, clips, and preferences; the app restarts as a fresh install. Privacy policy updated: clip deletion keeps event rows, local-only is not seizure-proof, crash logs stay on-device.
- **Crash reports without telemetry.** A redacted stack trace is written to app-private storage on crash; Settings → About copies the latest one for a bug report. Nothing ever leaves the device on its own.
- **Open source licenses screen.** Settings → About lists every bundled dependency and its license, generated at build time (FOSS AboutLibraries, no Play Services).
- **Charts have text alternatives.** Hypnogram and trend charts get a "View as table" toggle with real text rows; score and stat rings announce their values to screen readers.
- **Charts mirror in RTL locales.** The audio timeline, hypnogram, and trend chart flip their time axes (plus tap hit-testing and edge captions) when the layout direction is RTL; standard layouts already mirror for free.
- **Sensitive screens are screenshot-proof.** Session detail (sleep-talk clips) and backup settings (recovery key, passphrase) set `FLAG_SECURE`, which also blanks the app-switcher thumbnail.
- **Bystander audio notice.** Mic rationale now says the room is recorded, not just you; choosing continuous-mic sonar mode shows a one-time dialog asking that bed/bedroom sharers know recording is on.
- **Health Connect rationale screen.** A dedicated activity answers `ACTION_SHOW_PERMISSIONS_RATIONALE` for the pre-Android-14 Health Connect app path; the 14+ alias already existed.
- **Custom backup passphrases must be strong.** User-chosen recovery passphrases now need zxcvbn score 3+; the generated 160-bit key stays the recommended path.
- **Exports go through Storage Access Framework.** CSV and ZIP exports now write to a user-picked file instead of a cache copy passed to a share sheet; stale pre-SAF cache exports are deleted.
- **Release logs carry no paths.** `Log.e` sites that logged clip paths, NAS hosts, remote paths, or backup names now log the exception class only — release builds keep `Log.e`, so anything else would survive stripping.
- **Bounded ingestion everywhere.** One shared `BoundedInputStream` caps NAS listings (2 MB), CSV imports (8 MB), and backup-restore staging (256 MB, pre-checked via provider size); imports now insert atomically so a crash can no longer leave a half-imported history.
- **Release provenance.** Every GitHub release now ships a CycloneDX SBOM and a keyless Sigstore bundle over `SHA256SUMS.txt`; the README documents the verify commands. Release signing fixed to the standalone channel.
- **Version derives from the git tag.** `versionCode`/`versionName` come from `git describe` (v0.1.2 → 1002 / "0.1.2") so tags, builds, and the self-updater can never disagree.
- **Declare `ACCESS_LOCAL_NETWORK` early.** Inert at targetSdk 36; the runtime request lands in the NAS-setup flow with the targetSdk 37 bump, before Android 17 enforcement breaks WebDAV sync.
- **SQLCipher migrated to `sqlcipher-android` 4.10.0.** The old `android-database-sqlcipher` 4.5.x line is end-of-life and its natives are 4KB-aligned; the new artifact is 16KB-aligned on all ABIs (verified with `readelf` on the release APK). Package `net.sqlcipher.database` → `net.zetetic.database.sqlcipher`, `SupportFactory` → `SupportOpenHelperFactory`, native load via `System.loadLibrary` once.
- **Audio timeline + recordings rebuilt.** Timeline is now a labeled card (legend with counts, start/end times, loudness-scaled markers, tap-to-select with TalkBack summary) and clips play through one proper player: speech routing, play/pause/stop, progress, and a visible error when a file will not play. All kept clips (talk, snore, cough) are listed.
- **Backup integrity + sealed portable backups.** PBKDF2 iterations from backup headers are clamped, restores run `integrity_check` plus a table allowlist (no triggers/views), staging is size-capped, and passphrase backups now envelope a plaintext export so they restore on installs with a different key. Release builds strip `Log` calls.
- **Updater verifies what it installs.** Downloads now check the APK signature against the installed app (checksum alone is not authenticity), release-note hash fallback is gone, downloads stay on the GitHub host allowlist across redirects, and APKs are size-capped. Dead updater unit tests are wired back into CI.
- **At-rest encryption.** The Room DB is now SQLCipher-encrypted with a Keystore-wrapped random key (existing installs migrate their plaintext DB in place), sensitive prefs (NAS endpoint, QR value, backup URI, menopause answers) are sealed, and new sleep audio clips are AES-GCM sealed (legacy clips keep playing until retention prunes them).
- **Alarms survive reboot + no more plaintext backups in shared storage.** `BootReceiver` is now registered, so enabled alarms re-arm after a reboot. The mandatory pre-update backup stays in app-private storage only — the mirror to public Downloads is gone, so no plaintext backup lands in shared storage anymore.
- **UI standardization pass.** Settings toggles and radio rows have consistent gaps, icon buttons use real spacers instead of leading spaces, back navigation is an arrow everywhere, gutters and rhythm follow the 4/8/12/16/24 scale, and Battery Threshold uses the same slider as the other thresholds. History rings and the Trends chart replay their entrance animation on every range or metric switch.
- **History header rings match Home.** Same 72dp size and short labels, so the two ring strips read as one component.
- **Plain-language pass over all user-visible text and code comments.** Every string the user sees (onboarding, Home, alarm, analytics, habits, settings, wind-down, notifications) and every code comment now follows the same plain-language rules: active voice, no contractions, short common words. Copy only — no behavior or meaning changed.
- **Automated QA guardrails.** The alarm dial's AM/PM-toggle rebuild policy is now covered by unit tests (was only verified by hand on a device), the toggle-then-drag hand check itself is automated in `scripts/verify_alarm_dial.py` (one command, screenshots + pixel assertion), and CI now fails a source-touching commit that does not also update CHANGELOG.md.
- **Alarm dial hand no longer vanishes (fixed).** On the alarm time picker, toggling AM/PM and then dragging the hand could make the hand stop drawing (numbers stayed, time still moved) until the screen was reopened. The picker is now rebuilt with fresh state every time AM/PM flips while no finger is down, so the orphaned hand animation can't survive a toggle.
- **Health Connect steps & exercise (R6).** Prior-day step count and active minutes now feed the morning readiness verdict — a "Yesterday's activity" contributor (scored toward 10k steps / 45 active minutes) and a matching Outlook sentence. Degrades gracefully: with no Health Connect data the contributor is skipped, never fabricated as a quiet day.
- **Cycle depth (R5).** New menopause check-in (10-symptom questionnaire, stored on-device) for peri/menopause users, plus luteal-phase coaching in the daily Outlook and a luteal-window extra-minutes hint for the debt recovery plan. Phase refinement now also corrects the calendar estimate with overnight skin temperature when Health Connect has it.
- **Correlations & predictors (R4).** Settled-correlation insight sentences in the daily Outlook, per-tag shift flags, and expanded tag predictors.
- **In-app reports with on-device PDF (R3).** Weekly/monthly/year reports with Save PDF and Share PDF, generated entirely on-device.
- **Vitals dashboard & Rest Mode (R2).** Wearable-vitals dashboard, a Rest Mode that keeps sick nights from moving streaks/baselines, and per-category data purge.

## Somn v0.1.2 — smarter scoring, reliable alerts

**A quality release: smoother and more accurate sleep staging, the habit-tap crash fixed, the chronotype quiz corrected to the real rMEQ scale, and a batch of reliability hardening — including a race that could silently drop the morning deep-sleep alert.**

### What's new

- **Smoother, more accurate sleep staging.** Stage classification now runs through a rolling 3-epoch window in the live tracking path, so a stray misread epoch no longer flickers the whole night between Wake/Light/Deep/REM — and the final moments of a session are always counted (the held-back final epoch is recovered even if a session ends mid-stop).
- **Chronotype quiz corrected.** The morning/evening quiz now uses the real rMEQ scale (4-25). Previous releases used the 19-item Horne-Ostberg bands (16-86) on rMEQ scores, which made every morning band structurally unreachable and mislabeled genuine morning types as evening. Stored results are rescaled automatically on load.
- **Habit insights with confidence.** Correlation cards now show how confident a finding is (Low/Medium/High based on the number of nights) alongside the sample size — a strong-looking r computed from 7 nights is no longer presented as a settled result.
- **Seasonal analysis respects where you live.** A new hemisphere override for the circadian/seasonal insights, for users whose schedule deliberately breaks from their geographic latitude.

### What's fixed

- **Habit-tap crash (caffeine / alcohol / stress).** Tapping a habit row in Daily Log could crash the app — a Compose `FlowRow` runtime-signature mismatch between the app's runtime and what modules compiled against. The whole compose stack is now aligned on one BOM, with a CI guardrail that fails the build if the resolved foundation version ever drifts from what modules compile against again.
- **Alarm firing screen is reachable again.** The in-app full-screen firing experience only existed as a registered-but-never-navigated route. The app now navigates to it whenever the alarm service reports firing, including after snooze.
- **Per-alarm wake windows honored.** Each alarm's wake-confirmation window (10-45 minutes via the edit screen slider, 30 by default) now flows through the entire firing chain instead of falling back to the global default; the smart-fire and snooze re-arm paths respect it too. An NFC captcha option was added to the firing screen.
- **Onboarding refinements.** Life-stage options were pruned to the ones that actually affect your scoring, with an explicit "prefer not to say" choice; the recommended sleep-hours display is fixed.
- **Deep-sleep alert race.** The morning deep-sleep alert ("Brain Detox Interrupted") shared its notification id with the tracking service's foreground notification, so ending a session could delete the alert about half the time. It now uses its own id — the device test suite caught this one and now guards it (the same audit also moved the PPD and weekly-report notifications off ids owned by foreground services).
- **Back button no longer strands a live session.** Pressing back during tracking used to pop you back to Home with the recording still running and no way to stop it (the Home moon only starts sessions). Back is now locked while a session is active — the stop goes through Wake Up — and the Home moon returns you to the tracking screen if you ever land there mid-session.
- **Morning review shows the right night.** The review screen now renders the session it was opened for; a relaunch mid-flow could previously show a stale session from a previous night.
- **Tracking notification tap-through.** Tapping the ongoing "Sleep Tracking Active" notification now opens the tracking screen directly (previously it did nothing), so the Wake Up button is reachable from anywhere — even if you left the app mid-session.

### What else changed

- Onboarding, alarm, and notification paths hardened; a crash-path fix ensures an interrupted stop can't lose the newest epoch.
- 15-step release preflight, now scripted and versioned (`scripts/run-release-preflight.sh`): boots the emulator, seeds demo data, and runs the full device test suite end-to-end (FGS smoke, session e2e with morning alerts, wake-window e2e, habits forms, trends, vitals, alarms) — all 15 passed on this release.
- Docs refreshed (README, PRIVACY, CONTRIBUTING, Play description) to match the code; CI now fails if the advertised unit-test count drifts from the real suite total.
- Still privacy-first: on-device sleep tracking, no account, no cloud, no analytics, no ads, no Google Play Services in the release build.

### Verified

- Full 15/15 device preflight on the emulator (fresh seed -> UI verifies -> session e2e -> release build), including the morning-alert e2e that regresses the deep-sleep race.
- `assembleRelease` clean (R8 minification, zero missing-member warnings); compose-foundation alignment guardrail green.
- 193 unit tests, lint gate green.

### Install

Download `app-release-signed.apk` and open it on your device (Android 8.0 / API 26+). Allow "install unknown apps" when prompted.

### Checksum

The release pipeline computes the signed APK's SHA-256 automatically; it is attached to this release as `SHA256SUMS.txt` in the assets below.

### Links

- [README](https://github.com/Vic-41148/somn/blob/v0.1.2/README.md)
- [PRIVACY.md](https://github.com/Vic-41148/somn/blob/v0.1.2/PRIVACY.md)
- [Issues](https://github.com/Vic-41148/somn/issues)

**License:** GPL-3.0

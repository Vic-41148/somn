# F-Droid submission

The app is submitted to fdroiddata as a new app-inclusion merge request on branch
`Vic-41148/fdroiddata:dev.vic41148.somn`, superseding the closed
[!56893](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/56893). This directory
mirrors `metadata/dev.vic41148.somn.yml` so the build configuration is reviewable here
first.

## What gets built

F-Droid builds `assembleStoreRelease` from the tag commit. The `store` flavor:

- omits the self-updater and `REQUEST_INSTALL_PACKAGES`;
- has no Google Play Services, Firebase, ML Kit or analytics on the runtime classpath;
- ships the same universal APK as GitHub (`arm64-v8a` + `armeabi-v7a`), currently ~19 MB.

Once the app is accepted, the recipe's `Binaries:` and `AllowedAPKSigningKeys` mean
F-Droid verifies that its build reproduces the published APK byte-for-byte and
publishes it with the upstream signature. An F-Droid install can then update over a
GitHub-release install (and vice versa).

## Submitting

1. In the `dev.vic41148.somn` branch of the fork, copy only
   `fdroid/dev.vic41148.somn.yml` to `metadata/dev.vic41148.somn.yml`. Do not add
   `Summary`, `Description`, or a `metadata/dev.vic41148.somn/en-US/` directory:
   F-Droid reads the title, summary and full description from the upstream Fastlane
   metadata (`fastlane/metadata/android/en-US/`), and the MR template asks that
   upstream-provided text not be duplicated.
2. Run `fdroid readmeta`, `fdroid rewritemeta dev.vic41148.somn` (a no-op on the
   current file), and `fdroid lint dev.vic41148.somn`. (Checked locally with
   fdroidserver 2.4.5: lint reports nothing.)
3. Build and test it in the buildserver: `fdroid build dev.vic41148.somn --server`.
   The first build verifies Gradle 9.9.0 resolution and AGP's SDK download for
   `compileSdk 36`; both are known-good on the current buildserver.
4. Open a new MR with the repository's app-inclusion template. Do not reopen
   !56893. The recipe targets v0.2.2 with tag-based update checks and no `scanignore`
   (see below).

## Releasing a new version

The current submission targets v0.2.2 (versionCode 2002). Versioning comes from
`version.properties`, which keeps the version in a checked-in file rather than
`git describe`, so tarball and reproducible builds match.

v0.2.2 switched the recipe to tag-based update checks:

```yaml
AutoUpdateMode: Version
UpdateCheckMode: Tags ^v[0-9]+\.[0-9]+\.[0-9]+$
UpdateCheckData: version.properties|versionCode=(\d+)|.|versionName=(.+)
```

The `.` reuses `version.properties` as the source for `versionName`, so both values
come from that one file. `v0.2.1` had no literal `versionCode` there, so it stayed on
`None`; that is no longer the case.

For every later release:

1. Bump both lines in `version.properties` and add
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
2. Run `fdroid checkupdates dev.vic41148.somn` locally and confirm it finds the tag
   and the new `versionCode`.
3. Replace the single `Builds` entry with the new tag's `versionName`,
   `versionCode` and immutable commit SHA, and bump `CurrentVersion` /
   `CurrentVersionCode`. Keep only the latest version in the MR.

Before announcing a release:

- Upload `Somn-store-v<version>.apk` to the GitHub release. The recipe's
  `Binaries:` URL points there, and `.github/workflows/release.yml` currently
  uploads only the standalone APK.
- Keep `SHA256SUMS.txt` covering the standalone APK only, so the in-app updater's
  checksum verification is unaffected.

## Notes for reviewers

- v0.2.2 uses LiteRT 1.0.1, which has no
  `com.google.android.play:ai-delivery` dependency, so no `scanignore` is needed.
  `BODY_SENSORS` is also removed: sleep stages come from the accelerometer, which
  needs no permission. The store APK's DEX contains no Play/GMS/Firebase classes.
- `model/yamnet.tflite` is a source-tree test fixture (Apache-2.0); it is not
  packaged. If the binary scanner objects, `scandelete` it — the release build does
  not read it.
- Per-ABI splits are tracked in issue #91. If they land, F-Droid needs one build
  block per ABI with the higher version code on `arm64-v8a`; the universal APK
  remains valid in the meantime.

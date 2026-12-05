# F-Droid submission

The app is F-Droid-eligible but not submitted yet (issue #8). This directory holds
the recipe to copy into [fdroiddata](https://gitlab.com/fdroid/fdroiddata) so the
build configuration is reviewable here first.

## What gets built

F-Droid builds `assembleStoreRelease` from the tag commit. The `store` flavor:

- omits the self-updater and `REQUEST_INSTALL_PACKAGES`;
- has no Google Play Services, Firebase, ML Kit or analytics on the runtime classpath;
- ships the same universal APK as GitHub (`arm64-v8a` + `armeabi-v7a`), currently ~19 MB.

F-Droid signs the result with its own key, so an F-Droid install cannot update over a
GitHub-release install (and vice versa). That is expected and worth stating in the MR.

## Submitting

1. Fork `fdroiddata` and copy `fdroid/dev.vic41148.somn.yml` to
   `metadata/dev.vic41148.somn.yml`.
2. Run `fdroid readmeta`, `fdroid rewritemeta dev.vic41148.somn`, and
   `fdroid lint dev.vic41148.somn`. (Checked locally with fdroidserver 2.4.5:
   lint reports nothing, and `rewritemeta` only strips these comments.)
3. Build and test it in the buildserver: `fdroid build dev.vic41148.somn --server`.
   The first build verifies Gradle 9.8.2 resolution and AGP's SDK download for
   `compileSdk 36`; both are known-good on the current buildserver.
4. Open a merge request against `fdroiddata`. Mention in the MR: no GMS/analytics,
   the self-updater is excluded from this flavor, and the YAMNet model is an
   **opt-in, checksum-pinned** download (the APK does not bundle it).

## Releasing a new version

The current submission targets v0.2.1 (versionCode 2001), the first release whose
version comes from `version.properties`. Keeping the version in a checked-in file
rather than `git describe` is what makes tarball and reproducible builds match.

v0.2.1 stays on `AutoUpdateMode: None` / `UpdateCheckMode: None`: its `versionCode`
was computed in `app/build.gradle.kts`, not written as a literal that
`fdroid checkupdates` could read out of `version.properties`.

### v0.2.2 and later

1. `version.properties` now declares both `versionName` and `versionCode`, and
   `app/build.gradle.kts` fails the build if they disagree.
2. Add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`. `2001.txt`
   was missing for v0.2.1; v0.2.2 starts with `2002.txt`.
3. Switch the fdroiddata recipe to auto update:

   ```yaml
   AutoUpdateMode: Version
   UpdateCheckMode: Tags ^v[0-9]+\.[0-9]+\.[0-9]+$
   UpdateCheckData: version.properties|versionCode=(\d+)|.|versionName=(.+)
   ```

   The `.` reuses `version.properties` as the source for `versionName`, so both
   values come from that one file.
4. Run `fdroid checkupdates dev.vic41148.somn` locally and confirm it finds the tag
   and the new `versionCode` before opening the MR.

After tagging, add a new `Builds` entry and bump `CurrentVersion` /
`CurrentVersionCode`:

- `versionName` → the tag without `v` (for example `0.2.2`);
- `versionCode` → the literal from `version.properties`.

Keep `commit:` on the immutable tag commit SHA.

## Notes for reviewers

- `scanignore` on `core/audio/build.gradle.kts` is for the SUSS "Google Play Core"
  signature match on LiteRT. At v0.2.2 the store runtime classpath resolves
  `com.google.ai.edge.litert:litert:1.0.1` as its only LiteRT artifact and contains
  no `com.google.android.play`, `play-services`, `firebase`, `crashlytics`, `sentry`
  or `mlkit` artifacts; 1.0.1 has no `ai-delivery` transitive.
- `model/yamnet.tflite` is a source-tree test fixture (Apache-2.0); it is not
  packaged. If the binary scanner objects, `scandelete` it — the release build does
  not read it.
- Per-ABI splits are tracked in issue #91. If they land, F-Droid needs one build
  block per ABI with the higher version code on `arm64-v8a`; the universal APK
  remains valid in the meantime.

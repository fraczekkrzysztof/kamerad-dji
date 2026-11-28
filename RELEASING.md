# Releasing Kamerad DJI

Checklist for a signed release of the DJI-only fork. The repository's release branch is `main`;
there is no `master` branch.

## One-time setup

- JDK 17 and Android SDK platform 34.
- The signing key lives outside the repository:
  - keystore: `~/.android/kamerad-dji-release.jks`
  - credentials: `~/.gradle/gradle.properties` (`kamerad.storeFile`, `kamerad.storePassword`,
    `kamerad.keyAlias`, `kamerad.keyPassword`)
- Back up both files. Without the same key you cannot publish an update for an installed app.
- Certificate fingerprint for verification:

  ```
  SHA-256: 02:1F:C1:A5:F4:47:BE:54:3C:85:7C:CC:2A:41:02:6F:2F:FF:8A:E4:C7:7F:41:93:D4:0D:44:27:6C:B0:68:8B
  ```

## How updates reach the Karoo

```text
app/build.gradle.kts  versionCode
        ↓ build
APK  versionName (versionCode)
        ↓ upload
GitHub Release vX.Y.Z  →  asset kamerad.apk
        ↑
distribution/manifest.json  latestVersionCode / latestVersion / latestApkUrl
        ↑
AndroidManifest.xml  MANIFEST_URL
        ↓
Karoo compares latestVersionCode with the installed versionCode
```

- `MANIFEST_URL` points to
  `https://raw.githubusercontent.com/fraczekkrzysztof/kamerad-dji/main/distribution/manifest.json`.
  The manifest must be on `main`; a manifest only on a feature branch is not used by the Karoo.
- The manifest's `packageName` must be `com.fraczekkrzysztof.kamerad`.
- `latestApkUrl` must point to a GitHub release asset named exactly `kamerad.apk`.
- The Karoo only offers an update when the manifest's `latestVersionCode` is greater than the
  installed app's `versionCode`.

## Versioning

- `versionName` is the human version: `1.0.0`, `1.0.1`, `1.1.0`, `2.0.0`.
- `versionCode` is the integer Android compares. It must increase with every published build and
  must never decrease or be reused.
- Starting scheme for this fork:

  | Change | Example |
  |---|---|
  | First release | `1.0.0` / `1` |
  | Bug fix | `1.0.1` / `2` |
  | New feature | `1.1.0` / `3` |
  | Breaking change | `2.0.0` / `4` |

- Change both `app/build.gradle.kts` and `distribution/manifest.json` in the same commit.

## Release steps

1. Start from a clean `main`:

   ```bash
   git checkout main
   git pull --ff-only
   git status
   ```

2. Update the version:
   - `app/build.gradle.kts`: `versionCode`, `versionName`
   - `distribution/manifest.json`: `latestVersionCode`, `latestVersion`, `releaseNotes`
   - `CHANGELOG.md`

3. Build and test:

   ```bash
   ./gradlew clean lintDebug testDebugUnitTest assembleRelease
   ```

4. Verify the APK:

   ```bash
   "$HOME/Library/Android/sdk/build-tools/36.1.0/aapt" dump badging \
     app/build/outputs/apk/release/app-release.apk | head -1
   "$HOME/Library/Android/sdk/build-tools/37.0.0/apksigner" verify --print-certs \
     app/build/outputs/apk/release/app-release.apk
   ```

   Check the package name, `versionName`, `versionCode` and the certificate fingerprint.

5. Stage the APK for upload:

   ```bash
   cp app/build/outputs/apk/release/app-release.apk distribution/kamerad.apk
   ```

   `distribution/*.apk` is ignored by git; the file is only for upload.

6. Commit and push `main`:

   ```bash
   git add -A
   git commit -m "release: 1.0.1"
   git push origin main
   ```

7. Create and push the tag:

   ```bash
   git tag -a v1.0.1 -m "Kamerad DJI 1.0.1 (versionCode 2)"
   git push origin v1.0.1
   ```

8. Create the GitHub release:
   - **Web:** GitHub → Releases → **Draft a new release** → choose the tag → title and notes →
     upload `distribution/kamerad.apk` as **`kamerad.apk`** → **Publish release**.
   - **CLI (if `gh` is installed):**

     ```bash
     gh release create v1.0.1 distribution/kamerad.apk#kamerad.apk \
       --title "Kamerad DJI 1.0.1" --notes-file CHANGELOG.md
     ```

   The asset must be named `kamerad.apk` because `latestApkUrl` uses
   `releases/latest/download/kamerad.apk`.

9. Verify the update channel:

   ```bash
   curl -s https://raw.githubusercontent.com/fraczekkrzysztof/kamerad-dji/main/distribution/manifest.json
   curl -sI https://github.com/fraczekkrzysztof/kamerad-dji/releases/latest/download/kamerad.apk
   ```

   The manifest must show the new `latestVersion` / `latestVersionCode`, and the APK URL must return
   `200`.

10. Install and test on the Karoo:

    ```bash
    ./scripts/install-karoo.sh
    ```

    For a normal update of the same application id, `adb install -r distribution/kamerad.apk` keeps
    the pairing and settings. Test recording, QS/mode, sleep and reconnect.

## First install vs update

- The first install of this fork has a new application id. Uninstall the old
  `at.tellioglu.kamerad` app first; its settings and camera pairing do not carry over.
- Because both packages use the Karoo extension id `kamerad`, the old app must not stay installed.
  If the Karoo still tries to bind the old package (`Extensions: connecting to at.tellioglu.kamerad`),
  reboot the Karoo once.
- For later updates of `com.fraczekkrzysztof.kamerad`, do **not** uninstall; use `adb install -r`.
- The extension info page reads the manifest. If it shows an old version or old release notes, check
  that `main` is pushed; the Karoo may need a reboot to refresh its cached manifest. The `RETRY`
  button on the info page is normal for sideloaded apps; the extension list shows `OPEN`.

## Do not

- Do not commit the keystore or passwords.
- Do not lower or reuse a `versionCode`.
- Do not move a tag after a release has been published; publish a new version instead.
- Do not rename the release asset away from `kamerad.apk`.
- Do not change the application id without treating it as a new app (new install, re-pair).
- Do not merge upstream Kamerad without reading `docs/FINDINGS.md` and testing on DJI hardware.

## Quick checklist

- [ ] `versionName` / `versionCode` bumped
- [ ] `distribution/manifest.json` updated
- [ ] `CHANGELOG.md` updated
- [ ] `lintDebug`, tests and `assembleRelease` green
- [ ] APK package, version and signature verified
- [ ] `distribution/kamerad.apk` updated
- [ ] `main` pushed
- [ ] tag created and pushed
- [ ] GitHub release published with `kamerad.apk`
- [ ] manifest and APK URLs return 200
- [ ] installed and tested on the Karoo

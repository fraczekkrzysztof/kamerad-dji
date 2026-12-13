# Developing Kamerad DJI

## Fork and upstream

This repository is a **DJI-only fork of [Kamerad](https://github.com/ho-tell/kamerad)** by Horst
Tellioglu. It is based on upstream commit `12ca142` ("Update to 1.2.28") and keeps the upstream MIT
licence and copyright notice.

- Upstream still supports GoPro. All GoPro code, tests and documentation were removed here.
- Upstream `1.2.27` and `1.2.28` add GoPro-only features (preset restore). They are irrelevant to
  this fork, and future upstream merges will conflict. Resolve them by keeping the DJI-only design;
  never merge upstream code without testing on DJI hardware.
- The fork has its own application id, `com.fraczekkrzysztof.kamerad`, and its own signing key. It is
  a separate install from upstream Kamerad and from the earlier `at.tellioglu.kamerad` build. Because
  both use the Karoo extension id `kamerad`, uninstall the other copy before installing this one.
  A new install starts with empty preferences, so pair the camera again.
- Versioning starts at `1.0.0` / `versionCode 1`. See [Versioning](#versioning).

## Build

`karoo-ext` is bundled in `libs/maven` (see [../libs/README.md](../libs/README.md)), so no GitHub
credentials are needed. You need JDK 17 and the Android SDK (platform 34).

```
./gradlew testDebugUnitTest assembleDebug   # tests and APK
./gradlew installDebug                      # build and install on the connected Karoo
```

If several devices are connected, pick the Karoo with `ANDROID_SERIAL=<serial> ./gradlew installDebug`.

### Replacing the old app on the Karoo

The fork's application id is new, so Android does not replace the old `at.tellioglu.kamerad` install.
Remove it first, otherwise two apps claim the same Karoo extension id. With the Karoo connected:

```bash
./scripts/install-karoo.sh
```

The script asks before uninstalling the old app, installs `distribution/kamerad.apk` and opens the
app. The equivalent manual commands are:

```bash
adb uninstall at.tellioglu.kamerad
adb install distribution/kamerad.apk
adb shell am start -n com.fraczekkrzysztof.kamerad/.MainActivity
```

Pair the camera again afterwards: a new application id starts with empty preferences.

The unit tests cover the DJI frame builder/parser and the `1D/02` status mapping. They do not need a
camera. Changes to BLE, sleep/wake or the quick-switch timing still need a test on a Karoo with an
Osmo Action.

## Code layout

- `app/src/main/kotlin/com/fraczekkrzysztof/kamerad/camera/`: the camera facade and shared pieces —
  `CameraController` (camera and Karoo Bluetooth leases, connection loop, linger, state, notices,
  preferences), the
  `CameraSession` interface, `CameraBle` (GATT client and DJI camera scan), `CameraState`,
  `ConnectionBackoff` and `EventLog`
- `app/src/main/kotlin/com/fraczekkrzysztof/kamerad/dji/`: DJI protocol and session (R SDK frames, CRCs,
  commands, status)
- `app/src/main/kotlin/com/fraczekkrzysztof/kamerad/extension/`: the Karoo extension, i.e. the four tiles
  (Record, Battery, Power, Mode) and the button action
- `app/src/main/kotlin/com/fraczekkrzysztof/kamerad/screens/`: the small app screen (pairing, status, Help,
  About, event log)

Preferences live in the `kamerad` file. A new application id starts with an empty preferences file,
so the camera must be paired again after switching from the old build.

## DJI camera support

Before changing the DJI code read, in this order:

1. [PROTOCOL.md](PROTOCOL.md) — wire format, commands, status offsets
2. [FINDINGS.md](FINDINGS.md) — verified findings and the list of things that were tried and do not
   work (wake advertising, DUML control, `1D/04` for custom modes, tight QS loops). Do not "fix"
   those again without new evidence from the camera.

## Versioning

Android uses two version values, and both must be changed together:

- `versionName` — the human-readable version, e.g. `1.0.0`.
- `versionCode` — an integer the system compares. It must increase with every published build; never
  decrease it or reuse a number. The Karoo only offers an update when the manifest's
  `latestVersionCode` is greater than the installed app's `versionCode`.

The fork starts at `1.0.0` / `versionCode 1`. This is a new application id, so its version code
sequence is independent of upstream. Suggested scheme:

| Change | Example |
|---|---|
| Bug fix, no new behaviour | `1.0.1` / `2` |
| New feature, compatible settings and extension ids | `1.1.0` / `3` |
| Breaking change (application id, extension id, data format) | `2.0.0` / `4` |

Change `versionName` / `versionCode` in `app/build.gradle.kts` and `latestVersion` /
`latestVersionCode` in `distribution/manifest.json` in the same commit. Also update `releaseNotes`
in the manifest and `CHANGELOG.md`.

## Publishing a release

The full signed-release checklist is in [../RELEASING.md](../RELEASING.md). Short version:

The Karoo finds updates through the manifest that `AndroidManifest.xml` points to
(`io.hammerhead.karooext.MANIFEST_URL`). The manifest is `distribution/manifest.json`.

1. Raise `versionCode` / `versionName` in `app/build.gradle.kts` and `latestVersionCode` /
   `latestVersion` / `releaseNotes` in `distribution/manifest.json`; add the release to `CHANGELOG.md`.
2. Build with `./gradlew clean assembleRelease`. Always use `clean`: Kotlin can keep an old compiled
   copy of the version text.
   The release is signed with a key configured outside the repository, in `~/.gradle/gradle.properties`:
   `kamerad.storeFile`, `kamerad.storePassword`, `kamerad.keyAlias`, `kamerad.keyPassword`.
   Debug builds use the same key when it is set, so debug builds and releases can replace each other
   on the Karoo. Back up the keystore and `~/.gradle/gradle.properties`: without them you cannot
   publish an update to an installed app.
3. Copy the signed APK to `distribution/kamerad.apk` (ignored by git), then upload it first and
   `distribution/manifest.json` second. For a GitHub release, the asset must be named
   `kamerad.apk` so the `latestApkUrl` keeps working.

The fork's manifest and `MANIFEST_URL` currently point to this repository's `main` branch and
GitHub Releases. Change both together if the branch name, release asset name or hosting changes.
Publishing under a different signing key also prevents updates over an existing upstream install.

## Logo

`logo/` contains the icon sources and PNG exports:

- `logo/kamerad-logo.svg` — full icon, used for the PNG exports and the website.
- `logo/kamerad-icon-foreground.svg` — adaptive-icon foreground, kept inside the safe zone.
- `logo/Kamerad.icon` — Icon Composer source, with the same layers and colours.
- `logo/render-icons.sh` — regenerates `logo/kamerad-logo-*.png` and the legacy
  `app/src/main/res/mipmap-*/ic_launcher*.png` from the SVG with macOS `qlmanage` and `sips`.

The Android icon set is:

- `mipmap-anydpi-v26/ic_launcher.xml` — adaptive icon for Android 8+, using the navy background,
  the vector foreground and a monochrome glyph for themed icons.
- `drawable/ic_launcher_foreground.xml` — adaptive foreground.
- `drawable/ic_launcher_monochrome.xml` — single-colour glyph for Android 13 themed icons.
- `mipmap-*/ic_launcher.png` — legacy icons for Android 6–7.
- `drawable/ic_kamerad.xml` — the icon shown in the Karoo extension list and in ride alerts.

After editing an SVG, run `./logo/render-icons.sh` and keep `ic_kamerad.xml` /
`ic_launcher_foreground.xml` in sync. The `docs/images` screenshots show the old icon and still need
to be retaken on the Karoo.

## Website

`site/index.html` is the website source. The deployed directory also needs:

- `images/` — copy `docs/images/` (the HTML expects `images/tiles-*.png`),
- `manifest` — copy `distribution/manifest.json`,
- `kamerad.apk` — the signed release APK,
- `logo.svg` and `kamerad.png` — already in `site/`.

The page reads the version from `manifest`, so upload the APK first and the manifest last.

## Documentation

| File | Purpose |
|---|---|
| `README.md` | product overview, install, setup, tiles |
| `SUPPORT.md` | detailed user guide, battery use, limitations, troubleshooting |
| `docs/PROTOCOL.md` | wire-level DJI R SDK reference |
| `docs/FINDINGS.md` | evidence, do-not-retry list, wake experiment, open questions |
| `CHANGELOG.md` | release history and version notes |
| `RELEASING.md` | signed-release checklist, tags and GitHub releases |
| `THIRD-PARTY-NOTICES.md` | licences and trademark notices |

Keep the distinction between verified on hardware, derived from the source, and hypothesis. Replace
a "do not retry" item only with new evidence from the camera.

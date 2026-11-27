# Developing Kamerad

## Fork and upstream

This repository is a **DJI-only fork of [Kamerad](https://github.com/ho-tell/kamerad)** by Horst
Tellioglu. It is based on upstream commit `12ca142` ("Update to 1.2.28") and keeps the upstream MIT
licence and copyright notice.

- Upstream still supports GoPro. All GoPro code, tests and documentation were removed here.
- Upstream `1.2.27` and `1.2.28` add GoPro-only features (preset restore). They are irrelevant to
  this fork, and future upstream merges will conflict. Resolve them by keeping the DJI-only design;
  never merge upstream code without testing on DJI hardware.
- The application id is still `at.tellioglu.kamerad`, so this fork replaces an upstream install
  instead of appearing beside it. Keep the version code above upstream's if both are published to
  the same Karoo.

## Build

`karoo-ext` is bundled in `libs/maven` (see [../libs/README.md](../libs/README.md)), so no GitHub
credentials are needed. You need JDK 17 and the Android SDK (platform 34).

```
./gradlew testDebugUnitTest assembleDebug   # tests and APK
./gradlew installDebug                      # build and install on the connected Karoo
```

If several devices are connected, pick the Karoo with `ANDROID_SERIAL=<serial> ./gradlew installDebug`.

The unit tests cover the DJI frame builder/parser and the `1D/02` status mapping. They do not need a
camera. Changes to BLE, sleep/wake or the quick-switch timing still need a test on a Karoo with an
Osmo Action.

## Code layout

- `app/src/main/kotlin/at/tellioglu/kamerad/camera/`: the camera facade and shared pieces —
  `CameraController` (leases, connection loop, linger, state, notices, preferences), the
  `CameraSession` interface, `CameraBle` (GATT client and DJI camera scan), `CameraState`,
  `ConnectionBackoff` and `EventLog`
- `app/src/main/kotlin/at/tellioglu/kamerad/dji/`: DJI protocol and session (R SDK frames, CRCs,
  commands, status)
- `app/src/main/kotlin/at/tellioglu/kamerad/extension/`: the Karoo extension, i.e. the four tiles
  (Record, Battery, Power, Mode) and the button action
- `app/src/main/kotlin/at/tellioglu/kamerad/screens/`: the small app screen (pairing, status, Help,
  About, event log)

Preferences live in the `kamerad` file. A DJI pairing from an older build is migrated once from the
legacy `gopro` file; a pairing created for another camera brand is not adopted.

## DJI camera support

Before changing the DJI code read, in this order:

1. [PROTOCOL.md](PROTOCOL.md) — wire format, commands, status offsets
2. [FINDINGS.md](FINDINGS.md) — verified findings and the list of things that were tried and do not
   work (wake advertising, DUML control, `1D/04` for custom modes, tight QS loops). Do not "fix"
   those again without new evidence from the camera.

## Publishing a release

The Karoo finds updates through the manifest that `AndroidManifest.xml` points to
(`io.hammerhead.karooext.MANIFEST_URL`). The manifest is `distribution/manifest.json`.

1. Raise `versionCode` / `versionName` in `app/build.gradle.kts` and `latestVersionCode` /
   `latestVersion` / `releaseNotes` in `distribution/manifest.json`.
2. Build with `./gradlew clean assembleRelease`. Always use `clean`: Kotlin can keep an old compiled
   copy of the version text.
   The release is signed with a key configured outside the repository, in `~/.gradle/gradle.properties`:
   `kamerad.storeFile`, `kamerad.storePassword`, `kamerad.keyAlias`, `kamerad.keyPassword`.
   Debug builds use the same key when it is set, so debug builds and releases can replace each other
   on the Karoo.
3. Upload the APK first, then `distribution/manifest.json`, to the web server that the manifest URL
   points to. For a GitHub release, name the APK `kamerad.apk` so the `latestApkUrl` in the manifest
   keeps working.

The fork's manifest and `MANIFEST_URL` currently point to this repository's `dji-support` branch and
GitHub Releases. Change both together if the branch name, release asset name or hosting changes.
Publishing under a different signing key also prevents updates over an existing upstream install.

## Logo

`logo/` contains the Icon Composer source (`Kamerad.icon`), PNG exports and an SVG version.
Re-export a PNG after editing:

```
"/Applications/Icon Composer.app/Contents/Executables/ictool" logo/Kamerad.icon --export-image --output-file logo/kamerad-logo-1024.png --platform iOS --rendition Default --width 1024 --height 1024 --scale 1
```

The launcher icon (`app/src/main/res/mipmap-*/ic_launcher.png`) is a generic action-camera drawing;
it contains no GoPro branding. If it is changed, update the PNGs in all five densities and the
`docs/images` screenshots that show it.

## Documentation

| File | Purpose |
|---|---|
| `README.md` | product overview, install, setup, tiles |
| `SUPPORT.md` | detailed user guide, battery use, limitations, troubleshooting |
| `docs/PROTOCOL.md` | wire-level DJI R SDK reference |
| `docs/FINDINGS.md` | evidence, do-not-retry list, wake experiment, open questions |
| `THIRD-PARTY-NOTICES.md` | licences and trademark notices |

Keep the distinction between verified on hardware, derived from the source, and hypothesis. Replace
a "do not retry" item only with new evidence from the camera.

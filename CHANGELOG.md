# Changelog

All notable changes to this DJI-only fork. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.1] - 2026-12-13

### Fixed

- The app now holds its own Karoo Bluetooth lease while its screen is open. Karoo 3's
  `io.hammerhead.sensorservice` switches Bluetooth off when no app holds a lease, which left the
  app unable to find or connect to the camera unless a Kamerad tile was on a data page.
- A failed scan no longer leaves "Bluetooth is off" on screen once the radio comes on; the scan waits
  up to 5 s for Bluetooth before searching.

## [1.0.0] - 2026-11-27

First release of the DJI-only fork.

### Added

- DJI Osmo Action support: pairing, record start/stop, sleep, battery and recording status.
- Camera Mode tile that cycles the camera's own quick-switch modes, with queued taps and about 1 s
  pacing; the mode and its settings are read from `1D/02` and `1D/06`.
- Connection policy: direct/background connect attempts, backoff (5/15/30/60 s), two-minute linger
  after the last consumer, 30 s when the camera is unreachable.
- Battery optimisation: pause the status stream when no tile is visible or the display is off, and
  a 10 s status-silence watchdog for a camera that powers itself off.
- New fork icon (navy background, cyan signal, red lens ring) and adaptive icon for Android 8+.

### Changed

- The application id is now `com.fraczekkrzysztof.kamerad`; this is a separate install from upstream
  Kamerad and starts with empty settings, so pair the camera again.
- The app and Karoo extension are shown as **Kamerad DJI**.
- Documentation is now DJI-only: `SUPPORT.md`, `docs/PROTOCOL.md`, `docs/FINDINGS.md`.
- Versioning starts at `1.0.0` / `versionCode 1`.

### Removed

- GoPro support: protocol/session code, BLE scan and bonding, GoPro tests and documentation.
- GoPro-specific preset restore, model memory and "probably empty battery" guess.

### Known limitations

- Waking a sleeping camera from the app is unresolved. Switch it on with its own button; Kamerad DJI
  reconnects automatically.
- Custom mode names and lens/FOV are not available on an Osmo Action 4.
- Tested on a Karoo 3 with an Osmo Action 4; other Osmo Action models are untested.

[1.0.0]: https://github.com/fraczekkrzysztof/kamerad-dji/releases/tag/v1.0.0

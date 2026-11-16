# DJI Osmo Action support in Kamerad

Summary of the DJI support work in **Kamerad**, a Hammerhead Karoo 3 extension that controls action cameras from ride data fields. Tested on a **DJI Osmo Action 4**; GoPro support is unchanged.

Documentation:

- [docs/DJI_PROTOCOL.md](docs/DJI_PROTOCOL.md) — wire-level reference: frames, CRCs, commands, status
  offsets, with the full list of sources (DJI demo repo files, AOSP, issue reports)
- [DJI_KNOWN_ISSUES.md](DJI_KNOWN_ISSUES.md) — verified findings, what not to retry, open questions
- this file — features, code map, build and limitations

Protocol facts below come from DJI's [Osmo-GPS-Controller-Demo](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo)
and were verified on an Action 4; each statement is sourced in the two documents above.

## Features

| Feature | How |
|---|---|
| Pair and connect | Scan for the camera (`0xFFF0` service or an Action/Osmo/DJI name), no Android bonding — pairing happens in the GATT session |
| Record start/stop and photo | Shutter key report (`00/11`, key `0x01`): photo in photo mode, record otherwise |
| Sleep | Camera power mode `00/1A` with `0x03` |
| Wake | Camera's own button; app wake is unresolved — see the wake experiment in [DJI_KNOWN_ISSUES.md](DJI_KNOWN_ISSUES.md#wake-experiment-2026-11-16) |
| Battery, mode, recording state | Status push `1D/02` |
| Mode switch | QS key report (`00/11`, key `0x02`), which cycles the camera's own quick-switch modes (C1–C5); presses are queued and paced inside the camera's carousel window, the tiles keep their view stable during the series so rapid taps are not lost, an in-ride alert briefly shows the new mode, and the Mode tile flashes when the series ends |
| Mode settings | Composed from `1D/02`, e.g. `4K60/RS+`, shown with the mode |
| Ride fields | Camera Record, Camera Battery, Camera On/Off, Camera Mode |
| App controls | Record, power, mode, idle switch-off |

## Battery use

Measured on a Karoo 3 with an Osmo Action 4, four tiles (Record, Battery, Power, Mode), display on,
camera in Video mode, not recording. The operation counts come from the extension's event log.
`batterystats` does not attribute BLE radio energy to the app, so the BLE operation counts are the
comparison; the mAh figures only cover the app's CPU.

| Scenario | Before | After |
|---|---|---|
| Connected, display on, 20 min | 1807 status frames, 0 writes, 0 reconnects, CPU 31.9 s, 0.094 mAh | 1816 status frames, 0 writes, 0 reconnects, CPU 11.5 s, 0.033 mAh |
| Connected, display off, 5 min | 455 status frames | 0 (paused; 43 frames while the pause command was in flight) |
| Camera off / link lost, 10 min | 25 connection attempts (150/h), CPU 12.9 s | 13 (78/h), CPU 0.9 s |
| Camera asleep with link, 10 min | 1193 link polls, 0 BLE traffic, CPU 12.8 s | 0 polls, 0 BLE traffic, CPU 0.24 s |
| Ride ended (2 min linger) | 128 status frames | 3 |

What Kamerad does:

- Pauses the status stream (`1D/05` with `push_mode = 0`) when no tile or app is visible, or when the
  display is off. It resumes with `push_mode = 3`; the camera answers with the current status at
  once. It never sends anything after `00/1A` sleep.
- Backs off failed connection attempts: 5, 15, 30, then 60 s. While a tile is visible the wait is
  capped at 30 s, so a camera switched on with its own button is picked up quickly. A tap, a tile
  appearing, or the display coming on retries immediately.
- Waits for the link to drop instead of polling it every 500 ms.
- Lets go of a connected camera two minutes after the last consumer; 30 s when the camera cannot be
  reached.
- Ticks only the recording tile, and only while recording. Battery, power and mode tiles update on
  camera state changes alone.
- Leaves the status frequency alone: it is fixed at 2 Hz by the camera (observed ~1.5 Hz in
  practice), so it can only be paused or resumed.

Caveats:

- Camera battery percentage is dominated by the camera's own display and processing. Pausing the
  status stream did not produce a measurable percentage difference in 20 minutes; the BLE operation
  counts are the evidence.
- Karoo 3 keeps data-field views alive when switching pages. The two-minute linger therefore starts
  when the ride ends or the field is removed, not on a page switch.
- A camera that powers off on its own keeps the BLE link. Kamerad notices 10 s without status pushes
  and shows it as off (it sends nothing); switching the camera on again reconnects it.

## Protocol in one paragraph

DJI cameras do **not** take commands over DUML (`0x55`). Control uses the **DJI R SDK protocol** (`0xAA`), the same one the official Bluetooth remote uses: `AA | ver/len:2 | cmdType | enc | res:3 | seq:2 | crc16 | cmdSet | cmdId | payload | crc32`. CRC16 is reflected poly `0xA001` with init `0x3AA3`; CRC32 is reflected poly `0xEDB88320` with init `0x3AA3`, no final xor. Frames are written to `0xFFF5` (no response) and notifications arrive on `0xFFF4`. Reference: [dji-sdk/Osmo-GPS-Controller-Demo](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo).
Full field tables and verified examples: [docs/DJI_PROTOCOL.md](docs/DJI_PROTOCOL.md).

## Code map

- `app/src/main/kotlin/at/tellioglu/kamerad/camera/CameraController.kt` — facade for the tiles and app: connection loop, leases, linger, state, notices, preferences
- `app/src/main/kotlin/at/tellioglu/kamerad/camera/CameraSession.kt` — the session interface and the host a session reports status and actions to
- `app/src/main/kotlin/at/tellioglu/kamerad/camera/CameraBle.kt` — GATT client, MTU, notifications, camera scan (GoPro and DJI)
- `app/src/main/kotlin/at/tellioglu/kamerad/camera/CameraTypes.kt` — `CameraBrand`, `FoundCamera`, `PairedCamera`, `CameraState`
- `app/src/main/kotlin/at/tellioglu/kamerad/gopro/GoProSession.kt` — GoPro session: handshake, status, keep-alive, RSSI, shutter, sleep
- `app/src/main/kotlin/at/tellioglu/kamerad/dji/DjiSession.kt` — DJI session: R SDK handshake, status subscription, shutter, QS, sleep
- `app/src/main/kotlin/at/tellioglu/kamerad/dji/DjiRSdk.kt` — frame builder/parser, CRCs, command ids, status (`1D/02`) and mode info (`1D/06`) parsing
- `app/src/main/kotlin/at/tellioglu/kamerad/dji/RSdkLink.kt` — request/response matching by sequence number, handshake, incoming camera frames
- `app/src/main/kotlin/at/tellioglu/kamerad/extension/ModeDataType.kt` — "Camera Mode" ride field
- `app/src/test/kotlin/at/tellioglu/kamerad/dji/DjiRSdkTest.kt` — CRC and official-frame tests
- `app/src/test/kotlin/at/tellioglu/kamerad/dji/DjiStatusMappingTest.kt` — status-to-UI-state mapping tests

## Build, install, debug

```bash
./gradlew testDebugUnitTest assembleDebug   # tests and APK
./gradlew installDebug                      # install on the Karoo over ADB
```

The extension writes an event log to the Karoo at
`/sdcard/Android/data/at.tellioglu.kamerad/files/kamerad-events.txt`:

```bash
adb pull /sdcard/Android/data/at.tellioglu.kamerad/files/kamerad-events.txt
```

It records the whole session (handshake, battery, mode, key presses, sleep) and is the first place to look when something does not work.

## Limitations

- **Waking a sleeping camera from the phone is unresolved.** The old wake advertising never worked, and a link drop + reconnect does not wake it either (2026-11-16). The common explanation — the camera requires a public BLE own address — is a hypothesis from [issue #24](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/issues/24), not a confirmed cause. On the Karoo 3 (Android 12, `user` build) an app cannot choose the advertising own address, use directed/high-duty advertising, or obtain `BLUETOOTH_PRIVILEGED`; Android's minimum interval is 100 ms. Sleep from the app works; wake is done with the camera's own button, after which the app reconnects automatically. See the wake experiment in [DJI_KNOWN_ISSUES.md](DJI_KNOWN_ISSUES.md#wake-experiment-2026-11-16).
- **Custom mode names** ("Wide", "Zwolnione tempo") are not available on Osmo Action 4: the camera does not send `1D/06`, which carries the name. The app shows `C1`–`C5` plus settings instead; cameras that send `1D/06` show their names.
- Mode switching goes through the camera's quick-switch list, so the order is the one configured on the camera. While the camera's QS carousel is open, a switch only scrolls it.
- **The lens/FOV** (Wide, Ultra Wide, …) cannot be shown: the status field meant for it (`1D/02` offset 7) is reserved and stays `0x00` on an Action 4, also when modes are switched with QS.
- **A camera that switches itself off keeps the Bluetooth link.** The app therefore shows "Connected" until a command gets no answer. A liveness watchdog on missing status frames would fix the display, but it changes behaviour and is not part of the battery optimisation.

## Next steps

- Check mode names on Osmo Action 5 Pro / Osmo 360, which use the newer `1D/06` protocol.
- Snapshot key (`00/11`, key `0x03`) is implemented in the protocol layer but not wired to the UI, as it needs waking the camera.

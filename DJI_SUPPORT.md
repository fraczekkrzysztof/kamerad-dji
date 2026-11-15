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
| Wake | Camera's own button only — an app cannot send DJI's wake packet (see known issues) |
| Battery, mode, recording state | Status push `1D/02` |
| Mode switch | QS key report (`00/11`, key `0x02`), which cycles the camera's own quick-switch modes (C1–C5) |
| Mode settings | Composed from `1D/02`, e.g. `4K60/RS+`, shown with the mode |
| Ride fields | Camera Record, Camera Battery, Camera On/Off, Camera Mode |
| App controls | Record, power, mode, idle switch-off |

## Protocol in one paragraph

DJI cameras do **not** take commands over DUML (`0x55`). Control uses the **DJI R SDK protocol** (`0xAA`), the same one the official Bluetooth remote uses: `AA | ver/len:2 | cmdType | enc | res:3 | seq:2 | crc16 | cmdSet | cmdId | payload | crc32`. CRC16 is reflected poly `0xA001` with init `0x3AA3`; CRC32 is reflected poly `0xEDB88320` with init `0x3AA3`, no final xor. Frames are written to `0xFFF5` (no response) and notifications arrive on `0xFFF4`. Reference: [dji-sdk/Osmo-GPS-Controller-Demo](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo).
Full field tables and verified examples: [docs/DJI_PROTOCOL.md](docs/DJI_PROTOCOL.md).

## Code map

- `app/src/main/kotlin/at/tellioglu/kamerad/dji/DjiRSdk.kt` — frame builder/parser, CRCs, command ids, status (`1D/02`) and mode info (`1D/06`) parsing
- `app/src/main/kotlin/at/tellioglu/kamerad/dji/RSdkLink.kt` — request/response matching by sequence number, handshake, incoming camera frames
- `app/src/main/kotlin/at/tellioglu/kamerad/gopro/GoProBle.kt` — GATT client, MTU, notifications, camera scan (GoPro and DJI)
- `app/src/main/kotlin/at/tellioglu/kamerad/gopro/GoProController.kt` — camera session: connect, status, shutter, sleep, mode switch, connection loop, state
- `app/src/main/kotlin/at/tellioglu/kamerad/extension/ModeDataType.kt` — "Camera Mode" ride field
- `app/src/test/kotlin/at/tellioglu/kamerad/dji/DjiRSdkTest.kt` — CRC and official-frame tests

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

- **Waking a sleeping camera from the phone is impossible on Android.** The camera only accepts DJI's wake advertisement from a public BLE own address, which needs the privileged `BLUETOOTH_PRIVILEGED` permission ([AOSP `AdvertisingSetParameters`](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/main/framework/java/android/bluetooth/le/AdvertisingSetParameters.java)), and Android cannot force the advertising address to match the GATT connection. Sleep from the app works; wake is done with the camera's own button, after which the app reconnects automatically. Reports: [issue #24](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/issues/24).
- **Custom mode names** ("Wide", "Zwolnione tempo") are not available on Osmo Action 4: the camera does not send `1D/06`, which carries the name. The app shows `C1`–`C5` plus settings instead; cameras that send `1D/06` show their names.
- Mode switching goes through the camera's quick-switch list, so the order is the one configured on the camera. While the camera's QS carousel is open, a switch only scrolls it.
- **The lens/FOV** (Wide, Ultra Wide, …) cannot be shown: the status field meant for it (`1D/02` offset 7) is reserved and stays `0x00` on an Action 4, also when modes are switched with QS.

## Next steps

- Check mode names on Osmo Action 5 Pro / Osmo 360, which use the newer `1D/06` protocol.
- Snapshot key (`00/11`, key `0x03`) is implemented in the protocol layer but not wired to the UI, as it needs waking the camera.

# DJI Osmo Action — findings and open issues

Tested on an Osmo Action 4 with a Hammerhead Karoo 3. Everything below was verified on the camera, not assumed.

## Protocol: DJI R SDK (0xAA), not DUML (0x55)

Camera control (record, photo, mode, sleep, status) uses the DJI R SDK protocol, the same one the official DJI Bluetooth remote uses. DUML is only used for pairing/Wi-Fi.

- Frame: `AA | ver/len:2 | cmdType | enc | res:3 | seq:2 | crc16:2 | cmdSet | cmdId | payload | crc32:4`
- CRC16: reflected poly `0xA001`, init `0x3AA3`. CRC32: reflected poly `0xEDB88320`, init `0x3AA3`, no final xor.
- Commands: `00/19` connect, `00/11` key report (record, QS, snapshot), `1D/03` record, `1D/04` mode by id, `1D/05` status subscription, `1D/02` status push, `1D/06` mode name/settings, `00/1A` sleep (`0x03`).

## Verified on Action 4

- GATT connect, handshake `00/19` (verify_mode 2), MTU 247.
- Status `1D/02`: battery, mode, recording, settings.
- Record start/stop and photo (`00/11`, key `0x01`).
- Sleep (`00/1A`) and wake by the camera's own button.
- Custom modes C1–C5 with their settings.
- Mode switch from the app and from the ride field.

## Custom modes (C1–C5)

The camera has its own quick-switch list (C1–C5) configured on the camera. Status `1D/02` reports `user_mode` (offset 27): 0 = general, 1–5 = custom.

`1D/04` accepts only standard `camera_mode` values, so it cannot select a custom mode. The official way is a **QS key report** (`00/11`, key `0x02`): the camera moves to the next mode of its own list, with the user's settings.

While the camera shows its QS carousel (pre-switch), a QS report only scrolls it. The status shows this: `camera_mode_next_flag` (offset 29) differs from `camera_mode`. After the carousel closes, QS switches normally. The camera also ignores presses during the carousel animation (~1 s), so presses are queued and paced by the reported mode change.

Settings come from `1D/02`: resolution (offset 2), fps (3), stabilisation (4), e.g. `4K60/RS+`. Custom mode **names** are not available on Action 4: it does not send `1D/06`, which carries the name and parameters. The app shows `C1`–`C5` plus settings; if a camera sends `1D/06`, its name and parameters win.

## Sleep and wake

A sleeping DJI camera keeps its link but stops answering, so "Connected" while asleep is normal protocol behaviour.

Waking from an app is impossible on Android, a known DJI limitation: the camera accepts the wake advertisement only from a public BLE own address (needs `BLUETOOTH_PRIVILEGED`), an app cannot force the advertising address to match the GATT address, and Android's minimum advertising interval is 100 ms versus the remote's 20 ms. See [Osmo-GPS-Controller-Demo#24](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/issues/24). All wake advertising was removed.

Instead: switching off sends `00/1A` and keeps the link but sends nothing more; the app says to switch the camera on with its button and reconnect; pressing that button ends the link and the app reconnects; a command with no answer marks the camera asleep and tells the user.

## Open

Custom mode names on Action 5 Pro / Osmo 360 (newer `1D/06` protocol) untested. Snapshot key `0x03` wakes, captures and sleeps, but is useless without phone wake. `sessionReady` unused for DJI loss detection; no `probablyEmpty` guess.

## Files

- `dji/DjiRSdk.kt` — frames, CRCs, commands, status and mode parsing
- `dji/RSdkLink.kt` — request/response matching, camera requests
- `gopro/GoProController.kt` — session, sleep, mode switch, state
- `extension/ModeDataType.kt` — "Camera Mode" ride field
- `test/.../DjiRSdkTest.kt` — CRC, official frames, status tests

# DJI R SDK protocol — Kamerad implementation reference

Wire-level reference for the DJI Osmo Action support in Kamerad (Osmo Action 4 tested). Read this
together with [FINDINGS.md](FINDINGS.md), which explains **why** things are done this way and lists
what not to retry.

Every statement below is either quoted from the official demo's documentation/code (links in
[Sources](#sources)) or was observed on the camera. Statements that come from our own tests say so.

## Sources

Official demo repository, [dji-sdk/Osmo-GPS-Controller-Demo](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo):

| Short name | Link |
|---|---|
| `protocol.md` | [docs/protocol.md](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/docs/protocol.md) |
| `protocol_data_segment.md` | [docs/protocol_data_segment.md](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/docs/protocol_data_segment.md) |
| `Q&A.md` | [docs/Q&A.md](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/docs/Q%26A.md) |
| `getting_started_guide.md` | [docs/getting_started_guide.md](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/docs/getting_started_guide.md) |
| `sleep_example.md` | [docs/add_camera_sleep_feature_example.md](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/docs/add_camera_sleep_feature_example.md) |
| `ble.c` | [ble/ble.c](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/ble/ble.c) |
| `structs.h` | [protocol/dji_protocol_data_structures.h](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/protocol/dji_protocol_data_structures.h) |
| `descriptors.c` | [protocol/dji_protocol_data_descriptors.c](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/protocol/dji_protocol_data_descriptors.c) |
| `command_logic.c` | [logic/command_logic.c](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/logic/command_logic.c) |
| `key_logic.c` | [logic/key_logic.c](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/logic/key_logic.c) |
| `connect_logic.c` | [logic/connect_logic.c](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/logic/connect_logic.c) |
| `crc16.c` / `crc32.c` | [utils/crc/custom_crc16.c](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/utils/crc/custom_crc16.c), [utils/crc/custom_crc32.c](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/utils/crc/custom_crc32.c) |

Other sources:

- Wake-up behaviour reports: [Osmo-GPS-Controller-Demo#24](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/issues/24)
- Android advertising limits and hidden address type: [`AdvertisingSetParameters` (AOSP)](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/main/framework/java/android/bluetooth/le/AdvertisingSetParameters.java)
- `BLUETOOTH_PRIVILEGED` (signature|privileged): [Android manifest permissions](https://developer.android.com/reference/android/Manifest.permission#BLUETOOTH_PRIVILEGED)
- Our own evidence: the event log on the Karoo,
  `/sdcard/Android/data/com.fraczekkrzysztof.kamerad/files/kamerad-events.txt`, and the commits listed in
  [FINDINGS.md](FINDINGS.md)

## Transport

| Item | Value | Source |
|---|---|---|
| Service | `0000fff0-…` | `Q&A.md` §1, `getting_started_guide.md` §3.1 |
| Notify (camera → app) | `0000fff4-…` | `Q&A.md` §1 |
| Write (app → camera) | `0000fff5-…`, `WRITE_TYPE_NO_RESPONSE` | `Q&A.md` §1, `ble.c` |
| MTU | 247 requested; 23 works for small frames | our test |

Only frames starting with `0xAA` are protocol frames (`Q&A.md` §1, §13). Osmo Action 5 Pro also
sends `0x55` frames on `0xFFF4`; ignore them (`Q&A.md` §13). No Android bonding is involved: the
camera pairs inside the R SDK handshake (`getting_started_guide.md` §3.1, "the camera's
communication channel is occupied … authentication … through the DJI R SDK protocol").

## Frame

```
AA | ver/len:2 LE | cmdType | enc | res:3 | seq:2 LE | crc16:2 LE | cmdSet | cmdId | payload | crc32:4 LE
```

Source: `protocol.md` ("The frame structure of the DJI R SDK protocol") and `structs.h`.

| Field | Notes | Source |
|---|---|---|
| `ver/len` | `[15:10]` version (0), `[9:0]` total frame length in bytes | `protocol.md` |
| `cmdType` | `[4:0]` response type: 0 none, 1 optional, 2 required; `[5]` frame type: 0 command, 1 response | `protocol.md` |
| `enc` | 0 = no encryption | `protocol.md` |
| `res` | 3 zero bytes | `protocol.md` |
| `seq` | sequence number, echoed by the response | `protocol.md`, "Frame Interaction Process" |
| `crc16` | over `AA` … `seq` (offset 0..9) | `protocol.md`, `crc16.c` |
| `crc32` | over `AA` … end of payload | `protocol.md`, `crc32.c` |
| `cmdSet` / `cmdId` | command, see below | `protocol_data_segment.md` |

CRC16: reflected polynomial `0xA001`, init `0x3AA3`, no final xor (`crc16.c`).
CRC32: reflected polynomial `0xEDB88320`, init `0x3AA3`, no final xor (`crc32.c`).

Test vector from `protocol_data_segment.md` (mode switch to Hyperlapse, seq 5), also checked by
`DjiRSdkTest`:

```
AA 1B 00 01 00 00 00 00 05 00 57 EE 1D 04 00 00 33 FF 0A 01 47 39 36 F4 FA E1 D0
   ^len = 27          ^crc16        ^cmdSet/cmdId  ^device_id  ^mode
```

## Commands used by Kamerad

Payload layouts: `protocol_data_segment.md` and `structs.h`. Behaviour notes: `command_logic.c`
(record, mode, snapshot) and `key_logic.c` (QS, snapshot).

| cmdSet/cmdId | Name | Payload |
|---|---|---|
| `00/19` | Connection request | device_id:4 LE, mac_len:1, mac:16, fw_version:4, conidx:1, verify_mode:1, verify_data:2, reserved:4 |
| `00/11` | Key report | key_code:1, mode:1, value:2 LE |
| `00/1A` | Camera power mode | power_mode:1 (0 normal, 3 sleep) |
| `1D/02` | Camera status push | see the offset table below (camera → app) |
| `1D/03` | Recording control | device_id:4 LE, record_ctrl:1 (0 start, 1 stop), reserved:4 |
| `1D/04` | Mode switch | device_id:4 LE, mode:1 (a `camera_mode` value), reserved:4 |
| `1D/05` | Status subscription | push_mode:1 (0 off, 1 single, 2 periodic, 3 periodic + on change), push_freq:1 (fixed 20 = 2 Hz), reserved:4 |
| `1D/06` | New camera status push | type `0x01`, len, name[21], type `0x02`, len, params[21] (camera → app) |

Response frames have `cmdType[5] = 1` and reuse the request's sequence number; their payload starts
with `ret_code` (0 = success) (`protocol.md`, `protocol_data_segment.md`).

### Key report (`00/11`)

| `key_code` | Key | Source |
|---|---|---|
| `0x01` | Record / shutter | `protocol_data_segment.md` § Key Reporting |
| `0x02` | QS (quick switch, cycles the camera's own mode list) | `protocol_data_segment.md`, `Q&A.md` §10 |
| `0x03` | Snapshot (wake + capture + sleep) | `protocol_data_segment.md`, `Q&A.md` §6 |

`mode` is 0 (press/release: value 0 press, 1 release) or 1 (event: value 0 short, 1 long, 2 double …)
(`protocol_data_segment.md`). The demo sends QS and snapshot as a short-press event
(`command_logic.c`, `command_logic_key_report_qs`). Kamerad sends QS as press + release (80 ms apart)
because the camera only switched modes that way. Taps are queued and paced inside the camera's
carousel window: the carousel closes before the old 2 s settle, so a queued press follows after about
1 s (the mode report is still awaited up to `MODE_SWITCH_SETTLE`). Keep the queue: a single press only
opens the carousel and does not change the mode (observed on the camera; see
`docs/FINDINGS.md`).

### Status push (`1D/02`) offsets

Source: `protocol_data_segment.md` § Camera Status Push; `structs.h` field order.

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | `camera_mode`: `0x00` slow-mo, `0x01` video, `0x02` timelapse, `0x05` photo, `0x0A` hyperlapse, `0x1A` live, `0x23` UVC, `0x28` super night, `0x34` subject tracking |
| 1 | 1 | `camera_status`: `0x00` screen off, `0x01` live/on, `0x02` playback, `0x03` photo or recording, `0x05` pre-recording |
| 2 | 1 | `video_resolution` (16 = 4K 16:9, 10 = 1080P, 45 = 2.7K 16:9, 103 = 4K 4:3, photo: 4 = L, 3 = M) |
| 3 | 1 | `fps_idx` (1 = 24, 3 = 30, 6 = 60, 7 = 120, 8 = 240; slow motion: multiplier = fps / 30) |
| 4 | 1 | `eis_mode` (0 off, 1 RS, 2 HS, 3 RS+, 4 HB) |
| 7 | 1 | `fov_type`, documented as reserved; stays `0x00` on Action 4 even when the lens changes (our test) |
| 27 | 1 | `user_mode`: 0 general, 1–5 custom modes C1–C5 |
| 28 | 1 | `power_mode`: 0 normal, 3 sleep |
| 29 | 1 | `camera_mode_next_flag`: next mode during pre-switch (QS carousel), otherwise equals `camera_mode` |
| 37 | 1 | battery percent |

Verified payload from an Action 4 in custom mode 1, 4K60, RS+ (our event log):

```
01 01 10 06 03 00 00 00 01 00 00 00 00 00 00 5F 9E 00 00 00 00 00 00 12 0B 00 00 01 00 00 00 00 00 00 00 00 00 2B
 ^mode ^status ^res ^fps ^eis                                             ^user_mode=1        ^battery=43
```

### Mode name and parameters (`1D/06`)

Source: `protocol_data_segment.md` § New Camera Status Push, `structs.h`
`new_camera_status_push_command_frame`.

Sent by the camera after a status change **only on cameras using the newer protocol** (the doc says
so for `camera_mode` values above `0x34`, i.e. Osmo Action 5 Pro / Osmo 360). Action 4 never sends
it: logs of several QS mode switches contained only `1D/02` frames (our test), so custom mode names
and any lens information in the parameter string are unavailable there.

```
01 <name_len> <name[21] ASCII> 02 <param_len> <param[21] ASCII>
```

## Wake packet

The DJI remote advertises, for about 2 s:

```
AD: 0A FF 57 4B 50 <camera BLE MAC, byte-reversed>
```

Sources: `protocol_data_segment.md` § Camera Power Mode Settings (`001A`) — "broadcast a specific
data packet for 2 seconds", "fields '1' to '6' represent the MAC address of the target camera device
and should be written in reverse order" — and `ble.c` `ble_start_advertising`, which writes the
stored address backwards into `adv_data[5+i] = remote_bda[5-i]`. The packet on air is shown in
`docs/images/oa4_wakeup_adv.png` and `oa5pro_wakeup_adv.png`.

`0A` = AD length, `FF` = manufacturer data, `4B57` = company id, `0x50` = `'P'`. The six bytes after
`0x50` are the camera's MAC in reverse order (e.g. camera `04:A8:5A:B3:DE:68` → `68 DE B3 5A A8 04`).

Kamerad does **not** send this in the release; the old wake advertising never worked, and a
link drop + reconnect does not wake the camera either (2026-11-16). On our Karoo 3 (Android 12,
`user` build) no working way was found to choose the advertising own address or use
directed/high-duty advertising: its `AdvertisingSetParameters` has no `setOwnAddressType` or
`setDirected` (those are newer AOSP `@SystemApi` additions), and `BLUETOOTH_PRIVILEGED` cannot be
granted to an app. The minimum advertising interval is 100 ms (`INTERVAL_MIN = 160`) against the
remote's 20 ms. Wake from the app is unresolved, not proven impossible; the current app uses the
camera's own button and then reconnects. Details and the paused experiment:
[FINDINGS.md](FINDINGS.md#wake-experiment-2026-11-16).

The prerequisites for wake are in `Q&A.md` §2: the remote must have connected to the camera recently
and the camera must have been asleep for no more than 30 minutes.

## Session sequence

Sources: `getting_started_guide.md` §3, `connect_logic.c`, `Q&A.md` §2.

1. Connect GATT (direct, 8 s; alternating with Android's background connect, 30 s).
2. Discover services, request MTU 247, enable notifications on `0xFFF4`.
3. Send `00/19` with `verify_mode = 0` and a random `verify_data`; the camera answers with `00/19`
   (`verify_mode = 2`) and a device id.
4. Reply to the camera's request with `cmdType` 0 (`ACK_NO_RESPONSE`) and `ret_code = 0`.
5. Send `1D/05` (subscription, `push_mode = 3`). The camera pushes `1D/02` at 2 Hz (observed
   ~1.5 Hz) and `1D/06` on newer models. Kamerad only subscribes while a tile or the app is visible
   and the display is on; otherwise it sends `push_mode = 0`. Resubscribing with `3` makes the camera
   push the current status at once. It never sends `1D/05` after `00/1A` sleep. While the
   subscription is on, 10 s without a `1D/02` means the camera powered itself off (the link stays
   up): the UI is marked off without sending anything, and a later `1D/02` marks it on again.
6. Commands go through `00/11`, `1D/03`, `1D/04`, `00/1A`. `request()` waits for the response by
   sequence number with a 3 s timeout.
7. Sleep: `00/1A` with `0x03` → `ret_code = 0`; the camera keeps the link but stops answering
   (`Q&A.md` §2). Send nothing more (same source). Pressing the camera's button ends the link
   (`status 19, ended by the camera`, our log) and the app reconnects.

## Implementation map

- `dji/DjiRSdk.kt` — frame builder/parser, CRCs, command payloads, `Status`, `ModeInfo`
- `dji/RSdkLink.kt` — sequence matching, `request`, `respond`, incoming frames
- `dji/DjiSession.kt` — handshake, status subscription, shutter, QS, sleep, status-to-state mapping
- `camera/CameraBle.kt` — GATT client and camera scan
- `camera/CameraController.kt` — camera and Bluetooth leases, connection loop, linger, state, notices
- `test/.../DjiRSdkTest.kt` — CRC and official frame vectors
- `test/.../DjiStatusMappingTest.kt` — `1D/02` status to `CameraState.Connected` mapping

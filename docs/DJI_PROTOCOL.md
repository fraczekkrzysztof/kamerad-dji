# DJI R SDK protocol — implementation reference

Wire-level reference for the DJI support in Kamerad (Osmo Action 4 tested). Read this together with
[DJI_KNOWN_ISSUES.md](../DJI_KNOWN_ISSUES.md), which explains **why** things are done this way and
lists what not to retry.

Source of truth: [dji-sdk/Osmo-GPS-Controller-Demo](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo)
(`docs/protocol.md`, `docs/protocol_data_segment.md`, `ble/ble.c`, `protocol/`).

## Transport

| Item | Value |
|---|---|
| Service | `0000fff0-0000-1000-8000-00805f9b34fb` |
| Notify (camera → app) | `0000fff4-0000-1000-8000-00805f9b34fb` |
| Write (app → camera) | `0000fff5-0000-1000-8000-00805f9b34fb`, `WRITE_TYPE_NO_RESPONSE` |
| MTU | 247 requested; 23 works for small frames |

Only frames starting with `0xAA` are protocol frames. Osmo Action 5 Pro also sends `0x55` frames on
`0xFFF4`; ignore them. No Android bonding (`createBond`) is involved: the camera pairs inside the
R SDK handshake.

## Frame

```
AA | ver/len:2 LE | cmdType | enc | res:3 | seq:2 LE | crc16:2 LE | cmdSet | cmdId | payload | crc32:4 LE
```

| Field | Notes |
|---|---|
| `ver/len` | `[15:10]` version (0), `[9:0]` total frame length in bytes |
| `cmdType` | `[4:0]` response type: 0 none, 1 optional, 2 required; `[5]` frame type: 0 command, 1 response |
| `enc` | 0 = no encryption |
| `res` | 3 zero bytes |
| `seq` | sequence number, echoed by the response |
| `crc16` | over `AA` … `seq` (offset 0..9) |
| `crc32` | over `AA` … end of payload |
| `cmdSet` / `cmdId` | command, see below |

CRC16: reflected polynomial `0xA001`, init `0x3AA3`, no final xor.
CRC32: reflected polynomial `0xEDB88320`, init `0x3AA3`, no final xor.

Test vector from DJI's documentation (mode switch to Hyperlapse, seq 5):

```
AA 1B 00 01 00 00 00 00 05 00 57 EE 1D 04 00 00 33 FF 0A 01 47 39 36 F4 FA E1 D0
   ^len = 27          ^crc16        ^cmdSet/cmdId  ^device_id  ^mode
```

## Commands used by Kamerad

| cmdSet/cmdId | Name | Payload |
|---|---|---|
| `00/19` | Connection request | device_id:4 LE, mac_len:1, mac:16, fw_version:4, conidx:1, verify_mode:1, verify_data:2, reserved:4 |
| `00/11` | Key report | key_code:1, mode:1, value:2 LE |
| `00/1A` | Camera power mode | power_mode:1 (0 normal, 3 sleep) |
| `1D/02` | Camera status push | see the offset table below (camera → app) |
| `1D/03` | Recording control | device_id:4 LE, record_ctrl:1 (0 start, 1 stop), reserved:4 |
| `1D/04` | Mode switch | device_id:4 LE, mode:1, reserved:4 |
| `1D/05` | Status subscription | push_mode:1 (3 = periodic + on change), push_freq:1 (20 = 2 Hz), reserved:4 |
| `1D/06` | New camera status push | type `0x01`, len, name[21], type `0x02`, len, params[21] (camera → app) |

Response frames have `cmdType[5] = 1` and reuse the request's sequence number; their payload starts
with `ret_code` (0 = success).

### Key report (`00/11`)

| `key_code` | Key |
|---|---|
| `0x01` | Record / shutter |
| `0x02` | QS (quick switch, cycles the camera's own mode list) |
| `0x03` | Snapshot (wake + capture + sleep) |

`mode` is 0 (report press/release: value 0 press, 1 release) or 1 (report event: value 0 short,
1 long, 2 double …). Kamerad sends QS as press + release (80 ms apart), shutter as a short-press
event. Both are accepted by the camera (`ret_code = 0`), but see the QS caveats in the known issues.

### Status push (`1D/02`) offsets

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | `camera_mode`: `0x00` slow-mo, `0x01` video, `0x02` timelapse, `0x05` photo, `0x0A` hyperlapse, `0x1A` live, `0x23` UVC, `0x28` super night, `0x34` subject tracking |
| 1 | 1 | `camera_status`: `0x00` screen off, `0x01` live/on, `0x02` playback, `0x03` photo or recording, `0x05` pre-recording |
| 2 | 1 | `video_resolution` (16 = 4K 16:9, 10 = 1080P, 45 = 2.7K 16:9, 103 = 4K 4:3, photo: 4 = L, 3 = M) |
| 3 | 1 | `fps_idx` (1 = 24, 3 = 30, 6 = 60, 7 = 120, 8 = 240; slow motion: multiplier = fps / 30) |
| 4 | 1 | `eis_mode` (0 off, 1 RS, 2 HS, 3 RS+, 4 HB) |
| 7 | 1 | `fov_type`, documented as reserved; stays `0x00` on Action 4 even when the lens changes |
| 5 | 2 | `record_time` seconds |
| 27 | 1 | `user_mode`: 0 general, 1–5 custom modes C1–C5 |
| 28 | 1 | `power_mode`: 0 normal, 3 sleep |
| 29 | 1 | `camera_mode_next_flag`: next mode during pre-switch (QS carousel), otherwise equals `camera_mode` |
| 37 | 1 | battery percent |

Verified payload from an Action 4 in custom mode 1, 4K60, RS+:

```
01 01 10 06 03 00 00 00 01 00 00 00 00 00 00 5F 9E 00 00 00 00 00 00 12 0B 00 00 01 00 00 00 00 00 00 00 00 00 2B
 ^mode ^status ^res ^fps ^eis                                             ^user_mode=1        ^battery=43
```

### Mode name and parameters (`1D/06`)

Sent by the camera after a status change **only on cameras using the newer protocol** (Osmo Action 5
Pro, Osmo 360). Action 4 never sends it: logs of several QS mode switches contained only `1D/02`
frames, so custom mode names and any lens information in the parameter string are unavailable there.

```
01 <name_len> <name[21] ASCII> 02 <param_len> <param[21] ASCII>
```

## Wake packet

The DJI remote advertises, for about 2 s:

```
AD: 0A FF 57 4B 50 <camera BLE MAC, byte-reversed>
```

`0A` = AD length, `FF` = manufacturer data, `4B57` = company id, `0x50` = `'P'`. The six bytes after
`0x50` are the camera's MAC in reverse order (e.g. camera `04:A8:5A:B3:DE:68` → `68 DE B3 5A A8 04`).

Kamerad does **not** send this: Android cannot advertise from a public own address without
`BLUETOOTH_PRIVILEGED`, and the camera ignores wake packets from another identity. Details and
references in [DJI_KNOWN_ISSUES.md](../DJI_KNOWN_ISSUES.md).

## Session sequence

1. Connect GATT (direct, 8 s; alternating with Android's background connect, 30 s).
2. Discover services, request MTU 247, enable notifications on `0xFFF4`.
3. Send `00/19` with `verify_mode = 0` and a random `verify_data`; the camera answers with `00/19`
   (`verify_mode = 2`) and a device id.
4. Reply to the camera's request with `cmdType` 0 (`ACK_NO_RESPONSE`) and `ret_code = 0`.
5. Send `1D/05` (subscription). The camera pushes `1D/02` at 2 Hz and `1D/06` on newer models.
6. Commands go through `00/11`, `1D/03`, `1D/04`, `00/1A`. `request()` waits for the response by
   sequence number with a 3 s timeout.
7. Sleep: `00/1A` with `0x03` → `ret_code = 0`; the camera keeps the link but stops answering. Send
   nothing more (DJI requirement). Pressing the camera's button ends the link
   (`status 19, ended by the camera`) and the app reconnects.

## Implementation map

- `dji/DjiRSdk.kt` — frame builder/parser, CRCs, command payloads, `Status`, `ModeInfo`
- `dji/RSdkLink.kt` — sequence matching, `request`, `respond`, incoming frames
- `gopro/GoProBle.kt` — GATT client (shared with GoPro)
- `gopro/GoProController.kt` — `connectDjiLoop`, `runDjiSession`, shutter, sleep, QS, state
- `test/.../DjiRSdkTest.kt` — CRC and official frame vectors

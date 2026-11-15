# DJI Osmo Action — findings and open issues

Decisions, evidence and things not to retry. Wire-level details (frames, CRCs, offsets) are in
[docs/DJI_PROTOCOL.md](docs/DJI_PROTOCOL.md); usage and limitations are in [DJI_SUPPORT.md](DJI_SUPPORT.md).

Tested on an Osmo Action 4 with a Hammerhead Karoo 3. Everything below was verified on the camera.

## Do not retry (already investigated, proven not to work)

1. **Wake advertising.** Do not add `BLUETOOTH_ADVERTISE` back or build the wake packet again. The
   camera accepts the wake advertisement only from a public BLE own address, which needs the
   privileged `BLUETOOTH_PRIVILEGED` permission; an app cannot force the advertising address to
   match the GATT address either, and Android's minimum interval is 100 ms against the remote's
   20 ms. Reported and reproduced by several developers in
   [Osmo-GPS-Controller-Demo#24](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/issues/24).
   Both MAC byte orders and 25 s of advertising were tried on the camera. Sleep from the app works;
   wake is done with the camera's own button.
2. **DUML (`0x55`) for control.** DUML is only for pairing/Wi-Fi. Record, photo, mode, sleep and
   status use the R SDK (`0xAA`). Do not re-add CRC16 `0x1021` or a `[0x01, 0x00]` handshake — the
   working handshake is `00/19` with `verify_mode = 2`.
3. **Sending anything to a sleeping camera.** DJI requires silence after the sleep acknowledgement.
   The link stays up and the camera answers nothing; a command with no answer means it is asleep.
4. **Switching custom modes with `1D/04`.** That command only accepts standard `camera_mode` values.
   Custom modes need the QS key report (`00/11`, key `0x02`).
5. **Firing QS presses in a tight loop.** The camera animates its mode carousel and ignores presses
   made during it, and it only reports the new mode in the next status push (2 Hz). Presses are
   queued and paced by the reported mode change for that reason.
6. **Expecting custom mode names on Action 4.** It never sends `1D/06`, which carries the name and
   settings; only newer cameras do. Showing `C1`–`C5` plus settings is the correct result there.
7. **Treating "Connected" while the camera sleeps as a stale-state bug.** DJI keeps the BLE link
   during sleep by design. Liveness is judged by command answers, not by the link.

## Custom modes (C1–C5)

- The camera has its own quick-switch list, configured on the camera.
- Status `1D/02` reports `user_mode` (offset 27): 0 = general, 1–5 = custom.
- `1D/04` cannot select a custom mode (see above). The official way is the QS key report: the camera
  moves to the next mode of its own list, with the user's settings.
- While the camera shows its QS carousel (pre-switch), a QS report only scrolls it. The status shows
  it: `camera_mode_next_flag` (offset 29) differs from `camera_mode`. After the carousel closes, QS
  switches normally.
- Settings are composed from `1D/02`: resolution, fps, stabilisation (e.g. `4K60/RS+`, `4K120/HB`).
- If a camera sends `1D/06`, its name and parameters take precedence over the composed text.

## Lens / FOV: not available on Action 4

`1D/02` has `fov_type` at offset 7, but the docs mark it "reserved" and the camera leaves it at
`0x00`. Tested: changing the lens on the camera (Wide / Ultra Wide / Standard) and switching between
modes does not change that byte, so the lens cannot be shown as part of the mode. The logs from those
QS switches contained only `1D/02` frames — the Action 4 sent no `1D/06` at all, so there is no
second source for the lens either. On cameras that send `1D/06`, the parameter string may include it
(e.g. `Wide 4K16:9/60`); that path is already parsed and takes precedence.

Do not add a "lens" setting based on offset 7 without new evidence from a camera that fills it in.

## Sleep and wake behaviour in Kamerad

- Switching off sends `00/1A`, keeps the link and sends nothing more; the app shows "switch it on
  with its button, then tap Reconnect".
- Pressing the camera's own button ends the link and the app reconnects automatically.
- A command with no answer marks the camera asleep and tells the user what to do.

## Open

Custom mode names on Action 5 Pro / Osmo 360 (newer `1D/06` protocol) untested. Snapshot key `0x03`
wakes, captures and sleeps, but is useless without phone wake. `sessionReady` is unused for DJI
loss detection; there is no `probablyEmpty` guess for DJI.

## Files

- `dji/DjiRSdk.kt` — frames, CRCs, commands, status and mode parsing
- `dji/RSdkLink.kt` — request/response matching, camera requests
- `gopro/GoProController.kt` — session, sleep, mode switch, state
- `extension/ModeDataType.kt` — "Camera Mode" ride field
- `test/.../DjiRSdkTest.kt` — CRC, official frames, status tests

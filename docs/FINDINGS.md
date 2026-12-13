# DJI Osmo Action — findings and open issues

Decisions, evidence and things not to retry. Wire-level details (frames, CRCs, offsets) and the full
source list are in [PROTOCOL.md](PROTOCOL.md); usage and limitations are in
[SUPPORT.md](../SUPPORT.md).

Tested on an Osmo Action 4 with a Hammerhead Karoo 3. Each finding is either quoted from DJI's
official demo documentation/code (links below) or was observed on the camera, in which case the
event log on the Karoo is the evidence
(`/sdcard/Android/data/com.fraczekkrzysztof.kamerad/files/kamerad-events.txt`).

Sources used below:

- Demo repo: [dji-sdk/Osmo-GPS-Controller-Demo](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo) —
  [`docs/protocol.md`](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/docs/protocol.md),
  [`docs/protocol_data_segment.md`](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/docs/protocol_data_segment.md),
  [`docs/Q&A.md`](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/docs/Q%26A.md),
  [`ble/ble.c`](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/ble/ble.c),
  [`logic/command_logic.c`](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/blob/main/logic/command_logic.c)
- Wake-up reports: [issue #24](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/issues/24)
- Android: [`AdvertisingSetParameters` (AOSP)](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/main/framework/java/android/bluetooth/le/AdvertisingSetParameters.java),
  [`BLUETOOTH_PRIVILEGED`](https://developer.android.com/reference/android/Manifest.permission#BLUETOOTH_PRIVILEGED)
- The rest of the demo sources are listed in [PROTOCOL.md](PROTOCOL.md#sources).

## Do not retry without new evidence (already investigated)

1. **Wake advertising (unresolved, not proven impossible).** Do not add `BLUETOOTH_ADVERTISE`
   back to the release or repeat the old wake advertising without a new measurement plan.
   The old attempts (both MAC byte orders, 25 s, with and without the link, four parallel
   advertising sets) never woke the camera, and a link drop + reconnect does not wake it
   either (2026-11-16: four direct/background attempts timed out; the camera's button then
   ended the link and the app reconnected). The usual explanation — the camera accepts the
   advertisement only from a public BLE own address — is a **hypothesis**, not a confirmed
   cause: [issue #24](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/issues/24)
   reports the same symptom on other cameras and suggests it, but DJI has not confirmed it.
   On our Karoo 3 (Android 12, `user` build) an app cannot choose the own address or use
   directed/high-duty advertising: the framework has no `setOwnAddressType`, `setDirected`,
   `setHighDutyCycle` or `setPeerAddress`; `adb root` fails and `BLUETOOTH_PRIVILEGED` is
   not grantable. Android's minimum interval is 100 ms against the remote's 20 ms
   (`INTERVAL_MIN = 160` in AOSP `AdvertisingSetParameters`; DJI sends at 0x20 = 20 ms in
   `ble.c`). Sleep from the app works; wake is done with the camera's own button, after
   which the app reconnects. If this is revisited, start with the measurements in
   [Wake experiment (2026-11-16)](#wake-experiment-2026-11-16), not with another
   advertising loop.
2. **DUML (`0x55`) for control.** DUML is only for pairing/Wi-Fi. Record, photo, mode, sleep and
   status use the R SDK (`0xAA`) — `protocol.md` and `Q&A.md` §1: "only frames starting with `0xAA`
   need to be processed". Do not re-add CRC16 `0x1021` or a `[0x01, 0x00]` handshake; the working
   handshake is `00/19` with `verify_mode = 2` (`protocol_data_segment.md` § Connection Request).
3. **Sending anything to a sleeping camera.** `Q&A.md` §2: "Do not send any further data to the
   camera once it has entered sleep mode" and "the Bluetooth connection will remain active". A
   command with no answer therefore means the camera is asleep, not that the link is broken.
4. **Switching custom modes with `1D/04`.** `protocol_data_segment.md` § Mode Switch: the `mode`
   field is a `camera_mode` value only (the standard modes). Custom modes need the QS key report
   (`00/11`, key `0x02`) — `Q&A.md` §10.
5. **Firing QS presses in a tight loop.** `Q&A.md` §10 describes QS as cycling the camera's
   quick-switch list; on our camera the carousel animates and presses made during it are ignored.
   That was observed on hardware (log shows the mode only changing once the previous animation
   finished), so presses are queued. The carousel also closes before the 2 s settle, so pacing by
   the full settle reopens it at the first mode; queued presses are therefore sent within about 1 s.
   Do not remove the queue or fire a tight loop.
6. **Expecting custom mode names on Action 4.** `protocol_data_segment.md` § New Camera Status Push
   (`1D/06`) carries the name and parameters, and its note ties the new protocol to `camera_mode`
   values above `0x34`. The Action 4 sent only `1D/02` frames across several QS mode switches (our
   log), so `C1`–`C5` plus settings is the correct result there.
7. **Treating "Connected" while the camera sleeps as a stale-state bug.** `Q&A.md` §2: the link
   stays active during sleep by design. Liveness is judged by command answers, not by the link.
   A camera that powers off on its own and stops pushing status while the link remains is different:
   the app now watches for that silence (see [Battery and connection findings](#battery-and-connection-findings-karoo-3--action-4)).

## Custom modes (C1–C5)

Sources: `protocol_data_segment.md` § Camera Status Push (`user_mode`, offset 27), § Mode Switch,
§ Key Reporting; `Q&A.md` §10.

- The camera has its own quick-switch list, configured on the camera.
- Status `1D/02` reports `user_mode` (offset 27): 0 = general, 1–5 = custom.
- `1D/04` cannot select a custom mode (see above). The official way is the QS key report: the camera
  moves to the next mode of its own list, with the user's settings.
- While the camera shows its QS carousel (pre-switch), a QS report only scrolls it. The status shows
  it: `camera_mode_next_flag` (offset 29) differs from `camera_mode` (`protocol_data_segment.md`).
- Settings are composed from `1D/02`: resolution, fps, stabilisation (e.g. `4K60/RS+`, `4K120/HB`).
- If a camera sends `1D/06`, its name and parameters take precedence over the composed text.

## Lens / FOV: not available on Action 4

`protocol_data_segment.md` § Camera Status Push lists `fov_type` at offset 7 as "reserved". On our
camera it stayed `0x00` while the lens was changed (Wide / Ultra Wide / Standard) and while modes
were switched with QS; those QS logs contained only `1D/02` frames, i.e. no `1D/06` either, so
there is no second source for the lens. It cannot be shown as part of the mode on this camera.

On cameras that send `1D/06`, the parameter string may include it (`protocol_data_segment.md` gives
`Wide 4K16:9/60` as an example); that path is already parsed and takes precedence.

Do not add a "lens" setting based on offset 7 without new evidence from a camera that fills it in.

## Sleep and wake behaviour in Kamerad

Sources: `Q&A.md` §2 (sleep/wake rules), `protocol_data_segment.md` § Camera Power Mode Settings;
our event log for the observed link behaviour.

- Switching off sends `00/1A`, keeps the link and sends nothing more; the app shows "switch it on
  with its button, then tap Reconnect".
- Pressing the camera's own button ends the link (`status 19, ended by the camera`) and the app
  reconnects automatically.
- A command with no answer marks the camera asleep and tells the user what to do.

## Wake experiment (2026-11-16)

Goal: wake an Action 4 from Kamerad on the Karoo 3 without the camera's button, or prove
that an unprivileged app cannot. The experiment was paused because there was no time to
build the debug advertising lab. The current behaviour (sleep + camera button + automatic
reconnect) stays unchanged.

### Tested

- **Link drop + reconnect: negative.** Sleep was accepted at `19:10:18` (`00/1A`,
  `ret_code = 0`). Kamerad was force-stopped (link dropped), restarted, and the user asked
  it to switch on. Four direct/background attempts between `19:13:54` and `19:15:08` all
  timed out. The camera's button at `19:15:38` made it reachable: `DJI link up` at
  `19:15:46`, R SDK connected at `19:15:47`. A sleeping camera does not accept a
  connection, and nothing suggests it advertises in a way a background connect can use.
- **Hard limits: closed (read-only).** `adb root` → `adbd cannot run as root in
  production builds`; `id` is `shell`; `ro.build.type=user`, `ro.debuggable=0`.
  `pm grant ... BLUETOOTH_PRIVILEGED` → `SecurityException: ... is not a changeable
  permission type`. Searching all `classes*.dex` in `/system/framework/framework.jar`
  found `setInterval`, `setConnectable`, `setScannable`, `setLegacyMode`,
  `setTxPowerLevel`, but not `setOwnAddressType`/`getOwnAddressType`, `setDirected`/
  `isDirected`, `setHighDutyCycle`/`isHighDutyCycle` or `setPeerAddress`/
  `getPeerAddress`. So an app on this Android 12 build cannot choose the advertising own
  address, cannot use directed/high-duty advertising, and cannot obtain
  `BLUETOOTH_PRIVILEGED` without a privileged install (root/flashing).

### Open

- **Controller identity.** The app sends the fixed MAC `02:00:00:00:00:01` in `00/19`,
  while the advertisement comes from an address chosen by Android. If the camera filters
  wake advertisements by the controller address it learned, earlier attempts could not
  succeed. A debug build could try the Karoo's public adapter address
  `B0:FF:72:31:E1:85` and, if measurable, the actual advertiser address.
- **Raw frame.** The demo sends exactly 11 bytes (`0A FF 57 4B 50` + reversed MAC) with
  no AD Flags; Android may add its own AD elements. Only a capture of the on-air packet
  can show whether this matters.
- **Timing/state.** Advertising immediately after the sleep acknowledgement, 10 s/60 s
  later, and after the camera's auto power off were not tested with a controlled log.

### If resumed

- Budget about **3–5 hours**: a debug-only advertising/scanning lab (separate
  `applicationId`, no Karoo extension, no release changes) is 30–45 min; identity and
  payload trials 1–1.5 h; timing windows 25–40 min; analysis/documentation 30–45 min.
- Equipment: the Karoo, the camera and a Mac. macOS CoreBluetooth cannot reveal the BLE
  MAC; it can only confirm payload/RSSI/timing. A self-scan on the Karoo may not see its
  own advertisement; without a second Android or an HCI capture, the identity and raw-frame
  questions may stay unproven.
- Start with the identity test, not with repeating the old advertising. Keep every trial
  behind a debug flag and record the exact bytes, interval, duration, state and result.
- Do not change Karoo settings, do not root/flash, and do not send data to a sleeping
  camera outside the experiment.

## Karoo Bluetooth lease (Karoo 3)

Karoo 3 switches Bluetooth off whenever no app holds a lease: `io.hammerhead.sensorservice`
logs `BluetoothCoordinator: State(clients=[], bluetoothState=STATE_ON)` and then
`disabling bt` within a few milliseconds. This is not a settings problem; the radio cannot be
kept on from Settings or with `svc bluetooth enable`.

- An app must dispatch `RequestBluetooth(id)` through `KarooSystemService` while it uses BLE and
  `ReleaseBluetooth(id)` afterwards. The extension already does this for the tiles; since 1.0.1
  `CameraController` holds a second lease (`kamerad-app`) while the app screen is open (and through
  the connection linger), so pairing and connecting also work without a Kamerad tile on a data page.
- A live GATT connection alone does **not** count as a client; without a lease the radio is
  switched off and the connection drops even while the app is in the foreground.
- `am start-foreground-service` on the extension is not a valid workaround: `KarooExtension` does
  not call `startForeground()`, so Android kills the process with
  `ForegroundServiceDidNotStartInTimeException`.
- After the radio comes on, a scan needs a moment; scanning immediately can fail with
  "Bluetooth is off". `MainScreen` now waits up to 5 s for `STATE_ON`.

## Phone link after Bluetooth was off (Karoo 3)

A long period with the radio off (for example the app disabled, or Bluetooth experiments) can leave
`io.hammerhead.phoneservice` stuck even after Bluetooth comes back:

- the model shows the phone as paired (`isPaired=true`) but not connected (`hasConnected=false`),
- `PhoneService: starting advertising for phoneType=UNKNOWN name=Karoo <id>` is followed by
  `PhoneService: timed out attempting to connect` every ~30 s.

A Karoo restart clears it; the phone then reports `radioStatus=BONDED, hasConnected=true`. The phone
pairing survives the reboot. This is not caused by Kamerad: the app only keeps the radio on through
its lease, and the phone service keeps its own state. Tested on 1.0.1 with an iPhone, including
recordings and reconnects while the camera link was held.

## Battery and connection findings (Karoo 3 + Action 4)

Before/after numbers are in [SUPPORT.md](../SUPPORT.md#battery-use). Findings:

- The camera pushes `1D/02` at about **1.5 Hz**, not the documented 2 Hz. `push_freq` is fixed;
  only `push_mode` on/off can be used.
- `push_mode = 0` works on Action 4: the camera answers with a current `1D/02` and stops pushing.
  Resubscribing with `3` resumes at once. Kamerad never sends `1D/05` after `00/1A` sleep.
- Karoo 3 keeps data-field views alive across page switches. The two-minute linger starts at the end
  of the ride (or when the field is removed), not on a page switch.
- A camera that switches itself off keeps the BLE link. The app noticed silence after 10 s and showed
  it as off, then the camera ended the link (`status 19: ended by the camera`) and the app reconnected
  at once when it was switched on again (our log). The watchdog sends nothing while the camera is off,
  and a status frame that arrives later marks it as on again.

## Open

Custom mode names on Action 5 Pro / Osmo 360 (newer `1D/06` protocol) untested. Snapshot key `0x03`
(`Q&A.md` §6: wake, capture, auto-sleep) is implemented in the protocol layer but not wired to the
UI, as it needs phone wake. `sessionReady` is unused for DJI loss detection; there is no
`probablyEmpty` guess for DJI. Wake from sleep is unresolved; see
[Wake experiment (2026-11-16)](#wake-experiment-2026-11-16).

## Files

- `dji/DjiRSdk.kt` — frames, CRCs, commands, status and mode parsing
- `dji/RSdkLink.kt` — request/response matching, camera requests
- `dji/DjiSession.kt` — handshake, sleep, mode switch, status, state
- `camera/CameraController.kt` — camera and Bluetooth leases, connection loop, state, notices
- `camera/CameraBle.kt` — GATT client and scan
- `extension/ModeDataType.kt` — "Camera Mode" ride field
- `test/.../DjiRSdkTest.kt` — CRC, official frames, status tests
- `test/.../DjiStatusMappingTest.kt` — status-to-state mapping tests

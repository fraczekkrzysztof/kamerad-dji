# Kamerad DJI — Osmo Action

Detailed user guide for **Kamerad DJI**, a Hammerhead Karoo extension that controls a **DJI Osmo Action**
camera from ride data fields. Tested on a **Karoo 3** with an **Osmo Action 4**. Other Osmo Action
models are untested.

Documentation:

- [README.md](README.md) — overview, install and setup
- [docs/PROTOCOL.md](docs/PROTOCOL.md) — wire-level reference: frames, CRCs, commands, status offsets
- [docs/FINDINGS.md](docs/FINDINGS.md) — verified findings, what not to retry, open questions
- [docs/DEVELOPING.md](docs/DEVELOPING.md) — build, code layout, release process

Protocol facts below come from DJI's
[Osmo-GPS-Controller-Demo](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo) and were verified on
an Action 4; each statement is sourced in the protocol and findings documents.

## Features

| Feature | How |
|---|---|
| Pair and connect | Scan for the camera (`0xFFF0` service or an Action/Osmo/DJI name), no Android bonding — pairing happens in the GATT session |
| Record start/stop and photo | Shutter key report (`00/11`, key `0x01`): photo in photo mode, record otherwise |
| Sleep | Camera power mode `00/1A` with `0x03` |
| Wake | Camera's own button; app wake is unresolved — see the wake experiment in [docs/FINDINGS.md](docs/FINDINGS.md#wake-experiment-2026-11-16) |
| Battery, mode, recording state | Status push `1D/02` |
| Mode switch | QS key report (`00/11`, key `0x02`), which cycles the camera's own quick-switch modes (C1–C5); presses are queued and paced inside the camera's carousel window, the tiles keep their view stable during the series so rapid taps are not lost, an in-ride alert briefly shows the new mode, and the Mode tile flashes when the series ends |
| Mode settings | Composed from `1D/02`, e.g. `4K60/RS+`, shown with the mode |
| Ride fields | Camera Record, Camera Battery, Camera On/Off, Camera Mode |
| App controls | Record, power, mode, idle switch-off |

## Tiles

| Tile | What it shows |
|---|---|
| **Camera Record** | Camera state and the recording time. Tap to start recording; tap twice to stop. |
| **Camera Battery** | Battery level of the paired camera. |
| **Camera On/Off** | Whether the camera is on. Tap to reconnect after switching the camera on; tap twice to switch it off. |
| **Camera Mode** | The camera's current capture mode and its settings. Tap to cycle the camera's own quick-switch list. |

All four tiles are graphical fields without the Karoo header. Half-width fields leave out the
battery level and secondary text.

## Connection behaviour

- Kamerad DJI connects while a Kamerad DJI tile is visible or the app is open. Karoo keeps data-field views
  alive across page switches, so the two-minute linger starts when the ride ends or the field is
  removed, not on a page switch.
- The status stream is paused (`1D/05`, `push_mode = 0`) when nobody is watching, or when the
  display is off. It resumes with `push_mode = 3`, and the camera answers with the current status at
  once. Kamerad DJI never sends anything after `00/1A` sleep.
- Failed connection attempts back off: 5, 15, 30, then 60 s. While a tile is visible the wait is
  capped at 30 s, so a camera switched on with its own button is picked up quickly. A tap, a tile
  appearing, or the display coming on retries immediately.
- A camera that powers itself off keeps the Bluetooth link. Kamerad DJI notices 10 s without status
  pushes and shows it as off without sending anything. Switching the camera on again reconnects it.
- After Kamerad DJI puts the camera to sleep, the link stays up but the camera answers nothing. Wake it
  with its own button; the camera then ends the link and Kamerad DJI reconnects automatically.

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

Caveats:

- Camera battery percentage is dominated by the camera's own display and processing. Pausing the
  status stream did not produce a measurable percentage difference in 20 minutes; the BLE operation
  counts are the evidence.
- The camera pushes status at about 1.5 Hz, not the documented 2 Hz. `push_freq` is fixed; Kamerad DJI
  can only pause or resume `push_mode`.
- Kamerad DJI ticks only the recording tile, and only while recording. Battery, power and mode tiles
  update on camera state changes alone.

## Limitations

- **Waking a sleeping camera from the app is unresolved.** The old wake advertising never worked, and
  a link drop + reconnect does not wake it either (2026-11-16). The common explanation — the camera
  requires a public BLE own address — is a hypothesis from
  [issue #24](https://github.com/dji-sdk/Osmo-GPS-Controller-Demo/issues/24), not a confirmed cause.
  On our Karoo 3 (Android 12, `user` build) an app cannot choose the advertising own address, use
  directed/high-duty advertising, or obtain `BLUETOOTH_PRIVILEGED`; Android's minimum advertising
  interval is 100 ms. Sleep from the app works; wake is done with the camera's own button, after
  which the app reconnects automatically. See the wake experiment in
  [docs/FINDINGS.md](docs/FINDINGS.md#wake-experiment-2026-11-16).
- **Custom mode names** ("Wide", "Zwolnione tempo") are not available on Osmo Action 4: the camera
  does not send `1D/06`, which carries the name. The app shows `C1`–`C5` plus settings instead;
  cameras that send `1D/06` show their names.
- Mode switching goes through the camera's quick-switch list, so the order is the one configured on
  the camera. While the camera's QS carousel is open, a switch only scrolls it. Queued presses are
  paced by about 1 s because the carousel closes before the 2 s settle.
- **The lens/FOV** (Wide, Ultra Wide, …) cannot be shown: the status field meant for it (`1D/02`
  offset 7) is reserved and stays `0x00` on an Action 4, also when modes are switched with QS.
- **A camera that switches itself off keeps the Bluetooth link.** Kamerad DJI watches for silence and
  shows the camera as off after 10 s without status pushes. It sends nothing while the camera is off,
  and a later status frame marks it as on again.
- Photo mode uses the same shutter key as recording. It is implemented from the protocol; the
  photo-mode path has not been separately verified on an Action 4.

## Troubleshooting

The extension writes an event log to the Karoo at
`/sdcard/Android/data/com.fraczekkrzysztof.kamerad/files/kamerad-events.txt`:

```bash
adb pull /sdcard/Android/data/com.fraczekkrzysztof.kamerad/files/kamerad-events.txt
```

It records the whole session (handshake, battery, mode, key presses, sleep) and is the first place to
look when something does not work. The app's **About → Event log** shows the newest entries on the
Karoo.

- **Tiles stay on "Waiting…":** the camera is off, asleep or out of range. Switch it on with its own
  button. Check that it is in Bluetooth remote-control mode and not connected to another device.
- **The camera does not answer after sleep:** this is expected. Wake it with its own button; Kamerad DJI
  reconnects automatically.
- **The mode tile does not change on the first tap:** the camera opens its quick-switch carousel on
  the first tap. Tap again while the carousel is visible; a quick series is queued and paced.
- **The camera switches itself off:** Kamerad DJI switches it off after 5 minutes without recording if a
  tile is visible (adjustable in the app). It never stops a recording.
- **The Karoo does not connect to the phone:** after a long period with Bluetooth off (for example while
  Kamerad DJI was disabled or during Bluetooth tests), the Karoo's phone service can stay stuck: the
  phone is paired, but the Karoo only advertises and the connection times out. Restart the Karoo; the
  phone pairing survives. Kamerad DJI is not the cause — it only keeps the radio on. Tested on 1.0.1
  with an iPhone.

## Next steps

- Check mode names on Osmo Action 5 Pro / Osmo 360, which use the newer `1D/06` protocol.
- Snapshot key (`00/11`, key `0x03`) is implemented in the protocol layer but not wired to the UI, as
  it needs waking the camera.

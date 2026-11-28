# Kamerad DJI — Osmo Action

**This is a DJI-only fork of [Kamerad](https://github.com/ho-tell/kamerad) by Horst Tellioglu.**
It controls **DJI Osmo Action** cameras from a **Hammerhead Karoo**; GoPro support was removed.
The upstream project still supports GoPro.

Start and stop recording, switch the camera on and off, change its mode, and see its battery, all
with big tiles on a data page.

<p align="center">
  <img src="docs/images/tiles-ready.png" width="240" alt="The Kamerad DJI tiles on a Karoo data page">
</p>

## What you get

Tiles for your data pages:

| Tile | What it does |
|---|---|
| **Camera Record** | Tap to start recording. Tap twice to stop. Shows the recording time. |
| **Camera Battery** | Shows the camera's battery level. |
| **Camera On/Off** | Tap to reconnect after switching the camera on. Tap twice to switch it off. |
| **Camera Mode** | Shows the camera's current mode (e.g. `C2 · 4K60/RS+`). Tap to move to the next of the camera's own quick-switch modes. |

There is also an action, **Camera start/stop recording**, for buttons that can start extension actions.

**Kamerad DJI is deliberately simple.** It does these few things and nothing else. If you want more
features, such as recording automatically with your ride, highlight markers, photo mode, video
settings or SD card status, have a look at the upstream project and other Karoo extensions.

## What you need

- A Hammerhead Karoo (tested on a Karoo 3)
- A DJI Osmo Action (tested with an Action 4). Other Osmo Action models are untested.
- Your phone with the Hammerhead Companion App to install the app once (or a computer with `adb`,
  see below)

A sleeping or switched-off DJI camera cannot be woken from the Karoo: switch it on with its own
button and Kamerad DJI reconnects by itself. Waking it from the app is unresolved, not proven
impossible; see [docs/FINDINGS.md](docs/FINDINGS.md).

## Install

**Upgrading from upstream Kamerad or from an earlier test build?** Uninstall the old app first.
This fork has its own application id (`com.fraczekkrzysztof.kamerad`) but the same Karoo extension
id, so the two must not be installed together. Settings and the camera pairing do not carry over;
pair the camera again after installing.

### Without a computer: use your phone

No developer mode needed. This is Hammerhead's way to install an app that is not in the Karoo's
extension library.

1. Download the latest `kamerad.apk` from the fork's
   [Releases](https://github.com/fraczekkrzysztof/kamerad-dji/releases) page, or build it yourself
   (see [docs/DEVELOPING.md](docs/DEVELOPING.md)).
2. On your phone, **share the link or the file** to the **Hammerhead Companion App**. For example,
   touch and hold the download link and choose *Share link*.
3. The Karoo downloads the file itself and shows an **Install** screen. Tap **Install**.

According to Hammerhead you need Karoo software 1.538.2049 or newer, the Companion App 1.36.0
(Android) or 1.12.0 (iPhone) or newer, the Karoo on Wi-Fi and a phone with internet. Hammerhead says
that sharing a link only works on the newer Karoo (we tested it on a Karoo 3). Details:
[Hammerhead's sideloading guide](https://support.hammerhead.io/hc/en-us/articles/31576497036827-Companion-App-Sideloading).

**Sharing the file instead:** make sure the download has finished and that it is the newest file.
Your phone uploads the file first, and an incomplete or old copy makes the Karoo show
"Unknown error". Sharing the link avoids this.

### With a computer: adb

1. Download `kamerad.apk` from the fork's
   [Releases](https://github.com/fraczekkrzysztof/kamerad-dji/releases) page.
2. On the Karoo: **Settings → About**, tap **Build number** 7 times. Then **Settings → Developer
   options → USB debugging** on.
3. Connect the Karoo to your computer with a USB-C cable and run (`adb` is part of Google's
   [platform-tools](https://developer.android.com/tools/releases/platform-tools)):

   ```
   adb install kamerad.apk
   ```

Either way, Kamerad DJI now appears under **Extensions** on the Karoo.

<p align="center">
  <img src="docs/images/extension-list.png" width="200" alt="Kamerad DJI in the Karoo extension list">
</p>

## Set up

1. On the Karoo open **Extensions → Kamerad DJI → Open** and allow Bluetooth.
2. On the camera swipe down, then go to **Settings → Wireless Connection → Bluetooth Remote
   Controller**.
3. In Kamerad DJI tap **Search for cameras**, then tap your camera in the list.
4. Add the tiles: **Profiles →** your profile **→ Data pages →** a page **→ ADD FIELD → Kamerad DJI**,
   and choose the tiles you want.

<p align="center">
  <img src="docs/images/app-main.png" width="240" alt="The Kamerad DJI app with a connected Osmo Action 4">
</p>

## Using the tiles

<table>
  <tr>
    <td align="center"><img src="docs/images/tiles-ready.png" width="150"><br>Ready</td>
    <td align="center"><img src="docs/images/tiles-recording.png" width="150"><br>Recording</td>
    <td align="center"><img src="docs/images/tiles-confirm-off.png" width="150"><br>Confirm</td>
    <td align="center"><img src="docs/images/tiles-off.png" width="150"><br>Camera off</td>
    <td align="center"><img src="docs/images/tiles-starting.png" width="150"><br>Starting</td>
  </tr>
</table>

- **Blue:** the camera is on and ready. Tap **REC** to start recording.
- **Red:** recording. Tap twice to stop. The first tap turns the tile orange ("STOP?"), the second
  tap within 4 seconds stops.
- **Orange:** waiting for your second tap. Switching the camera off works the same way (and stops a
  running recording first).
- **Grey:** the camera is off, asleep or out of range. Switch it on with its own button, then tap the
  tile to reconnect.
- **Camera Mode:** shows the current mode and its settings, e.g. `C2 · 4K60/RS+` (custom mode 2, 4K,
  60 fps, RS+). Tap to switch to the next mode in the camera's own quick-switch list, including your
  custom modes C1–C5.

## Good to know

- Kamerad DJI keeps the camera connected while a Kamerad DJI tile is on a ride page or the app is open. Karoo
  keeps the page views alive when you switch pages, so the camera stays connected; when the ride ends
  or the field is removed, Kamerad DJI lets go after two minutes (30 seconds if the camera is
  unreachable), and the camera's own Auto Power Off takes over. A running recording continues, and
  the tile shows it again when you come back.
- While the Karoo display is off, Kamerad DJI pauses the camera's status updates; they resume when you
  turn it back on.
- If the camera is off, Kamerad DJI waits longer between connection attempts. Tap a tile to retry
  immediately. It never sends anything to a camera it has put to sleep.
- Kamerad DJI queues quick mode taps and keeps the mode tile still during the series, so all taps reach
  the camera. A brief alert shows each new mode and the tile flashes when the series ends.
- While a tile is on screen, Kamerad DJI switches the camera off after 5 minutes without recording
  (adjustable in the app). It never stops a recording.
- Switching the camera off keeps its Bluetooth link, but Kamerad DJI sends nothing to it while it is
  asleep. Wake it with its own button; Kamerad DJI reconnects automatically. If the camera switches
  itself off, Kamerad DJI notices within about 10 seconds and shows it as off.
- After you switch the camera off with Kamerad DJI, it stays off until you switch it on with its own
  button and reconnect.
- DJI custom mode names ("Wide", "Zwolnione tempo") are not visible to the app on an Action 4,
  because the camera does not publish them. The Camera Mode tile shows `C1`–`C5` with the settings
  instead.
- The lens/FOV cannot be shown on an Action 4: the camera leaves the status field empty.

More detail, battery measurements and troubleshooting: [SUPPORT.md](SUPPORT.md).

## For developers

Build instructions, code layout and the release process: [docs/DEVELOPING.md](docs/DEVELOPING.md).

- Wire-level reference: [docs/PROTOCOL.md](docs/PROTOCOL.md)
- Verified findings and things not to retry: [docs/FINDINGS.md](docs/FINDINGS.md)
- Release checklist: [RELEASING.md](RELEASING.md)
- Changes: [CHANGELOG.md](CHANGELOG.md)

## License

[MIT](LICENSE). Kamerad was created by Horst Tellioglu; this DJI-only fork keeps the original
copyright notice. It is built on Hammerhead's
[karoo-ext](https://github.com/hammerheadnav/karoo-ext); see
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

Kamerad DJI is free software and comes without any warranty. You use it at your own risk. To the extent
permitted by law, the authors are not liable for any damage to your camera, your Karoo or any other
device, for lost or missing recordings, or for any other loss caused by using Kamerad DJI.

DJI and Osmo are trademarks of SZ DJI Technology Co., Ltd. This fork is not affiliated with or
endorsed by DJI or Hammerhead.

# Kamerad

Control your **GoPro** or **DJI Osmo Action** from your **Hammerhead Karoo**: start and stop recording, switch the camera on and off, change its mode, and see its battery, all with big tiles on a data page.

**Website: [tellioglu.at/kamerad](https://tellioglu.at/kamerad/)**

<p align="center">
  <img src="docs/images/tiles-ready.png" width="240" alt="The Kamerad tiles on a Karoo data page">
</p>

## What you get

Tiles for your data pages:

| Tile | What it does |
|---|---|
| **Camera Record** | Tap to start recording. Tap twice to stop. Shows the recording time. |
| **Camera Battery** | Shows the camera's battery level. |
| **Camera On/Off** | Tap to switch the camera on. Tap twice to switch it off. |
| **Camera Mode** | DJI only: shows the camera's current mode (e.g. `C2 · 4K60/RS+`). Tap to move to the next of the camera's own quick-switch modes. |

There is also an action, **Camera start/stop recording**, for buttons that can start extension actions.

**Kamerad is deliberately simple.** It does these few things and nothing else. If you want more features, such as recording automatically with your ride, highlight markers, photo mode, video settings or SD card status, have a look at **[ClipRide](https://github.com/yrkan/clipride)**, a more full-featured open-source GoPro extension for the Karoo.

## What you need

- A Hammerhead Karoo (tested on a Karoo 3)
- A GoPro HERO9 or newer (tested with a HERO11 Black). A HERO8 works too, but it cannot be switched *on* from the Karoo: use its own button.
- Or a DJI Osmo Action (tested with an Action 4). A sleeping DJI camera cannot be switched *on* from the Karoo either: use its own button, Kamerad reconnects by itself.
- Your phone with the Hammerhead Companion App to install the app once (or a computer with `adb`, see below)

## Install

### Without a computer: use your phone

No developer mode needed. This is Hammerhead's way to install an app that is not in the Karoo's extension library.

1. On your phone, **share the link** `https://tellioglu.at/kamerad/kamerad.apk` to the **Hammerhead Companion App**. For example, on the [website](https://tellioglu.at/kamerad/) touch and hold the **Download** button and choose *Share link*.
2. The Karoo downloads the file itself and shows an **Install** screen. Tap **Install**.

According to Hammerhead you need Karoo software 1.538.2049 or newer, the Companion App 1.36.0 (Android) or 1.12.0 (iPhone) or newer, the Karoo on Wi-Fi and a phone with internet. Hammerhead says that sharing a link only works on the newer Karoo (we tested it on a Karoo 3). Details: [Hammerhead's sideloading guide](https://support.hammerhead.io/hc/en-us/articles/31576497036827-Companion-App-Sideloading).

**Sharing the file instead:** you can also download `kamerad.apk` on your phone and share the file. Then make sure the download has finished and that it is the newest file. Your phone uploads the file first, and an incomplete or old copy makes the Karoo show "Unknown error". Sharing the link avoids this.

### With a computer: adb

1. Download [kamerad.apk](https://tellioglu.at/kamerad/kamerad.apk).
2. On the Karoo: **Settings → About**, tap **Build number** 7 times. Then **Settings → Developer options → USB debugging** on.
3. Connect the Karoo to your computer with a USB-C cable and run (`adb` is part of Google's [platform-tools](https://developer.android.com/tools/releases/platform-tools)):

   ```
   adb install kamerad.apk
   ```

Either way, Kamerad now appears under **Extensions** on the Karoo.

<table>
  <tr>
    <td align="center"><img src="docs/images/extension-list.png" width="200"><br>Extensions list</td>
    <td align="center"><img src="docs/images/extension-page.png" width="200"><br>Kamerad's page</td>
  </tr>
</table>

## Set up

1. On the Karoo open **Extensions → Kamerad → Open** and allow Bluetooth.
2. Put the camera in pairing mode:
   - GoPro: swipe down, then **Preferences → Wireless Connections → Connect Device → GoPro Quik App**.
   - DJI: swipe down, then **Settings → Wireless Connection → Bluetooth Remote Controller**.
3. In Kamerad tap **Search for cameras**, then tap your camera in the list.
4. Add the tiles: **Profiles →** your profile **→ Data pages →** a page **→ ADD FIELD → Kamerad**, and choose the tiles you want.

<p align="center">
  <img src="docs/images/app-main.png" width="240" alt="The Kamerad app with a connected camera">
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
- **Red:** recording. Tap twice to stop. The first tap turns the tile orange ("STOP?"), the second tap within 4 seconds stops.
- **Orange:** waiting for your second tap. Switching the camera off works the same way (and stops a running recording first).
- **Grey:** the camera is off, or Kamerad is waiting for it. Tap **REC** or the switch to wake it up. This takes a few seconds: first "Waiting…", then "Starting…".
- **Camera Mode (DJI):** shows the current mode and its settings, e.g. `C2 · 4K60/RS+` (custom mode 2, 4K, 60 fps, RS+). Tap to switch to the next mode in the camera's own quick-switch list, including your custom modes C1–C5.

## Good to know

- Kamerad keeps the camera awake while a Kamerad tile is on a ride page or the app is open. Karoo keeps the page views alive when you switch pages, so the camera stays connected; when the ride ends, Kamerad lets go after two minutes (30 seconds if the camera is unreachable), and the camera's own Auto Power Off takes over. A running recording continues, and the tile shows it again when you come back.
- While the Karoo display is off, Kamerad pauses the camera's status updates; they resume when you turn it back on.
- If the camera is off, Kamerad waits longer between connection attempts. Tap a tile to retry immediately. It never sends anything to a camera it has put to sleep.
- Kamerad queues quick mode taps and keeps the mode tile still during the series, so all taps reach the camera. A brief alert shows each new mode and the tile flashes when the series ends.
- While a tile is on screen, Kamerad switches the camera off after 5 minutes without recording (adjustable in the app). It never stops a recording.
- The GoPro talks to only one device at a time. If the GoPro Quik app on your phone is connected to it, Kamerad can't reach the camera and keeps saying "Waiting…". Close Quik while you ride, or turn off Quik's Bluetooth permission in your phone's settings.
- To change or remove a Kamerad tile, use **Profiles → Data pages** on the Karoo. During a ride, tapping a Kamerad tile records or switches the camera, so the Karoo's own editing doesn't open there.
- Tiles in half-width fields show less text (no battery level).
- After you switch the camera off with Kamerad, it stays off until you switch it on again with Kamerad (or start a recording from the tile).
- A DJI camera can be switched *off* from Kamerad (it keeps its Bluetooth link while asleep), but not *on*: Android apps cannot send DJI's wake packet. Switch it on with its own button; Kamerad reconnects automatically. If the camera switches itself off, Kamerad notices within about 10 seconds and shows it as off.
- DJI custom mode names ("Wide", "Zwolnione tempo") are not visible to the app on an Action 4, because the camera does not publish them. The Camera Mode tile shows `C1`–`C5` with the settings instead.

## For developers

Build instructions and code layout: [docs/DEVELOPING.md](docs/DEVELOPING.md).

## License

[MIT](LICENSE). Kamerad is built on Hammerhead's [karoo-ext](https://github.com/hammerheadnav/karoo-ext); see [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

Kamerad is free software and comes without any warranty. You use it at your own risk. To the extent permitted by law, the author is not liable for any damage to your camera, your Karoo or any other device, for lost or missing recordings, or for any other loss caused by using Kamerad.

GoPro and HERO are trademarks of GoPro, Inc. Kamerad is not affiliated with or endorsed by GoPro or Hammerhead.

Built with [Claude](https://claude.com/claude-code).

# Setup Guide: CommaAuto on Android Auto Head Units

**Installing for the first time? Follow [INSTALL.md](INSTALL.md).** This page holds the background: indoor testing, networking options, and running alongside Maps, Waze and Spotify.

---

## 1–3. Install

Building the app, enabling streaming on the comma, and allowing the app in Android Auto are all covered in [INSTALL.md](INSTALL.md).

---

## 4. Test Indoors with Desktop Head Unit (DHU)

You can verify the exact Android Auto head unit UI before plugging into your car:

1. Start the Head Unit Server in Android Auto Developer menu on your phone.
2. Connect the phone via USB and forward port `5277`:
   ```bash
   adb forward tcp:5277 tcp:5277
   ```
3. Launch the Desktop Head Unit emulator installed by Android SDK (`extras;google;auto`):
   ```bash
   $ANDROID_HOME/extras/google/auto/desktop-head-unit
   ```
4. Turn on the [hidden demo mode](INSTALL.md#try-it-without-a-comma) on the phone, then open **CommaAuto** on the DHU launcher (or connect to your comma over Wi-Fi).

---

## 5. Wired vs. Wireless Android Auto Networking

CommaAuto streams H.264 video and cereal telemetry over **local IP** (`webrtcd` on port `5001`), while Android Auto carries screen frames over either USB or the phone's Wi-Fi, normally by joining a network made by the car. Choosing the right Wi-Fi setup avoids wireless conflicts. The app's experimental direct links are described in [ways to connect](LOW_DATA_CONNECTIVITY.md):

| Mode | Recommended Setup | Why It Works | Notes / Tradeoffs |
|---|---|---|---|
| **Wired USB AA + Phone Hotspot** | Enable **Phone Mobile Hotspot** (5 GHz recommended); comma joins phone's hotspot; plug phone into USB AA port | Phone's Wi-Fi AP stays completely dedicated to comma; USB carries Android Auto display | Also charges the phone |
| **Wired USB AA + comma's private network** | Set up [Connect straight to the comma](INSTALL.md#connect-without-the-phones-hotspot) once (experimental, Android 13+); plug phone into USB AA port | Only CommaAuto uses the comma's network; other apps stay on mobile data, and no phone hotspot is needed | The comma can't use home Wi-Fi meanwhile |
| **Wireless AA + Phone Hotspot (STA+AP)** | Enable **Phone Mobile Hotspot** while connected to **Wireless Android Auto** | Many phones can run a hotspot and stay on the car's Wi-Fi at the same time (STA+AP). It depends on the phone, so test it parked | Do **not** try to make the phone join the *comma's* Wi-Fi network while Wireless AA is active: Wireless AA needs the phone's Wi-Fi, so either may drop |
| **Wireless AA + USB cable to the comma** | Allow the [USB cable](LOW_DATA_CONNECTIVITY.md#usb-cable) on the comma once, then plug the phone into the comma's spare USB port and turn on USB tethering (experimental) | Wireless Android Auto keeps the phone's Wi-Fi to itself | Not for wired AA, which needs the phone's USB port |
| **Wireless AA + In-Car Wi-Fi / Tailscale VPN** | Both phone and comma join an in-car LTE hotspot/router or Tailscale mesh (`100.x.y.z`) | Keeps `webrtcd` reachable over an independent LAN or encrypted WireGuard tunnel | Save Tailscale/fixed host in **Saved Hosts** in CommaAuto's companion UI |

### How CommaAuto Handles Wireless AA Under the Hood
- **Smart Interface Prioritization**: `CommaDiscoveryManager` checks SoftAP/Hotspot and tether interfaces (`swlan*`, `ap*`, `wlan1`, `rndis*`) before `wlan0` and automatically excludes Wireless AA Wi-Fi Direct (`p2p*`), cellular (`rmnet*`), and tunnel interfaces from `/24` subnet sweeps so scans never probe the head unit link.
- **Stable Reconnect Monitoring**: Because Android may bring secondary interfaces up/down when Wireless AA starts, `CommaConnectionOrchestrator` registers a `NetworkCallback` without `NET_CAPABILITY_INTERNET`/`NET_CAPABILITY_NOT_VPN` and ignores secondary `onLost()` events as long as the WebRTC DataChannel stays healthy (`DataWatchdog` handles true stalls at `1500ms` / restarts at `4000ms`).
- **Live Diagnostic Readout**: Check **AA Topology** inside the companion app's Connection Card (for example, `Wireless AA + Phone Hotspot (STA+AP on swlan0)` or a warning when `p2p*` is active without a hotspot).

---

## 6. Using CommaAuto Alongside Google Maps / Waze & Spotify (Coolwalk)

Android Auto **Coolwalk** divides the screen into modular tiles by category (`Navigation`, `Media`, `Communication`). CommaAuto declares `androidx.car.app.category.NAVIGATION` in `AndroidManifest.xml`, which shapes how it coexists with Spotify, Google Maps, and Waze:

### 6.1 Running With Spotify (Split-Screen Tile)
- Because **Spotify** is a media app (`MediaBrowserService`) and **CommaAuto** is a navigation-category surface app, **both run side-by-side simultaneously on Coolwalk**.
- Android Auto automatically shrinks CommaAuto's `SurfaceContainer` `visibleArea` when Spotify opens beside it.
- `OpenpilotCanvasRenderer` computes a width-aware `hudScale` and `isCompactTile` mode:
  - Stacks the **Speed Limit sign** cleanly beneath the `MAX` cruise pill when horizontal width is tight.
  - Compacts the top-right telemetry pills, `Detailed` bottom Steering/Lead cards, bottom status bar cells, and torque arc chord width so calibrated 3D path/lane lines and speed never overlap.

### 6.2 Running With Google Maps or Waze
- Android Auto only shows **one `CATEGORY_NAVIGATION` app** in the main map/HUD canvas at a time — two navigation apps cannot render side-by-side in the Coolwalk grid.
- However, you can **keep Google Maps or Waze actively navigating in the background while CommaAuto displays the live openpilot HUD on screen**:
  1. Start your destination route in **Google Maps** or **Waze** on Android Auto (or on your phone).
  2. Switch to **CommaAuto** from the Android Auto launcher dock.
  3. **No Navigation Hijack**: CommaAuto intentionally does **not** call `NavigationManager.navigationStarted()`, so Maps or Waze keeps active turn-by-turn routing focus, continues speaking voice turns through car speakers, and displays Android Auto **Heads-Up Turn Notifications (HUN)** at the top of the screen over CommaAuto!
  4. **Instant App Switching**: `CommaCarSession` keeps your WebRTC stream running in the background (`onCreate`/`onDestroy`, not tore down on `onStop` tab switches), so flipping back and forth between Google Maps / Waze and CommaAuto is instantaneous.
- **Alternative 1 (the comma's own route)**: If your fork has navigation with an active route, CommaAuto draws its turns, lane guidance and optional spoken directions on the HUD. Set the destination on the comma: the app cannot send one, because the streaming script accepts no commands that change the comma.
- **Alternative 2 (Phone/Tablet Dual Screen)**: Leave Google Maps or Waze fullscreen on the car's Android Auto head unit and run CommaAuto on your mounted phone in **Live View** (`Details` 4-card dashboard or floating **Picture-in-Picture** over Maps on the phone).

---

## 7. Head Unit & Companion Controls

### On the Android Auto Head Unit
Adapts to any screen shape: standard, very wide, tall and square, and Coolwalk split-screen tiles. With **Automatic** framing the picture keeps its shape: at most 12% of one side is cut off, and speed, limits and navigation go around it or on its edges. When space runs out, details are hidden first, then the picture gets smaller. Alerts and warnings come before everything else.
- **Top buttons**:
  - **Mark** (star): saves the moment in your events, and in the recording if there is one. Otherwise it also saves the last 20 seconds as a clip, if **Keep the last 20 s ready to save** is on.
  - **Camera**: switches between automatic, road and wide. Automatic uses `wideRoad` below 22 mph (10 m/s) and goes back to `road` above 34 mph (15 m/s).
  - **Setup**: at most six rows per screen, which is Android Auto's limit while driving.
    - **Status**: connection, address and software, with **Reconnect**.
    - **Display**: style, layout, path colour and speed limit sign. **Extra HUD items** holds the sunnypilot parts, time to the car ahead and connection details. **More** holds framing (**Automatic**, **Fill the screen** or **Whole picture**), HUD size (small, normal or large), driver side (left or right, where speed and limits go), night dimming, openpilot version and lead marker. These can only be changed while parked.
    - **Sound and recording**: alert sounds, a test sound (parked only), keeping the last 20 seconds, and Browser view (parked only).
    - **Use km/h**.
    - **Demo mode** and **Demo drive**, only when the [hidden demo mode](INSTALL.md#try-it-without-a-comma) is unlocked. The demo can be stopped at any time, but only started or changed while parked.
- **Side buttons**: **Layout**, **Record**, and **Reconnect** while there is no connection.
- Looking after the comma itself is only possible on the phone.

### On the Companion Phone / Tablet App
> **Beta: not yet tested on a real comma.** This covers the four-tab layout and everything that manages the comma.

- **Drive**: the preview (tap it for Live view), one status line, and `Record`, `Mark` and `Save last 20 s`. Tap the status line for the connection checks. `Live view`, `Details`, `Snapshot` and Browser view are under **⋮**. In Live view, a double tap marks a moment and a swipe changes the layout.
- **Library**: clips, snapshots, trips and events, and where you parked.
- **Device**: whether the comma is streaming, the connection, the access key and saved addresses. Its beta area has the drives on the comma and **Set up and manage**.
- **Settings**: display, sounds, recording, units, privacy, backup and help.
- **Analytics, Event Timeline & Gallery (`TripHistoryActivity` & `RecordingsActivity`)**: View weekly/lifetime stats, 7-trip engagement bar chart, safety event timeline (disengages, blind-spot conflicts, hard brakes, bookmarks) with CSV export, and browse MP4 clips or PNG snapshots (**All / Starred / With events / Snapshots**).

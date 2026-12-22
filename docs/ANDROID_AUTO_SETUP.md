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

CommaAuto streams H.264 video and cereal telemetry over **local IP** (`webrtcd` on port `5001`), while Android Auto carries screen frames over either USB or a dedicated Wi-Fi Direct link (`p2p0`). Choosing the right Wi-Fi setup avoids wireless conflicts:

| Mode | Recommended Setup | Why It Works | Notes / Tradeoffs |
|---|---|---|---|
| **Wired USB AA + Phone Hotspot** | Enable **Phone Mobile Hotspot** (5 GHz recommended); comma joins phone's hotspot; plug phone into USB AA port | Phone's Wi-Fi AP stays completely dedicated to comma; USB carries Android Auto display | Lowest latency, charges phone, works reliably on every Android phone |
| **Wired USB AA + Comma Hotspot** | Enable hotspot on comma; phone joins comma's Wi-Fi (`192.168.43.1`); plug phone into USB AA port | Direct point-to-point Wi-Fi link with zero AP sharing | Phone uses cellular data or offline cached maps if comma lacks internet |
| **Wireless AA + Phone Hotspot (STA+AP)** | Enable **Phone Mobile Hotspot** while connected to **Wireless Android Auto** | Modern phones (Pixel, Samsung S21+, etc.) run SoftAP (`swlan*`/`ap*`) and Wi-Fi Direct P2P (`p2p0`) concurrently via dual-band/STA+AP | Do **not** try to make the phone join the *comma's* Wi-Fi hotspot while Wireless AA is active — Wireless AA needs `wlan0` P2P and will drop either AA or comma |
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
- **Alternative 1 (comma `navd` on HUD)**: Share any pin from **Google Maps -> Share -> CommaAuto** (supports `maps.app.goo.gl` short links and `geo:` URIs) or tap **Navigate** in the companion app to push destinations directly to comma `navd` — CommaAuto renders 3D AR turn chevrons, next-turn banners, lane guidance, and optional spoken phone TTS prompts directly on the HUD.
- **Alternative 2 (Phone/Tablet Dual Screen)**: Leave Google Maps or Waze fullscreen on the car's Android Auto head unit and run CommaAuto on your mounted phone in **Live View** (`Details` 4-card dashboard or floating **Picture-in-Picture** over Maps on the phone).

---

## 7. Head Unit & Companion Controls

### On the Android Auto Head Unit
Adapts to `800x480`, `1280x720`, widescreen head units, and Coolwalk split-screen tiles:
- **Top `ActionStrip` (4 actions)**:
  - `Cam: Auto / Road / Wide` — In `Auto`, switches to `wideRoad` below 22 mph (10 m/s) or in legacy Experimental Mode, and back to `road` above 34 mph (15 m/s).
  - `Demo / Live` (only when the [hidden demo mode](INSTALL.md#try-it-without-a-comma) is unlocked) — Toggle between Demo Simulation Mode and live comma streaming.
  - `Setup` — Driving-safe 3-level hierarchy respecting Android Auto's 6-row cap:
    - **Level 1 (`CommaCarSettingsScreen`, 6 rows)**: Connection status (`REC`/`STALE` tags), Reconnect/Scan, Demo toggle (when unlocked), Camera mode, Display & HUD submenu, Metric/Imperial units.
    - **Level 2 (`CommaCarDisplaySettingsScreen`, 6 rows)**: Path theme, HUD layout (`Full` / `Detailed` / `Minimal`), Speed Limit sign style (`Auto` / `US MUTCD` / `Canada MAX` / `EU Vienna` / `Off`), Video framing (`Fill Screen` / `Full Camera`), Night dimming, `More HUD & Capture…`.
    - **Level 3 (`CommaCarMoreSettingsScreen`, 6 rows)**: openpilot generation (`1.0+` / `Legacy`), Lead indicator (`Chevron` / `Box`), Telemetry pills toggle, **Safety Chimes** toggle, **Record Live Copy** toggle, and **Browser View** LAN HTTP toggle.
  - **`★` Bookmark (4th icon-only action)**: Instantly logs a time-stamped bookmark (and clip marker if recording) with a HUD toast confirmation.
- **Side `MapActionStrip` (4 floating icons)**:
  - **Palette**: Cycles path theme (`1.0 Autospeed`, `Stock Green`, `Sunny Cyan`, `Dragon Rainbow`).
  - **Layout**: Cycles HUD density (`Full` -> `Detailed` -> `Minimal`).
  - **Record (`ic_record`)**: Starts or stops **Live Copy MP4** recording directly on your phone.
  - **Reconnect**: Immediately re-scans LAN interfaces and reconnects to `webrtcd`.
- **Head-Unit Surface Gestures**: Horizontal fling cycles HUD layout; vertical fling **UP** bookmarks a moment; vertical fling **DOWN** cycles camera stream; pinch toggles framing.

### On the Companion Phone / Tablet App
- **Drive Tab & Live View**: Tap the live preview or quick-action buttons (`★ Mark`, `Snapshot`, `Record`, `Live View`, `Details`, `Gallery`, `Browser`, `Navigate`, `Home`/`Work`). Double-tap in `LiveViewActivity` bookmarks a moment and horizontal swipe cycles HUD layout.
- **Connect, Presets & JSON Backup**: Save named comma hosts with optional **auto-failover** (e.g., Tailscale fallback) + `Test Link` `/schema` RTT probe; apply one-tap **HUD Presets** (`Highway`, `Pro`, `Stealth`, `City`), overspeed tolerance (`+0/+5/+10/+15`), 9-section HUD toggles, and full Settings/Hosts/Places JSON Backup & Restore.
- **Analytics, Event Timeline & Gallery (`TripHistoryActivity` & `RecordingsActivity`)**: View weekly/lifetime stats, 7-trip engagement bar chart, safety event timeline (disengages, blind-spot conflicts, hard brakes, bookmarks) with CSV export, and browse MP4 clips or PNG snapshots (**All / Starred / Events / Snaps**).

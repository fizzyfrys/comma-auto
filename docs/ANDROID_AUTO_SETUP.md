# Setup Guide: CommaAuto on Android Auto Head Units

This guide covers building the APK, configuring `webrtcd` on your comma device, enabling Android Auto sideloading on your phone, testing with Google's Desktop Head Unit (DHU), understanding **Wired vs. Wireless Android Auto** networking, and using **CommaAuto alongside Google Maps / Waze and Spotify**.

---

## 1. Build the APK

From the repository root:

```bash
./gradlew assembleDebug
```

Output APK:
```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## 2. Configure openpilot on Your Comma Device

Stock openpilot runs `webrtcd` and `stream_encoderd` only when offroad (`notcar`). To stream live video and telemetry to CommaAuto while driving, enable them onroad on your comma 3 / 3X / 4 (note: many forks such as **dragonpilot**, **sunnypilot**, or **StarPilot** already include a toggle or enable `webrtcd` by default).

### 2.1 Enable `webrtcd` & `stream_encoderd` Onroad

SSH into your comma device and edit `system/manager/process_config.py` (or `selfdrive/manager/process_config.py` depending on openpilot release):

```python
# Change condition from `notcar` to `or_(notcar, only_onroad)`:
PythonProcess("webrtcd", "system.webrtc.webrtcd", or_(notcar, only_onroad)),
NativeProcess("stream_encoderd", "system/loggerd", ["./encoderd", "--stream"], or_(notcar, only_onroad)),
```

> **Note:** On recent openpilot builds, `only_onroad` ensures the streaming encoder runs whenever the car is started so port `5001` answers immediately when CommaAuto connects.

### 2.2 Fix ALSA Audio Device Error (if `POST /stream` returns HTTP 500)

If `webrtcd` raises `OSError: [Errno -9985] Device unavailable` in `pa_linux_alsa.c` when opening the audio input stream, edit `system/webrtc/webrtcd.py` around `add_audio_stream`:

```python
try:
    builder.add_audio_stream(AudioInputStreamTrack() if not debug_mode else AudioStreamTrack())
except OSError:
    pass
```

CommaAuto requests a `recvonly` video transceiver + data channel, so skipping failed audio capture avoids crashing signaling.

Reboot or restart openpilot manager after making these edits. You can confirm `webrtcd` is listening with:

```bash
curl http://localhost:5001/schema
```

---

## 3. Install & Enable Sideloaded Apps in Android Auto

Android Auto hides apps that weren't installed from Google Play until you turn on **Developer settings → Unknown sources**. This is Google's documented path for testing sideloaded car apps. For a full explanation of how the live video reaches the head unit, see **[VIDEO_ON_ANDROID_AUTO.md](VIDEO_ON_ANDROID_AUTO.md)**.

### 3.1 Install the APK

Connect your Android phone to your computer with USB Debugging enabled and run:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or copy the APK to the phone and open it (allow "Install unknown apps" for your file manager).

### 3.2 Enable Android Auto Developer Mode & Unknown Sources

1. On your Android phone, open **Settings -> Connected devices -> Connection preferences -> Android Auto** (or search **Android Auto** in Settings).
2. Scroll down to **Version** and tap it **10 times** until prompted to enable Developer settings -> tap **OK**.
3. Tap the three-dot menu (`⋮`) in the top-right corner -> **Developer settings**.
4. Check **Unknown sources**.
5. Back in Android Auto settings, open **Customize launcher** and make sure **CommaAuto** is checked; reconnect the phone to the car so the launcher refreshes.
6. *(Optional for indoor testing)* Also enable **Start head unit server** from the same three-dot menu if testing with Google's Desktop Head Unit (DHU).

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
4. Open **CommaAuto** on the DHU launcher and toggle **Demo** in the top `ActionStrip` (or connect to your comma over Wi-Fi).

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
  - `Cam: Auto / Road / Wide / Driver` — In `Auto`, switches to `wideRoad` below 22 mph (10 m/s) or in legacy Experimental Mode, and back to `road` above 34 mph (15 m/s).
  - `Demo / Live` — Toggle between Demo Simulation Mode and live comma streaming.
  - `Setup` — Driving-safe 3-level hierarchy respecting Android Auto's 6-row cap:
    - **Level 1 (`CommaCarSettingsScreen`, 6 rows)**: Connection status (`REC`/`STALE` tags), Reconnect/Scan, Demo toggle, Camera mode, Display & HUD submenu, Metric/Imperial units.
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

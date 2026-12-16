# Setup Guide: CommaAuto on Android Auto Head Units

This guide covers building the APK, configuring `webrtcd` on your comma device, enabling Android Auto sideloading on your phone, testing with Google's Desktop Head Unit (DHU), and connecting in your vehicle.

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

CommaAuto only requests a `recvonly` video transceiver + data channel, so skipping failed audio capture avoids crashing signaling.

Reboot or restart openpilot manager after making these edits. You can confirm `webrtcd` is listening with:

```bash
curl http://localhost:5001/schema
```

---

## 3. Install & Enable Sideloaded Apps in Android Auto

Modern Android Auto blocks apps that were not installed via Google Play unless **Developer Mode** + **Unknown sources** are enabled **and** the APK appears to have been installed by Google Play (`com.android.vending`).

### 3.1 Install with Play Store Installer Metadata (Recommended)

Connect your Android phone to your computer with USB Debugging enabled and run:

```bash
adb install -r -i "com.android.vending" app/build/outputs/apk/debug/app-debug.apk
```

If you install directly on the phone without ADB, use an installer utility such as **KingInstaller** or **AAAD** to install the APK with `com.android.vending` as the installer package.

### 3.2 Enable Android Auto Developer Mode & Unknown Sources

1. On your Android phone, open **Settings -> Connected devices -> Connection preferences -> Android Auto** (or search **Android Auto** in Settings).
2. Scroll down to **Version** and tap it **10 times** until prompted to enable Developer settings -> tap **OK**.
3. Tap the three-dot menu (`⋮`) in the top-right corner -> **Developer settings**.
4. Check **Unknown sources**.
5. *(Optional for indoor testing)* Also enable **Start head unit server** from the same three-dot menu if testing with Google's Desktop Head Unit (DHU).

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

## 5. Connect in Your Vehicle

### 5.1 Recommended Network Topology: Phone Hotspot

1. Turn on your Android phone's **Mobile Hotspot** (5 GHz or 2.4 GHz; 5 GHz recommended for lowest video latency).
2. On your comma device (**Settings -> Network -> Wi-Fi**), connect once to your phone's hotspot so it auto-joins whenever you start the car.
3. Plug your phone into the vehicle's **USB Android Auto port** (or connect via Wireless Android Auto if your vehicle supports it).
4. Start the vehicle (or enter Accessory/ON mode). Wait ~15–20 seconds for the comma to join your phone's hotspot.
5. Launch **CommaAuto** on the car's Android Auto screen.

### 5.2 Alternative Network Topology: Comma Wi-Fi Hotspot

1. Enable the Wi-Fi hotspot on your comma device.
2. Join the comma hotspot on your Android phone (`192.168.43.1` or `192.168.5.1` gateway).
3. Connect your phone to Android Auto. CommaAuto probes the active Wi-Fi gateway and ARP table first, so it typically resolves `webrtcd` on port `5001` in under 1 second.

### 5.3 Head Unit & Companion Controls

On the **Android Auto Head Unit** screen (adapts to `800x480`, `1280x720`, and widescreen displays, respecting both `visibleArea` and `stableArea`):
- **Top `ActionStrip`**:
  - `Cam: Auto / Road / Wide / Driver` — In `Auto`, switches to `wideRoad` below 22 mph (10 m/s) or in legacy Experimental Mode, and back to `road` above 34 mph (15 m/s). Selecting `Road`, `Wide`, or `Driver` explicitly streams that camera from `webrtcd`.
  - `Demo / Live` — Switch between Demo Simulation Mode and live comma streaming.
  - `Setup` — Opens the 2-level driving-safe setup flow (`CommaCarSettingsScreen` 6 rows -> `CommaCarDisplaySettingsScreen` 5 rows), staying strictly within Android Auto's 6-row per-screen limit:
    - Primary Setup: Connection status, Reconnect/Scan, Demo toggle, Camera mode, Display & HUD submenu, and Metric/Imperial units.
    - Display & HUD: Path theme, HUD layout (`Full` / `Minimal`), Night dimming (`Off` / `Auto` / `Always`), openpilot generation (`1.0+ Autospeed` / `Legacy 0.9–0.11`), and telemetry badge visibility.
- **Side `MapActionStrip`** (bottom-right floating icons):
  - **Palette icon**: Cycles driving path theme (`1.0 Autospeed`, `Stock Green`, `Sunny Cyan`, `Dragon Rainbow`).
  - **Layout icon**: Toggles HUD density between `Full` (all overlays + status badges + DM/accel telemetry) and `Minimal` (clean road view + core path/lead/speed).
  - **Refresh icon**: Immediately re-scans Wi-Fi and reconnects to `webrtcd`.
- **Tap anywhere on the video surface**: Toggles the top-right telemetry pills (`AUTO 1.0` / `MADS` / `STEER` / `ENGAGED`, `FPS`, device name such as `comma 4`, temperature `°C`), or triggers reconnect when disconnected.

On the **Phone Companion App**:
- Enter a fixed comma IP (e.g., `192.168.43.1`) or leave blank for automatic discovery (cached subnet IP -> gateway/ARP/hotspot probes -> mDNS `_ssh._tcp` -> UDP `5004` -> `/24` subnet scan).
- Configure **Camera**, **Path Theme**, **HUD Layout (`Full` / `Minimal`)**, **Night Dimming (`Off` / `Auto` / `Always`)**, **openpilot Generation (`1.0+ Autospeed` / `Legacy 0.9–0.11`)**, and **Metric units**.
- Switch preview display profile between **800x480 Standard** and **1280x720 Widescreen** and inspect live FPS, telemetry rate (Hz), openpilot mode/generation, DM/thermal/network diagnostics, and the rolling connection log.

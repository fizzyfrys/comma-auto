# CommaAuto

[![Build Android APK](https://github.com/fizzyfrys/comma-auto/actions/workflows/build.yml/badge.svg)](https://github.com/fizzyfrys/comma-auto/actions/workflows/build.yml)

**Native Android Auto head unit UI for openpilot / comma 3 / 3X / 4** — inspired by [CommaView](https://commaview.com) and [RiView / opview](https://github.com/eFiniLan/opview).

CommaAuto turns your Android phone (plugged into USB or Wireless Android Auto) into a live openpilot HUD projection system without modifying your factory head unit or buying an external CarPlay AI box.

---

## Screenshots

### Android Auto Head Unit — Live Road View & HUD
![Android Auto Head Unit Live HUD](docs/screenshots/head-unit-live-hud.png)

### Android Auto Head Unit — openpilot 1.0 Autospeed, Lane Change & Blind-Spot Alert
![Android Auto Head Unit openpilot 1.0 Autospeed](docs/screenshots/head-unit-autospeed-alert.png)

### Companion Phone App — Mirror Preview, Discovery & Diagnostics
<p align="center">
  <img src="docs/screenshots/phone-companion-app.png" width="360" alt="CommaAuto Companion Phone UI" />
</p>

---

## How It Works

1. **Same-LAN Connection (`webrtcd` on port `5001`)**:
   - Your phone connects over local Wi-Fi (either your **phone's mobile hotspot** or the **comma's own Wi-Fi hotspot**) to your comma 3 / 3X / 4 device running **openpilot 1.0+** (or legacy 0.9–0.11, sunnypilot, dragonpilot, StarPilot, CarrotPilot, etc.).
   - CommaAuto negotiates a low-latency **H.264 WebRTC** video stream (`road`, `wideRoad`, or `driver`) and subscribes to openpilot's cereal WebRTC data channel (`carState`, `selfdriveState`, `controlsState`, `carControl`, `modelV2`, `liveCalibration`, `radarState`, `longitudinalPlan`, `driverMonitoringState`, `deviceState`, `roadCameraState`).
2. **Android Auto `SurfaceCallback` Projection**:
   - Registers an `androidx.car.app.CarAppService` (`CATEGORY_NAVIGATION`) with `NavigationTemplate` + `AppManager.setSurfaceCallback(...)`.
   - Draws live decoded camera frames and calibrated 3D road overlays directly onto the vehicle's head unit hardware `Surface` while driving (respecting Android Auto's `visibleArea` and `stableArea` insets so speed, set-speed, DM ring, accel gauge, and alerts never clip behind UI chrome).
3. **openpilot 1.0 Autospeed & Glanceable Automotive HUD**:
   - **openpilot 1.0+ Support**: Understands `1.0+ Autospeed` (standard always-on end-to-end longitudinal speed control where cruise set speed acts as a `MAX` cap with an `AUTO <speed>` planned target pill) alongside a `Legacy 0.9–0.11` toggle for older Experimental Mode branches, **`comma 4` (`mici`)** hardware recognition, `radarState` `present`/`status` lead detection, retuned `Aggressive` / `Standard` / `Relaxed` personalities, and always-on driver sleep/distraction warnings (`driverMonitoringState`).
   - **Calibrated 3D Overlays**: Driving path ribbon (`1.0 Autospeed` accel-reactive, `Stock Green`, `Sunny Cyan`, or `Dragon Rainbow`), 4x lane lines, 2x road edges, and lead vehicle glow + chevron with distance & time-gap (`32m · 1.1s`).
   - **Real-Time Driving Signals**: Rotating steering-wheel engagement indicator, longitudinal acceleration bar (`actuators.accel` / `aEgo`), blind-spot amber edge glow, turn-signal blinker arrows, always-on DM awareness ring, and prioritized center status pills (`CALIBRATING %`, `◀ / ▶ LANE CHANGE`, `STOPPED` / `STOPPING`, `GAS OVERRIDE` / `BRAKE`, `DRIVER CAMERA`).
   - **Community Fork & UX Flexibility**: Detects MADS lateral-only control (`selfdriveStateSP`), SLA / curve speed targets (`longitudinalPlanSP`), and stock ACC lateral-only mode (`carControl`), plus `Full` / `Minimal` HUD layouts, automatic night dimming (`OFF` / `AUTO` / `ALWAYS`), 2-level driving-safe Android Auto setup (`CommaCarSettingsScreen` + `CommaCarDisplaySettingsScreen`), and a 20 Hz **Demo Simulation Mode**.

---

## Project Architecture

```text
comma-auto/
├── app/src/main/java/ai/comma/auto/
│   ├── CommaAutoApp.kt                       # Shared application singleton
│   ├── model/OpenpilotUiState.kt             # Thread-safe UI state, 1.0 Autospeed & fork snapshot model
│   ├── math/CameraProjector.kt               # 3x3 openpilot intrinsics, Euler calibration & 3D->2D projection
│   ├── protocol/CerealJsonAdapter.kt         # Streaming JSON parser (concatenated }{ & NaN handling)
│   ├── webrtc/
│   │   ├── SdpUtils.kt                       # H.264 + RTX SDP payload prioritization
│   │   ├── WebrtcdApiClient.kt               # POST http://<host>:5001/stream & /schema probe
│   │   ├── I420BitmapConverter.kt            # Double-buffered WebRTC I420 -> ARGB_8888 converter
│   │   └── WebRtcStreamClient.kt             # stream-webrtc-android PeerConnection & DataChannel
│   ├── discovery/CommaDiscoveryManager.kt    # Cached IP, mDNS (_ssh._tcp), UDP 5004, gateway/ARP/subnet scan
│   ├── simulation/DemoTelemetrySimulator.kt  # 20 Hz comma 4 & 1.0 Autospeed highway demo generator
│   ├── service/
│   │   ├── CommaSettingsRepository.kt        # SharedPreferences persistence (HUD, Night, Generation, Camera)
│   │   └── CommaConnectionOrchestrator.kt    # Reconnection, NetworkCallback, Auto camera switching
│   ├── render/OpenpilotCanvasRenderer.kt     # Shared HUD renderer (car Surface & phone preview)
│   ├── car/
│   │   ├── CommaCarAppService.kt             # Android Auto CarAppService
│   │   ├── CommaCarSession.kt                # SurfaceCallback, stableArea & car dark-mode binding
│   │   ├── CommaCarScreen.kt                 # NavigationTemplate + ActionStrip + 3-button MapActionStrip
│   │   ├── CommaCarSettingsScreen.kt         # 6-row driving-safe primary Setup ListTemplate
│   │   ├── CommaCarDisplaySettingsScreen.kt  # 5-row driving-safe Display & openpilot Mode ListTemplate
│   │   └── CarSurfaceRenderer.kt             # 30 FPS SurfaceContainer hardware Canvas loop
│   └── ui/
│       ├── LiveHudPreviewView.kt             # Companion live head unit mirror preview
│       └── MainActivity.kt                   # Companion settings, 1.0/HUD toggles & diagnostics log
└── docs/
    ├── ANDROID_AUTO_SETUP.md                 # Full setup, openpilot webrtcd & sideloading guide
    └── screenshots/                          # Rendered Android Auto & phone UI screenshots
```

---

## Build & Verify

Requirements: JDK 17 or 21 and Android SDK (Platform 35, Build Tools 35/36).

```bash
# Build debug APK
./gradlew assembleDebug

# Run unit tests (Cereal parser, 3D projection math, SDP rewriting, Car App templates)
./gradlew testDebugUnitTest

# Run Android Lint
./gradlew lintDebug
```

The compiled APK is written to:
`app/build/outputs/apk/debug/app-debug.apk`

### GitHub Actions CI

Every push to `main`, pull request against `main`, and manual **Actions -> Build Android APK -> Run workflow** dispatch runs unit tests, Android Lint, and builds both `CommaAuto-debug.apk` (ready to sideload) and `CommaAuto-release-unsigned.apk` as downloadable workflow artifacts. Pushing a `v*` tag automatically publishes both APKs to a GitHub Release.

---

## Setup Guide

See **[docs/ANDROID_AUTO_SETUP.md](docs/ANDROID_AUTO_SETUP.md)** for complete instructions covering:
- Enabling `webrtcd` & `stream_encoderd` onroad in openpilot
- Fixing the ALSA audio exception in `webrtcd.py`
- Enabling Android Auto Developer Mode and Play Store installer sideloading (`adb install -r -i "com.android.vending"`)
- Testing with Android Auto Desktop Head Unit (DHU)
- Connecting over Phone Hotspot or Comma Hotspot in your vehicle

# CommaAuto

**Native Android Auto head unit UI for openpilot / comma 3 / 3X / 4** — inspired by [CommaView](https://commaview.com) and [RiView / opview](https://github.com/eFiniLan/opview).

CommaAuto turns your Android phone (plugged into USB or Wireless Android Auto) into a live openpilot HUD projection system without modifying your factory head unit or buying an external CarPlay AI box.

---

## Screenshots

### Android Auto Head Unit — Live Road View & HUD
![Android Auto Head Unit Live HUD](docs/screenshots/head-unit-live-hud.png)

### Android Auto Head Unit — Experimental Mode & Alert Overlay
![Android Auto Head Unit Experimental Mode](docs/screenshots/head-unit-experimental-alert.png)

### Companion Phone App — Mirror Preview, Discovery & Diagnostics
<p align="center">
  <img src="docs/screenshots/phone-companion-app.png" width="360" alt="CommaAuto Companion Phone UI" />
</p>

---

## How It Works

1. **Same-LAN Connection (`webrtcd` on port `5001`)**:
   - Your phone connects over local Wi-Fi (either your **phone's mobile hotspot** or the **comma's own Wi-Fi hotspot**) to your comma device running openpilot (or sunnypilot, dragonpilot, StarPilot, CarrotPilot, etc.).
   - CommaAuto negotiates a low-latency **H.264 WebRTC** video stream (`road` / `wideRoad`) and subscribes to openpilot's cereal WebRTC data channel (`carState`, `selfdriveState`, `controlsState`, `modelV2`, `liveCalibration`, `radarState`, `longitudinalPlan`, `deviceState`, `roadCameraState`).
2. **Android Auto `SurfaceCallback` Projection**:
   - Registers an `androidx.car.app.CarAppService` (`CATEGORY_NAVIGATION`) with `NavigationTemplate` + `AppManager.setSurfaceCallback(...)`.
   - Draws live decoded camera frames and calibrated 3D road overlays directly onto the vehicle's head unit hardware `Surface` while driving (respecting Android Auto's `visibleArea` insets so speed, set-speed, and alerts are never clipped behind buttons).
3. **Glanceable Automotive HUD**:
   - Calibrated 3D driving path ribbon (Stock Green, Sunny Cyan, Dragon Rainbow, or Experimental Mode acceleration gradient).
   - 4x lane lines, 2x road edges, lead vehicle yellow glow + red chevron + distance readout (`32m`).
   - MAX / EXP / TGT cruise set-speed box, centered speed readout (`mph` / `km/h`), engagement border, and severity-colored openpilot alert banners.
   - Built-in **Demo Simulation Mode** (20 Hz synthetic highway telemetry) for indoor previewing and testing without a vehicle.

---

## Project Architecture

```text
comma-auto/
├── app/src/main/java/ai/comma/auto/
│   ├── CommaAutoApp.kt                     # Shared application singleton
│   ├── model/OpenpilotUiState.kt           # Thread-safe UI state & snapshot model
│   ├── math/CameraProjector.kt             # 3x3 openpilot intrinsics, Euler calibration & 3D->2D projection
│   ├── protocol/CerealJsonAdapter.kt       # Streaming JSON parser (concatenated }{ & NaN handling)
│   ├── webrtc/
│   │   ├── SdpUtils.kt                     # H.264 + RTX SDP payload prioritization
│   │   ├── WebrtcdApiClient.kt             # POST http://<host>:5001/stream & /schema probe
│   │   ├── I420BitmapConverter.kt          # Double-buffered WebRTC I420 -> ARGB_8888 converter
│   │   └── WebRtcStreamClient.kt           # stream-webrtc-android PeerConnection & DataChannel
│   ├── discovery/CommaDiscoveryManager.kt  # Cached IP, mDNS (_ssh._tcp), UDP 5004, gateway/ARP/subnet scan
│   ├── simulation/DemoTelemetrySimulator.kt# 20 Hz highway demo generator
│   ├── service/
│   │   ├── CommaSettingsRepository.kt      # SharedPreferences persistence
│   │   └── CommaConnectionOrchestrator.kt  # Reconnection, NetworkCallback, speed-based camera switch
│   ├── render/OpenpilotCanvasRenderer.kt   # Shared HUD renderer (car Surface & phone preview)
│   ├── car/
│   │   ├── CommaCarAppService.kt           # Android Auto CarAppService
│   │   ├── CommaCarSession.kt              # SurfaceCallback & orchestrator lifecycle binding
│   │   ├── CommaCarScreen.kt               # NavigationTemplate + ActionStrip + MapActionStrip
│   │   ├── CommaCarSettingsScreen.kt       # 6-row driving-safe ListTemplate setup screen
│   │   └── CarSurfaceRenderer.kt           # 30 FPS SurfaceContainer hardware Canvas loop
│   └── ui/
│       ├── LiveHudPreviewView.kt           # Companion live head unit mirror preview
│       └── MainActivity.kt                 # Companion settings, discovery & diagnostics log
└── docs/
    ├── ANDROID_AUTO_SETUP.md               # Full setup, openpilot webrtcd & sideloading guide
    └── screenshots/                        # Rendered Android Auto & phone UI screenshots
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

---

## Setup Guide

See **[docs/ANDROID_AUTO_SETUP.md](docs/ANDROID_AUTO_SETUP.md)** for complete instructions covering:
- Enabling `webrtcd` & `stream_encoderd` onroad in openpilot
- Fixing the ALSA audio exception in `webrtcd.py`
- Enabling Android Auto Developer Mode and Play Store installer sideloading (`adb install -r -i "com.android.vending"`)
- Testing with Android Auto Desktop Head Unit (DHU)
- Connecting over Phone Hotspot or Comma Hotspot in your vehicle

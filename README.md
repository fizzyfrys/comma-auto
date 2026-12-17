# CommaAuto

[![Build Android APK](https://github.com/fizzyfrys/comma-auto/actions/workflows/build.yml/badge.svg)](https://github.com/fizzyfrys/comma-auto/actions/workflows/build.yml)

**Native Android Auto head unit UI & companion viewer for openpilot / comma 3 / 3X / 4** — inspired by [CommaView](https://commaview.com) and [RiView](https://github.com/gerrylum/RiView) / [opview](https://github.com/eFiniLan/opview).

CommaAuto turns your Android phone (connected via **USB** or **Wireless Android Auto**) into a low-latency openpilot HUD projection system without modifying your factory head unit or buying a CarPlay AI box. Track implementation status across every feature in **[FEATURE_PARITY.md](FEATURE_PARITY.md)**.

---

## Screenshots

### Android Auto Head Unit — Live Road View & HUD
![Android Auto Head Unit Live HUD](docs/screenshots/head-unit-live-hud.png)

### Android Auto Head Unit — openpilot 1.0 Autospeed, Nav Turn Banner & Blind-Spot Ripples
![Android Auto Head Unit openpilot 1.0 Autospeed](docs/screenshots/head-unit-autospeed-alert.png)

### Android Auto Head Unit — `Detailed` HUD (Lead Box, Torque/LaneGuard Arc & Telemetry Bar)
![Android Auto Head Unit Detailed HUD](docs/screenshots/head-unit-detailed-hud.png)

### Android Auto Coolwalk — Split-Screen Compact Tile Beside Spotify & Google Maps Turn Banner
![Android Auto Coolwalk Split-Screen with Spotify and Google Maps](docs/screenshots/head-unit-coolwalk-spotify.png)

### Live Telemetry Details Dashboard — 4-Card Traces & Mini PiP Camera
![Live Telemetry Details Dashboard](docs/screenshots/phone-details-dashboard.png)

### Companion Phone App — Preview, Quick Actions, AA Topology & Weekly Insights
<p align="center">
  <img src="docs/screenshots/phone-companion-app.png" width="360" alt="CommaAuto Companion Phone UI" />
</p>

---

## How It Works

1. **Same-LAN Discovery & Resilient `webrtcd` Streaming (Port `5001`)**:
   - Discovers your comma 3 / 3X / 4 automatically via cached host, gateway/ARP/`ip neigh`, mDNS (`_ssh._tcp`), UDP `5004`, and prioritized `/24` LAN sweeps (or connect via named **Saved Hosts** such as a Tailscale IP).
   - Negotiates low-latency **H.264 WebRTC** video (`road`, `wideRoad`, `driver`) with automatic `webrtcd` service fallback (`WebrtcdApiClient` maps modern/legacy cereal names and drops unsupported fork services on `KeyError`) and `DataWatchdog` stall detection (`1500ms` stale / `4000ms` exponential-backoff restart) plus 15s takeover handling.
2. **Android Auto `SurfaceCallback` + Coolwalk Split-Screen Projection**:
   - Registers an `androidx.car.app.CarAppService` (`CATEGORY_NAVIGATION`) with `NavigationTemplate` and hardware `SurfaceCallback` projection respecting `visibleArea`, `stableArea`, and compact Coolwalk tiles alongside **Spotify**.
   - **Coexists with Google Maps / Waze**: CommaAuto omits `NavigationManager.navigationStarted()`, so Maps or Waze keeps routing focus, voice instructions, and Heads-Up Turn Notification (HUN) banners on top of CommaAuto, while switching between Maps/Waze and CommaAuto preserves the active WebRTC session.
3. **Glanceable & Detailed openpilot HUD (`Full` / `Detailed` / `Minimal`)**:
   - **openpilot 1.0+ & Forks**: Supports `1.0+ Autospeed` (`MAX` + `AUTO` target pill), `Legacy 0.9–0.11` `EXP` mode, `LONG_ONLY` purple cruise state, `MADS` lateral-only, Rivian angle/torque modes, EVPilot `laneGuard`, `comma 4` (`mici`), and regional speed limit signs (`Auto`, `US MUTCD`, `Canada MAX`, `EU Vienna`, `Off`) + upcoming limit badges + `liveMapDataSP` street tab.
   - **Calibrated 3D Overlays & Driver Safety**: 3D path (`1.0 Autospeed`, `Stock Green`, `Sunny Cyan`, `Dragon Rainbow`), 4x lane lines, 2x road edges, `Chevron` or `Box` lead indicators with radar chip, curved torque/lane-guard arc with road-roll compensation, model confidence ball, 100° rotating DM awareness cone (`visionPolicyState`), blind-spot pulsing ripples, `navInstruction` 3D AR turn chevrons + lane-guidance banner, and `Detailed` Steering/Lead bottom cards + status bar.
4. **Live View, PiP, Details Dashboard, Recording & Browser View**:
   - **Fullscreen Phone/Tablet `LiveViewActivity`**: Keep-screen-on viewer with auto-hiding controls, floating Android **Picture-in-Picture (PiP)** mode, and RiView-style 4-card **`DetailsDashboardView`** (Steering, Live PiP Camera, Longitudinal 10s trace, Lead gap bar, Driver & Road telemetry).
   - **Live Copy MP4 Recording & Clip Gallery**: Record composited HUD + road H.264 MP4 clips (`HudVideoRecorder`) from the car `MapActionStrip`, Live View, or companion app, and manage/star/export them in `RecordingsActivity` with automatic quota pruning (`ClipStore`).
   - **Browser View (`:8088`)**: Stream live MJPEG HUD + `/api/state` JSON over local Wi-Fi to any vehicle browser (e.g., Tesla).
   - **Navigation, Weekly Insights & Vehicle Spot**: Share locations from Google Maps (`ACTION_SEND` / `geo:`, resolving `maps.app.goo.gl`), save Home/Work/favorites, send destinations directly to comma `navd`, enable optional spoken TTS turn prompts (`NavSpeechEngine`), track weekly/lifetime drives (`DriveInsightsRepository`), opt in to Parked Location tracking, and export redacted JSON diagnostics bundles.

---

## Wired vs. Wireless Android Auto

- **Wired USB AA**: Leaves the phone's Wi-Fi completely free for either **Phone Mobile Hotspot** (recommended 5 GHz) or the **comma Wi-Fi Hotspot**.
- **Wireless Android Auto**: Uses `wlan0` Wi-Fi Direct P2P (`p2p0`) for the head unit display, so use **Phone Mobile Hotspot (STA+AP)** on dual-band phones, an in-car router, or **Tailscale VPN** — do not join the comma's hotspot while Wireless AA is running. `CommaDiscoveryManager` prioritizes SoftAP (`swlan*`/`ap*`), excludes `p2p*`/cellular/VPN from `/24` scans, and shows live network status in **AA Topology**. See **[docs/ANDROID_AUTO_SETUP.md](docs/ANDROID_AUTO_SETUP.md)** for details.

---

## Project Architecture

```text
comma-auto/
├── FEATURE_PARITY.md                          # CommaView / RiView / AA wireless & Coolwalk checklist
├── app/src/main/java/ai/comma/auto/
│   ├── CommaAutoApp.kt                        # Shared application singleton
│   ├── model/OpenpilotUiState.kt              # Thread-safe UI snapshot, 10s trace buffers, LONG_ONLY & fork state
│   ├── math/CameraProjector.kt                # 3x3 openpilot intrinsics, scale modes, LeadBox & 3D->2D projection
│   ├── protocol/CerealJsonAdapter.kt          # Streaming JSON parser (navInstruction, laneGuard, visionPolicyState, etc.)
│   ├── webrtc/
│   │   ├── SdpUtils.kt                        # H.264 + RTX SDP payload prioritization
│   │   ├── WebrtcdApiClient.kt                # POST http://<host>:5001/stream with KeyError legacy fallback + /schema
│   │   ├── I420BitmapConverter.kt             # Double-buffered WebRTC I420 -> ARGB_8888 converter
│   │   └── WebRtcStreamClient.kt              # stream-webrtc-android PeerConnection, DataChannel & nav commands
│   ├── discovery/CommaDiscoveryManager.kt     # SoftAP-prioritized LAN discovery, p2p* exclusion & AA topology summary
│   ├── simulation/DemoTelemetrySimulator.kt   # 20 Hz comma 4 demo generator (nav turns, speed limits, torque, laneGuard)
│   ├── service/
│   │   ├── CommaSettingsRepository.kt         # Settings, Saved Hosts, Home/Work/Saved Places & Parked Spot persistence
│   │   ├── DataWatchdog.kt                    # 1500ms stale detection, exponential-backoff reconnect & takeover check
│   │   ├── DriveInsightsRepository.kt         # Weekly/lifetime drive counters, distance & engagement % with ISO rollover
│   │   ├── SharedPlaceParser.kt               # Google Maps / geo: / short-link destination parser
│   │   ├── DiagnosticsBundleBuilder.kt        # Redacted JSON support bundle generator
│   │   ├── NavSpeechEngine.kt                 # Android TTS spoken nav guidance + prompt deduplicator
│   │   └── CommaConnectionOrchestrator.kt     # Shared connection, Wireless-AA NetworkCallback, recorder, browser & auto-cam
│   ├── recording/
│   │   ├── ClipStore.kt                       # MP4 metadata, starring, MediaStore export & storage limit pruning
│   │   └── HudVideoRecorder.kt                # MediaCodec + MediaMuxer live HUD MP4 encoder
│   ├── server/BrowserViewServer.kt            # Local HTTP MJPEG + /api/state server (port 8088)
│   ├── render/OpenpilotCanvasRenderer.kt      # Shared Canvas HUD renderer (AA, Coolwalk, LiveView, PiP, REC, Browser)
│   ├── car/
│   │   ├── CommaCarAppService.kt              # Android Auto CarAppService
│   │   ├── CommaCarSession.kt                 # Persistent SurfaceCallback & dark-mode session (no nav focus hijack)
│   │   ├── CommaCarScreen.kt                  # NavigationTemplate + 3-btn ActionStrip + 4-icon MapActionStrip
│   │   ├── CommaCarSettingsScreen.kt          # 6-row primary Setup ListTemplate
│   │   ├── CommaCarDisplaySettingsScreen.kt   # 6-row Display, Speed Limit Sign, Framing & More submenu
│   │   ├── CommaCarMoreSettingsScreen.kt      # 5-row openpilot Mode, Lead Style, Pills, Live Copy REC & Browser View
│   │   └── CarSurfaceRenderer.kt              # 30 FPS SurfaceContainer hardware Canvas loop
│   └── ui/
│       ├── LiveHudPreviewView.kt              # Companion live head unit mirror & PiP view
│       ├── DetailsDashboardView.kt            # RiView-style 4-card telemetry dashboard + mini PiP camera
│       ├── LiveViewActivity.kt                # Fullscreen Live View + Picture-in-Picture + Details toggle
│       ├── RecordingsActivity.kt              # Live Copy MP4 clip browser, export & share UI
│       └── MainActivity.kt                    # Companion settings, hosts, navigate/places, insights & diagnostics
└── docs/
    ├── ANDROID_AUTO_SETUP.md                  # Full setup, Wireless vs Wired AA & Maps/Waze/Spotify guide
    ├── VIDEO_ON_ANDROID_AUTO.md               # How live video works on AA + step-by-step setup & troubleshooting
    └── screenshots/                           # Rendered Android Auto, Coolwalk & companion phone screenshots
```

---

## Build & Verify

Requirements: JDK 17 or 21 and Android SDK (Platform 35, Build Tools 35/36).

```bash
# Build debug APK
./gradlew assembleDebug

# Run unit tests (Cereal parser, 3D projection, WebRTC fallback, watchdog, discovery, insights, Browser View, Car templates)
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

**Start here:** **[docs/VIDEO_ON_ANDROID_AUTO.md](docs/VIDEO_ON_ANDROID_AUTO.md)** — how the live road-camera video reaches the Android Auto screen (and why Android Auto allows it), plus a step-by-step install, in-car verification checklist, and troubleshooting table.

See **[docs/ANDROID_AUTO_SETUP.md](docs/ANDROID_AUTO_SETUP.md)** for complete instructions covering:
- Enabling `webrtcd` & `stream_encoderd` onroad in openpilot
- Fixing the ALSA audio exception in `webrtcd.py`
- Enabling Android Auto Developer Mode and **Unknown sources** for sideloaded apps
- Testing with Android Auto Desktop Head Unit (DHU)
- **Wired vs. Wireless Android Auto** network topologies
- **Coexisting with Google Maps / Waze & Spotify** on Coolwalk

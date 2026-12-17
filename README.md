# CommaAuto

[![Build Android APK](https://github.com/fizzyfrys/comma-auto/actions/workflows/build.yml/badge.svg)](https://github.com/fizzyfrys/comma-auto/actions/workflows/build.yml)

**Native Android Auto head unit UI & companion viewer for openpilot / comma 3 / 3X / 4** — inspired by [CommaView](https://commaview.com) and [RiView](https://github.com/gerrylum/RiView) / [opview](https://github.com/eFiniLan/opview).

CommaAuto turns your Android phone (connected via **USB** or **Wireless Android Auto**) into a low-latency openpilot HUD projection system without modifying your factory head unit or buying a CarPlay AI box. Track implementation status across every feature in **[FEATURE_PARITY.md](FEATURE_PARITY.md)**.

---

## Screenshots

### Android Auto Head Unit — Live Road View, Compass, Color RTT & Bookmark Star
![Android Auto Head Unit Live HUD](docs/screenshots/head-unit-live-hud.png)

### Android Auto Head Unit — openpilot 1.0 Autospeed, Nav Turn Banner & Blind-Spot Danger
![Android Auto Head Unit openpilot 1.0 Autospeed](docs/screenshots/head-unit-autospeed-alert.png)

### Android Auto Head Unit — `Detailed` HUD (2D G-Force Meter, Live Trip, Compass & Toast)
![Android Auto Head Unit Detailed HUD](docs/screenshots/head-unit-detailed-hud.png)

### Android Auto Head Unit — Night Stealth, Lead Departure Alert & Live Copy Recording
![Android Auto Head Unit Night Stealth Lead Departure](docs/screenshots/head-unit-lead-departure-night.png)

### Android Auto Coolwalk — Split-Screen Compact Tile Beside Spotify & Google Maps Turn Banner
![Android Auto Coolwalk Split-Screen with Spotify and Google Maps](docs/screenshots/head-unit-coolwalk-spotify.png)

### Live Telemetry Details Dashboard — 4-Card Traces, 2D G-Force & Mini PiP Camera
![Live Telemetry Details Dashboard](docs/screenshots/phone-details-dashboard.png)

### Browser View Cockpit v2 — Live MJPEG Stream, Telemetry Sidebar, Event Feed & Controls
![Browser View Cockpit v2](docs/screenshots/browser-view-cockpit.png)

### Companion Phone App & Trip Analytics / Event Timeline
<p align="center">
  <img src="docs/screenshots/phone-companion-app.png" width="350" alt="CommaAuto Companion Phone UI" />
  &nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/phone-trip-analytics.png" width="350" alt="CommaAuto Trip Analytics and Event Timeline" />
</p>

---

## How It Works

1. **Same-LAN Discovery, Host Probe & Auto-Failover (`webrtcd` Port `5001`)**:
   - Discovers your comma 3 / 3X / 4 automatically via cached host, gateway/ARP/`ip neigh`, mDNS (`_ssh._tcp`), UDP `5004`, and prioritized `/24` LAN sweeps — with optional **auto-failover to Saved Hosts** (e.g., Tailscale IPs) and a one-tap **`Test Link`** TCP + HTTP `/schema` latency probe.
   - Negotiates low-latency **H.264 WebRTC** video (`road`, `wideRoad`, `driver`) with automatic `webrtcd` service fallback (`WebrtcdApiClient`), `DataWatchdog` stall detection (`1500ms` stale / `4000ms` backoff restart), 15s takeover pause, and color-graded link quality (`EXCELLENT` / `GOOD` / `FAIR` / `POOR`).
2. **Android Auto `SurfaceCallback` + Coolwalk Split-Screen Projection**:
   - Registers an `androidx.car.app.CarAppService` (`CATEGORY_NAVIGATION`) with `NavigationTemplate`, 4-action `ActionStrip` (Cam, Demo/Live, Setup, and one-tap **★ Bookmark**), 4-icon `MapActionStrip`, and hardware `SurfaceCallback` projection with horizontal flings (`HUD Layout`), vertical flings (`UP` = Bookmark, `DOWN` = Cycle Camera), and pinch scaling.
   - **Coexists with Google Maps / Waze & Spotify**: Omits `NavigationManager.navigationStarted()`, so Maps or Waze keeps routing focus and Heads-Up Turn Notifications (HUN) on Coolwalk while preserving the active WebRTC session.
3. **Glanceable & Detailed openpilot HUD (`Full` / `Detailed` / `Minimal` + One-Tap Presets)**:
   - **One-Tap HUD Presets**: Switch instantly between `Highway Cruise`, `Telemetry Pro`, `Night Stealth`, and `City Wide`, or toggle all 9 sections individually (Road Name, Speed Limit, Torque Arc, Confidence Ball, Nav Guidance, Bottom Status Bar, 2D G-Force Meter, Heading Compass, and Live Trip Strip).
   - **Safety Alerts, Audio Chimes & Lead Departure**: 3D path (`1.0 Autospeed`, `Stock Green`, `Sunny Cyan`, `Dragon Rainbow`), 4x lane lines, 2x road edges, `Chevron`/`Box` lead targets, torque/lane-guard arc with road-roll compensation, rotating DM awareness cone, red blind-spot + blinker conflict danger escalation, configurable overspeed tolerance (`+0`/`+5`/`+10`/`+15`), **Lead Moving** departure chime + pill while stopped, optional tone chimes (`SafetyAudioEngine`), and animated HUD action toasts.
4. **Live View Gestures, Snapshots, Event Timeline, Trip Analytics & Cockpit v2**:
   - **Companion Tabs & Backup**: 4-tab companion (`Drive`, `Connect`, `HUD`, `Drives`) with sticky mirror preview (`800x480`, `1280x720`, `720x688 Coolwalk`), live trip counter, one-tap `★ Mark` + `Snapshot`, `Send Home`/`Send Work`, and full settings/hosts/places JSON **Backup & Restore** (`SettingsBackupCodec`).
   - **Fullscreen `LiveViewActivity`**: Auto-hiding controls, Android **PiP**, double-tap bookmark & swipe HUD cycling, and RiView-style 4-card **`DetailsDashboardView`** with 2D G-Force friction circle, link quality, and live trip rows.
   - **Live Copy MP4 Recording, PNG Snapshots & Gallery (`RecordingsActivity`)**: Auto-record while engaged, auto-star clips on logged safety events, capture single-frame PNG snapshots (`HudSnapshotCapturer`) with export to `Pictures/CommaAuto`, filter by **All / Starred / Events / Snaps**, and tap storage summary to cycle quota (`2–16 GB`).
   - **Trip Analytics & Safety Event Timeline (`TripHistoryActivity`)**: Automatic detection & debounced logging of disengagements, critical alerts, blind-spot conflicts, hard braking, sustained steer saturation, thermal warnings, and bookmarks (`DriveEventDetector`) alongside a 7-trip KPI & engagement chart (`DriveSummaryChartView`), clip timestamp links, and location-redacted CSV export.
   - **Browser View Cockpit v2 (`:8088`)**: Stream live MJPEG video + `/snapshot.jpg` + `/api/state` + `/api/events` + `/api/trips` over local Wi-Fi with a telemetry sidebar, G-force readout, event feed, and remote controls (`POST /api/action`).

---

## Wired vs. Wireless Android Auto

- **Wired USB AA**: Leaves the phone's Wi-Fi completely free for either **Phone Mobile Hotspot** (recommended 5 GHz) or the **comma Wi-Fi Hotspot**.
- **Wireless Android Auto**: Uses `wlan0` Wi-Fi Direct P2P (`p2p0`) for the head unit display, so use **Phone Mobile Hotspot (STA+AP)** on dual-band phones, an in-car router, or **Tailscale VPN** (with Saved-Host Auto-Failover) — do not join the comma's hotspot while Wireless AA is running. `CommaDiscoveryManager` prioritizes SoftAP (`swlan*`/`ap*`), excludes `p2p*`/cellular/VPN from `/24` scans, and shows live network status in **AA Topology**. See **[docs/ANDROID_AUTO_SETUP.md](docs/ANDROID_AUTO_SETUP.md)** for details.

---

## Project Architecture

```text
comma-auto/
├── FEATURE_PARITY.md                          # CommaView / RiView / AA wireless & Coolwalk checklist
├── CONTRIBUTING.md                            # Dev setup, Car App Library row limits & PR guidelines
├── CHANGELOG.md                               # Release notes and unreleased improvements
├── app/src/main/java/ai/comma/auto/
│   ├── CommaAutoApp.kt                        # Shared application singleton
│   ├── model/OpenpilotUiState.kt              # Thread-safe UI snapshot, G-force/RTT buffers, presets & live trip
│   ├── math/CameraProjector.kt                # 3x3 openpilot intrinsics, scale modes, LeadBox & 3D->2D projection
│   ├── protocol/CerealJsonAdapter.kt          # Streaming JSON parser (navInstruction, laneGuard, visionPolicyState, etc.)
│   ├── webrtc/
│   │   ├── SdpUtils.kt                        # H.264 + RTX SDP payload prioritization
│   │   ├── WebrtcdApiClient.kt                # webrtcd /stream fallback + /schema TCP/HTTP latency probe
│   │   ├── I420BitmapConverter.kt             # Triple-buffered YUV scratch pools -> ARGB_8888 converter
│   │   └── WebRtcStreamClient.kt              # PeerConnection, DataChannel, nav commands & RTCP getStats polling
│   ├── discovery/CommaDiscoveryManager.kt     # SoftAP-prioritized LAN discovery, p2p* exclusion & AA topology summary
│   ├── simulation/DemoTelemetrySimulator.kt   # 20 Hz comma 4 demo generator (nav turns, speed limits, G-force, live trip)
│   ├── service/
│   │   ├── CommaSettingsRepository.kt         # Settings, HUD presets, Saved Hosts, Places & Parked Spot persistence
│   │   ├── SettingsBackupCodec.kt             # JSON schema backup export/import for settings, hosts & saved places
│   │   ├── CommaForegroundService.kt          # dataSync foreground service keeping recording & Browser View alive
│   │   ├── DataWatchdog.kt                    # 1500ms stale detection, exponential-backoff reconnect & takeover check
│   │   ├── DriveInsightsRepository.kt         # Weekly/lifetime stats, per-session TripSessionRecord history & CSV export
│   │   ├── DriveEventRepository.kt            # Safety/bookmark event timeline storage & redacted CSV/JSON export
│   │   ├── DriveEventDetector.kt              # Deterministic debounced safety/disengage/thermal/bookmark event detector
│   │   ├── SafetyAudioEngine.kt               # Lead-departure detector & tone chimes (engage, blind-spot, overspeed)
│   │   ├── SharedPlaceParser.kt               # Google Maps / geo: / short-link destination parser
│   │   ├── DiagnosticsBundleBuilder.kt        # Redacted JSON support bundle generator (link quality, presets & stats)
│   │   ├── NavSpeechEngine.kt                 # Android TTS spoken nav guidance, critical alerts & prompt deduplicator
│   │   └── CommaConnectionOrchestrator.kt     # Shared orchestrator: failover, recorder, snapshots, chimes & browser
│   ├── recording/
│   │   ├── ClipStore.kt                       # MP4 metadata, road/event counts, starring, MediaStore & quota pruning
│   │   ├── HudSnapshotCapturer.kt             # Instant PNG snapshot capture + JPEG stream helper + Pictures export
│   │   └── HudVideoRecorder.kt                # MediaCodec + MediaMuxer live HUD MP4 encoder (hardware Canvas path)
│   ├── server/BrowserViewServer.kt            # LAN Cockpit v2 HTTP/MJPEG server (/snapshot.jpg, /api/events, /api/trips)
│   ├── render/OpenpilotCanvasRenderer.kt      # Shared Canvas HUD renderer (Compass, 2D G-force, Live Trip, Toast & PiP)
│   ├── car/
│   │   ├── CommaCarAppService.kt              # Android Auto CarAppService (minCarApiLevel = 2)
│   │   ├── CommaCarSession.kt                 # Persistent SurfaceCallback & dark-mode session (no nav focus hijack)
│   │   ├── CommaCarScreen.kt                  # NavigationTemplate + 4-btn ActionStrip (incl. Bookmark) + MapActionStrip
│   │   ├── CommaCarSettingsScreen.kt          # 6-row primary Setup ListTemplate
│   │   ├── CommaCarDisplaySettingsScreen.kt   # 6-row Display, Speed Limit Sign, Framing & More submenu
│   │   ├── CommaCarMoreSettingsScreen.kt      # 6-row openpilot Mode, Lead Style, Pills, Chimes, REC & Browser View
│   │   └── CarSurfaceRenderer.kt              # 30 FPS hardware Canvas loop + horizontal/vertical flings & pinch zoom
│   └── ui/
│       ├── LiveHudPreviewView.kt              # Companion mirror preview (Standard, Widescreen, Coolwalk Tile, Day/Night)
│       ├── DetailsDashboardView.kt            # RiView-style 4-card dashboard with 2D G-Force circle, Link & Trip rows
│       ├── DriveSummaryChartView.kt           # 7-trip distance & engagement % Canvas analytics chart + 4 KPI badges
│       ├── TripHistoryActivity.kt             # Trip Analytics, filterable Safety Event Timeline & CSV export
│       ├── LiveViewActivity.kt                # Fullscreen Live View, PiP, double-tap bookmark, swipe HUD & Snapshot
│       ├── RecordingsActivity.kt              # MP4 & PNG Snapshot gallery (All/Starred/Events/Snaps + quota cap cycle)
│       └── MainActivity.kt                    # 4-tab companion UI (Drive, Connect, HUD Presets, Drives/Backup)
└── docs/
    ├── ANDROID_AUTO_SETUP.md                  # Full setup, Wireless vs Wired AA & Maps/Waze/Spotify guide
    ├── VIDEO_ON_ANDROID_AUTO.md               # How live video works on AA + step-by-step setup & troubleshooting
    └── screenshots/                           # Rendered Android Auto, Coolwalk, Browser Cockpit & companion PNGs
```

---

## Build & Verify

Requirements: JDK 21, Gradle `9.9.4` (via `./gradlew`), and Android SDK (Platform 36, Build Tools 35/36).

```bash
# Build debug & R8-shrunk release APKs
./gradlew assembleDebug assembleRelease

# Run unit tests (Cereal parser, I420 converter, WebRTC stats, renderer, Browser View, Car templates)
./gradlew testDebugUnitTest

# Run Android Lint (abortOnError enabled)
./gradlew lintDebug
```

The compiled APKs are written to:
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release-unsigned.apk`

### GitHub Actions CI

Every push to `main`, pull request against `main`, and manual **Actions -> Build Android APK -> Run workflow** dispatch runs unit tests, Android Lint, and builds both `CommaAuto-debug.apk` (ready to sideload) and `CommaAuto-release-unsigned.apk` (plus optional signed release APKs when `SIGNING_KEYSTORE_B64` repository secrets are configured) as downloadable workflow artifacts. Pushing a `v*` tag automatically publishes both APKs to a GitHub Release.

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

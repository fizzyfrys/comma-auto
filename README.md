# CommaAuto

**Native Android Auto projection, companion HUD, and local-network cockpit for [openpilot](https://github.com/commaai/openpilot) & [sunnypilot](https://github.com/sunnypilot/sunnypilot).**

Stream live `webrtcd` H.264 video and 20 Hz `cereal` telemetry directly from your comma device onto your factory Android Auto head unit, phone, or car browser — **no AI box, no cloud account, and no internet required.**

[Features](#features) · [sunnypilot](#sunnypilot-support) · [Screenshots](#screenshots) · [Quick Start](#quick-start) · [Architecture](#architecture) · [Build](#build--verification)

<p align="center">
  <img src="docs/screenshots/head-unit-sunnypilot-hud.png" alt="CommaAuto sunnypilot HUD on Android Auto" width="820" />
</p>

---

## Features

### Live HUD & Head-Unit Projection
- **Native Android Auto `NavigationTemplate`** (`minCarApiLevel = 2`) with Coolwalk split-screen tile adaptation alongside Spotify/media.
- **3 HUD layouts** (`Full`, `Detailed`, `Minimal`) and **5 one-tap presets** (`Highway`, `Pro`, `Sunny`, `Stealth`, `City`).
- **12 toggleable HUD sections** including road name tab, regional speed-limit signs (`US` / `CA` / `EU`), torque/lane-guard arc, confidence ball, turn-by-turn nav chevrons, 2D G-force meter, compass, live trip strip, sunnypilot pills, Blendful ribbon, and closing-rate TTC.
- **Automatic speed-based camera switching** (`wideRoad` in town, `road` on highway), and night dimming (`Auto` / `Day` / `Night`).

### sunnypilot Support
Auto-detected whenever sunnypilot broadcasts its custom `cereal` services — zero extra setup required:

| Feature | What CommaAuto Shows & Does | Cereal Source |
|---|---|---|
| **MADS Dual-Axis States** | Distinguishes `MADS` (lat-only active), `MADS · PAUSED`, `MADS · READY`, and full engagement on the header & MAX box | `selfdriveStateSP` / `carControlSP` |
| **Smart Cruise Control (SCC)** | Live `SCC-V <target>` (vision curve) and `SCC-M <target>` (map curve) pills with predicted curve slowdown status | `longitudinalPlanSP.smartCruiseControl` |
| **ICBM** | Displays Intelligent Cruise Button Management state (`preActive` / `holding` / `increasing` / `decreasing`) | `selfdriveStateSP` / `carParamsSP` |
| **Blendful Lane Ribbon** | Variance-weighted 3D cyan centerline ribbon projected onto the road (pulses amber when going around) | `modelDataV2SP` + `modelV2.laneLineStds` |
| **Road-Edge LC Guard** | Priority `◄ EDGE BLOCK ►` warning pill, safety event log, and chime/voice cue when blinking toward a blocked edge | `modelDataV2SP` |
| **Green Light & Lead Depart** | Bright `GREEN LIGHT ▲` alert pill, HUD toast, audio chime, and spoken cue when stopped at lights | `longitudinalPlanSP.e2eAlerts` |
| **Model / Runner / NNLC** | Surfaces active driving model name, runner (`tinygrad`/`snpe`), and Neural Network Lateral Control model across HUD, Details, AA status & Diagnostics | `modelManagerSP`, `carParamsSP` |
| **Fused GPS & Speed Limit** | Uses sunnypilot's fused GPS stream and car-reported speed limit when available | `gpsLocationSP`, `carStateSP` |

### Unique Companion & Safety Features
- **20-Second Rolling Dashcam Loop** — Memory-bounded RAM buffer (~80 JPEG frames / 6 MB) with one-tap `Save last 20 s` export to a starred H.264 MP4 from the phone, Live View, Android Auto, or Browser Cockpit, plus automatic throttled saves on `CRITICAL_ALERT` / `HARD_BRAKE` (marked ☆, and deleted before your own ★ recordings when space runs out).
- **Alert sounds (`Off` / `Warnings only` / `Chimes` / `Spoken`)** — Speaks concise alerts (`"Green light"`, `"Closing fast, 2.4 seconds"`, `"Road edge blocking lane change"`, `"Steering paused"`) via Android TTS alongside critical alerts and turn-by-turn prompts.
- **Live Ride Comfort Score (0–100)** — Deterministic smoothness score (`SMOOTH` / `STEADY` / `FIRM` / `ROUGH`) derived from longitudinal/lateral jerk, steering rate spikes, hard braking, and lateral saturation.
- **Driving Model Showdown** — Ranks openpilot/sunnypilot models side-by-side in **Trip Analytics** and Cockpit v3 by miles driven, assisted %, MADS %, comfort score, and disengagements per 100 mi.
- **Closing-Rate TTC & Standstill Timer** — Shows amber/red `TTC x.xs` directly on lead chevrons/boxes and Detailed pills when closing quickly, plus an intersection wait timer (`STOPPED m:ss`).
- **Pre-Drive Readiness Check** — Live one-line check on the Drive tab covering fork/model, WebRTC link quality, thermals, disk space, calibration, GPS fix, and map speed limits.
- **Opt-In GPX 1.1 Route Breadcrumbs** — Logs color-coded routes (`engaged` / `MADS` / `manual`) **only** when GPS opt-in is enabled, exports `.gpx` files, and wipes all stored routes immediately when toggled off.
- **3-Scenario Offline Demo Simulator** — Preview `Highway 1.0`, `sunnypilot MADS + SCC-V`, and `City Green Light` at 20 Hz with no comma device connected.
- **Browser View Cockpit v3** — Local LAN HTTP/MJPEG dashboard (port `8088`) with sunnypilot/Comfort cards, Model Showdown, offline `<canvas>` GPS route trace, `/api/models`, `/api/routes`, `/api/trip.gpx`, and 13 remote quick actions.

### Android Auto & Phone Companion
- **Fits every car screen**: the picture keeps its shape on ultra-wide, ordinary, square and portrait screens, and speed, limits, alerts and status move around it. HUD size and driver side can be set.
- **Stats only, no video**: a switch for less data and a cooler phone. The app draws the road from the comma's data.
- **Rests the video when the phone is hot**, keeps the stats, and says so on the screen.
- **Trip replay, last 7 days and where openpilot stops most**, worked out on the phone without any map download.
- **Your car**: radar or camera, who controls the gas and brakes, and what that means for the car's own emergency braking.
- **Home screen widget**: comma status, last drive and parked spot. It uses no network and never wakes the phone.
- **Four tabs on the phone** (*Beta: not yet tested on a real comma*):
  - **Drive**: live preview, one status line, `Record`, `Mark` and `Save last 20 s`.
  - **Library**: clips, snapshots, trips and events.
  - **Device**: the connection, and the comma itself.
  - **Settings**: display, sounds, recording, units, privacy, backup and help.
- **Comma management** (*Beta: not yet tested on a real comma*): browse and download drives (sunnypilot with copyparty on), set up streaming over SSH without a computer, see software, storage and temperature, and reboot. The comma itself refuses changes unless the car is off. The app has no way to turn on the driver camera or microphone, or to change any driving setting.
- **Fullscreen Live View & PiP** with `DetailsDashboardView` 4-card telemetry grid, double-tap bookmark, swipe layout cycling, `Snap`, and `Save last 20 s`.
- **Foreground Session Protection** (`CommaForegroundService`) keeps Live Copy MP4 recording and LAN Browser View alive in the background.
- **Privacy-First Local Storage** — Saved-host failover (e.g. Tailscale), `/schema` link latency probe, a backup file for settings, trips, marks and routes, CSV/GPX exports, and redacted diagnostics bundles.

---

## Screenshots

| Live HUD (Android Auto) | sunnypilot HUD (Blendful + SCC-V) |
|---|---|
| ![Live HUD](docs/screenshots/head-unit-live-hud.png) | ![sunnypilot HUD](docs/screenshots/head-unit-sunnypilot-hud.png) |
| **Trip Analytics & Model Showdown** | **Browser Cockpit v3** |
| ![Trip Analytics](docs/screenshots/phone-trip-analytics.png) | ![Browser Cockpit v3](docs/screenshots/browser-view-cockpit.png) |

<details>
<summary><b>More screenshots (Autospeed, Detailed HUD, Coolwalk Split, Night Mode, Details Dashboard, Phone Hub)</b></summary>

| | |
|---|---|
| ![Autospeed Alert](docs/screenshots/head-unit-autospeed-alert.png) | ![Detailed HUD](docs/screenshots/head-unit-detailed-hud.png) |
| ![Coolwalk Split](docs/screenshots/head-unit-coolwalk-spotify.png) | ![Night Lead Departure](docs/screenshots/head-unit-lead-departure-night.png) |
| ![Details Dashboard](docs/screenshots/phone-details-dashboard.png) | ![Phone Companion Hub](docs/screenshots/phone-companion-app.png) |

</details>

---

## Quick Start

**[Step-by-step install guide →](docs/INSTALL.md)**

1. **Install the app** on an Android 10+ phone.
2. **Start streaming on the comma** with one script and scan its QR code to pair. It changes no openpilot files. Experimental: read the guide's safety notes first. *Beta:* the app can also [do this step for you](docs/INSTALL.md#beta-do-step-2-from-the-app).
3. **Connect the two.** The app asks three short questions and guides you: usually over your phone's hotspot. *Experimental:* without a hotspot, over a private network or a USB cable, or only the stats over Bluetooth. [All ways compared](docs/LOW_DATA_CONNECTIVITY.md).
4. **Allow the app in Android Auto** and open it in the car.

No comma to hand? Tap the app title seven times for the [hidden demo mode](docs/INSTALL.md#try-it-without-a-comma).

### Supported Network Topologies

| Topology | How CommaAuto Connects |
|---|---|
| **Shared Wi-Fi or phone hotspot** (default) | Finds the comma by itself, with wired or wireless Android Auto |
| **Straight to the comma + Wired AA** (experimental, Android 13+) | The phone joins the comma's private network, made by the streaming script. No phone hotspot, and other apps stay on mobile data |
| **Phone-made private link** (experimental) | The comma joins a network made by the phone. The alternative for wireless Android Auto, after a parked test |
| **USB cable** (experimental) | The phone's USB tethering, without Wi-Fi between the two. For wireless Android Auto or the phone alone. The script blocks the comma's uploads over the cable |
| **Bluetooth, stats only** (experimental, Android 12+) | Stats without Wi-Fi or a cable between the two, never video. Off until you turn it on with a command on the comma. Only for comma software with Bluetooth, such as sunnypilot master, staging and dev |
| **Wireless AA (STA+AP) + comma** | Monitors active stream with `DataWatchdog` while tolerating secondary interface churn |
| **Tailscale / WireGuard VPN** | Configure a **Saved Host** and enable auto-failover across LAN & VPN |
| **Indoors / No Hardware** | Built-in 20 Hz `DemoTelemetrySimulator` (`Highway 1.0`, `sunnypilot MADS + SCC-V`, `City Green Light`) |

---

## Architecture

<details>
<summary><b>Click to expand module layout</b></summary>

```text
app/src/main/java/ai/comma/auto/
├── bluetooth/    # Experimental stats-only Bluetooth LE client & its signed, encrypted frames
├── car/          # Native Android Auto CarAppService, SurfaceRenderer & 6-row screens
├── device/       # Status check, drive downloads and parked-only SSH actions (beta)
├── discovery/    # Subnet/gateway auto-discovery, AA topology inspector & experimental direct links
├── math/         # 3D-to-2D camera projection & lead chevron/box geometry
├── model/        # OpenpilotUiState, snapshots, sunnypilot structs, presets & enums
├── protocol/     # Streaming cereal JSON adapter (openpilot + sunnypilot *SP msgs)
├── recording/    # Live Copy MP4 recorder, PNG snapshot capturer & 20s RollingClipBuffer
├── render/       # OpenpilotCanvasRenderer (HUD, Blendful ribbon, TTC, status bar)
├── server/       # BrowserViewServer (Cockpit v3 HTTP/MJPEG + /api/models, /routes, .gpx)
├── service/      # Orchestrator, RideComfortScorer, TripRouteStore, Readiness, SafetyAudio
├── simulation/   # 3-scenario 20 Hz DemoTelemetrySimulator
├── ui/           # 4-tab MainActivity, LiveViewActivity, DetailsDashboardView, TripHistory
└── webrtc/       # webrtcd signaling API & PeerConnection stats/data-channel client
```

See [FEATURE_PARITY.md](FEATURE_PARITY.md) for the full feature matrix and [CHANGELOG.md](CHANGELOG.md) for release notes.

</details>

---

## Build & Verification

<details>
<summary><b>Gradle commands & CI requirements</b></summary>

Requires **JDK 17/21** and Android SDK (`compileSdk 36`, `targetSdk 36`, `minSdk 29`).

```bash
# Run unit tests (Robolectric + JUnit)
./gradlew testDebugUnitTest --no-daemon --console=plain

# Run Android Lint (abortOnError = true)
./gradlew lintDebug --no-daemon --console=plain

# Build debug & minified/shrunk release APKs
./gradlew assembleDebug assembleRelease --no-daemon --console=plain

# Regenerate README screenshots
./gradlew testDebugUnitTest --tests "ai.comma.auto.screenshot.ReadmeScreenshotGeneratorTest" --no-daemon --console=plain
```

</details>

---

## Contributing & License

Contributions are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md). Released under the [MIT License](LICENSE).

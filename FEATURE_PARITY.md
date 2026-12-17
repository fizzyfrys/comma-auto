# CommaAuto Feature Parity Checklist

Tracking feature parity of **CommaAuto** (native Android Auto head unit projection + Android companion app) against **[CommaView](https://commaview.com)** (`0.1.0-beta`) and **[RiView](https://github.com/gerrylum/RiView)** (`v0.2.2.1`), plus **Android Auto Wired vs. Wireless** and **Coolwalk / Maps / Waze / Spotify** support.

## Legend
- `[x]` Implemented & unit-tested / verified
- `[~]` Partial / adapted for Android Auto safety or stock `webrtcd` constraints
- `[ ]` Planned / roadmap
- `[–]` Out of scope / platform-restricted (e.g., Android Auto driving-safety restrictions, proprietary CommaView cloud auth, SSH runtime injection)

---

## 1. Connection, Discovery & Protocol Resilience
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Auto-discovery on LAN (`mDNS`, ARP/`ip neigh`, gateway, hotspot, `/24` scan) | Both | Yes | Yes | `CommaDiscoveryManager` checks cached host, gateway/ARP, `_ssh._tcp`, UDP `5004`, and prioritized `/24` sweep |
| [x] | Manual host & port configuration | Both | Display | Yes | Editable in companion app; displayed in car setup |
| [x] | H.264 WebRTC video + cereal DataChannel (`webrtcd` port `5001`) | Both | Yes | Yes | Hardware/software decoding via `WebRtcStreamClient` |
| [x] | Fragmented & concatenated `}{` JSON parsing with `NaN`/`Infinity` sanitization | Both | Yes | Yes | `CerealJsonAdapter` |
| [x] | Dynamic `webrtcd` service fallback (`KeyError` / legacy service names) | RiView | Yes | Yes | `WebrtcdApiClient.postStream` retries up to 16 attempts, mapping `extrinsicsCalibration`/`narrowRoadCameraState`/`vehicleParameters` or dropping fork services |
| [x] | Data channel watchdog (`TELEMETRY PAUSED` + exponential reconnect) | RiView | Yes | Yes | `DataWatchdog` flags stale at `1500ms` and restarts from `4000ms` up to `30000ms` |
| [x] | Multi-comma / saved device profiles | CommaView | Display | Yes | `SavedCommaHost` CRUD via `Saved Hosts` / `Save Host` in `MainActivity` |
| [x] | Graceful takeover disconnect handling | RiView | Yes | Yes | `DataWatchdog.isTakeover` pauses 15s before reconnecting when another viewer connects |
| [x] | Wired USB AA & Wireless AA P2P coexistence | CommaAuto | Yes | Yes | `CommaDiscoveryManager` prioritizes SoftAP (`swlan*`/`ap*`) ahead of `wlan*`, excludes `p2p*`/cellular/VPN from `/24` scans; `NetworkCallback` drops `NET_CAPABILITY_INTERNET`/`NET_CAPABILITY_NOT_VPN` and preserves healthy streams on secondary link churn; surfaces `AA Topology` diagnostic |
| [–] | Guided SSH key pairing & custom device runtime installer | CommaView | N/A | Out of scope | CommaAuto works directly with stock/fork `webrtcd` without installing custom device hooks |

---

## 2. Camera Streams & Video Framing
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | `road`, `wideRoad`, and `driver` camera selection | Both | Yes | Yes | Live switching over DataChannel or reconnect |
| [x] | Speed-based `Auto` camera switching (wide low-speed, road highway) | Both | Yes | Yes | Switches to `wideRoad` below 10 m/s or legacy EXP, `road` above 15 m/s |
| [x] | Video framing toggle (`Fill Screen` vs `Full Camera`) | Both | Yes | Yes | Letterboxed uncropped `Full Camera` vs `Fill Screen` cover with matching 3D `CameraProjector` intrinsics scaling |
| [x] | Streamed camera & calibration aliases (`narrowRoadCameraState`, `extrinsicsCalibration`, `vehicleParameters`) | RiView | Yes | Yes | Supported natively in `CerealJsonAdapter` and `WebrtcdApiClient` |

---

## 3. Core Driving HUD & Overlays
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Calibrated 3D path, 4x lane lines, 2x road edges projection | Both | Yes | Yes | `CameraProjector` with 3x3 intrinsics & Euler calibration (`extrinsicsCalibration` / `liveCalibration`) |
| [x] | Path themes (`1.0 Autospeed`, `Stock Green`, `Sunny Cyan`, `Dragon Rainbow`) | Both | Yes | Yes | Cycleable from Car `MapActionStrip`, Display Settings, and Phone UI |
| [x] | openpilot 1.0+ `MAX` + `AUTO` target speed & legacy `EXP` mode | Both | Yes | Yes | Supports `1.0+ Autospeed` and `Legacy 0.9–0.11` |
| [x] | Engagement status border (Engaged, Override, MADS/Lat-Only) | Both | Yes | Yes | Color-coded full-perimeter glow |
| [x] | `LONG_ONLY` purple engagement border & state | RiView | Yes | Yes | Longitudinal control active without lateral steering (`status == LONG_ONLY`) |
| [x] | Curved steering torque arc + EVPilot `laneGuard` overlay | Both | Yes | Yes | Bottom curved arc with road-roll compensation (`torqueBarValue`) & `carControlSP.laneGuard` ticks/marks |
| [x] | Regional Speed Limit Sign (`US MUTCD`, `Canada MAX`, `EU Vienna`, `Auto`, `Off`) + ahead warning | Both | Yes | Yes | Overspeed tint, offset badge, active/pending styling, upcoming limit chip |
| [x] | Road name tab from `liveMapDataSP` | RiView | Yes | Yes | Top-center hanging pill displaying current street/highway name |
| [x] | Lead indicator style toggle (`Chevron` vs `Box`) + radar badge | Both | Yes | Yes | Perspective-scaled `CameraProjector.buildLeadBox`, distance, time gap, relative speed, and `RADAR` indicator |
| [x] | Driver monitoring rotating awareness cone + Model Confidence Ball | Both | Yes | Yes | 100° head-pose cone (`visionPolicyState`) & smoothed confidence dot from `disengagePredictions` |
| [x] | Turn-signal blinkers, blind-spot edge glow & pulsing inward ripples | RiView | Yes | Yes | Animated inward ripple waves when blind spot is occupied |
| [x] | Severity-colored alerts (Small, Mid, Full, FCW, Sleep Warning) | Both | Yes | Yes | Respects Android Auto `visibleArea`, `stableArea`, and Coolwalk compact mode |
| [x] | `Detailed` HUD layout (Steering & Lead bottom pills + Bottom Status Bar) | RiView | Yes | Yes | `STEER`/`TARGET`/`ACTUAL`, `GAP`/`REL`/`LEAD`, and clock/CPU/MEM/DISK/PWR/Wi-Fi/Calib/Gear bar |
| [x] | Per-section HUD visibility toggles | RiView | N/A | Yes | Toggle road name, speed limit, torque arc, confidence ball, nav guidance, status bar via `HudSectionVisibility` |
| [x] | Night dimming (`Off`, `Auto`, `Always`) synced to head unit dark mode | CommaView | Yes | Yes | Follows `carContext.isDarkMode` or sunset/sunrise schedule |
| [x] | 20 Hz Demo Simulation Mode (no comma required) | CommaAuto | Yes | Yes | Generates synthetic telemetry across speed limits, nav turns, torque, laneGuard, DM pose, and confidence |
| [~] | True speed (`TrueVEgoUI`) & live speed correction offset | RiView | Yes | Yes | Honors `opviewParams` true-speed & offset correction telemetry fields; parameter editing stays on comma device |
| [–] | Fork-specific community overlay pack store & custom UI hook | CommaView | N/A | Out of scope | Requires custom runtime injection on the comma device |

---

## 4. Navigation, Turn-by-Turn & Maps/Waze Coexistence
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Receive `navInstruction` & `navRoute` telemetry from comma `navd` | RiView | Yes | Yes | Next maneuver, distance, remaining distance/ETA, and lane guidance |
| [x] | 3D AR turn chevrons projected on planned road path | Both | Yes | Yes | Animated approach chevrons along planned path before turns/exits |
| [x] | Turn-by-turn banner card with lane guidance arrows | Both | Yes | Yes | Glanceable card on HUD showing maneuver arrow, primary/secondary street, and active lanes |
| [x] | Share place from Google Maps (`ACTION_SEND` / `geo:`) & short-link resolution | Both | N/A | Yes | `SharedPlaceParser` parses coordinates/URLs and resolves `maps.app.goo.gl` redirects on `Dispatchers.IO` |
| [x] | Send / clear `navDestination` over WebRTC DataChannel | Both | N/A | Yes | Transmit or clear destination directly on comma `navd` |
| [x] | Saved Places (`Home`, `Work`, favorites, recents) | Both | N/A | Yes | Quick-send saved destinations in companion `Navigate` dialog |
| [x] | Spoken turn-by-turn voice prompts (Android TTS) | CommaView | Yes (via Phone) | Yes | `NavSpeechEngine` + `NavPromptTracker` speak once per approach (`<=250m`), imminent (`<=60m`), and arrival (`<=35m`) |
| [~] | Google Maps / Waze background routing & Heads-Up Notification coexistence | CommaAuto | Adapted | Yes | Omits `NavigationManager.navigationStarted()` so Google Maps or Waze keeps routing focus, voice prompts, and turn HUN banners atop CommaAuto |
| [~] | Embedded mini-map & Mapbox/Stadia token routing | Both | Limited | Limited | Android Auto `NavigationTemplate` forbids third-party embedded map canvases inside the video surface; `navd` telemetry & destination sending work without external SDK keys |

---

## 5. Telemetry Details & Diagnostics
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | 4-Card Live Telemetry Details View + PiP camera window | RiView | N/A | Yes | `DetailsDashboardView`: Steering, Longitudinal, Lead, Driver & Road cards with 10s dual-trace graphs (`200` samples @ 20 Hz) |
| [x] | Live FPS, telemetry Hz, WebRTC RTT (`ms`), bitrate (`kbps`) & thermal badge | Both | Yes | Yes | Periodic `PeerConnection.getStats()` (`WebRtcStatsParser`) in HUD pills, Details card, Drive tab & Diagnostics |
| [x] | Rolling connection log | Both | Yes (Disconnected) | Yes | Visible on companion Drives tab and disconnected AA surface (with AA network topology hint) |
| [x] | Support Diagnostics Bundle export | CommaView | N/A | Yes | `DiagnosticsBundleBuilder` creates redacted JSON support bundle via `ACTION_SEND` |

---

## 6. Recording, Replays & Clip Gallery
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Live Copy MP4 Recording (`MediaCodec` H.264 + `MediaMuxer`) | Both | Toggle | Yes | `HudVideoRecorder` (`lockHardwareCanvas`) encodes live camera + HUD Canvas directly to local MP4 |
| [x] | Foreground session service for background REC & Browser View | CommaAuto | N/A | Yes | `CommaForegroundService` (`dataSync`) with notification `Stop REC` / `Stop Web` actions |
| [x] | Auto-record Live Copy MP4 while openpilot is engaged | CommaAuto | N/A | Yes | Opt-in toggle starts recording automatically above ~4 mph when engaged and saves cleanly on disconnect |
| [x] | Clip Gallery (`RecordingsActivity`) with async thumbnails, filters & quota bar | Both | N/A | Yes | Async MP4 thumbnails (`MediaMetadataRetriever`), `All` / `Starred` filter tabs, quota `LinearProgressIndicator`, export to `Movies/CommaAuto` |
| [x] | Quick Record toggle from Android Auto `MapActionStrip` & Live View | Both | Yes | Yes | 4th `MapActionStrip` icon + `LiveViewActivity` / `MainActivity` toggle with `REC MM:SS` HUD pill |
| [x] | Auto-prune oldest unstarred clips at configurable storage limit | Both | N/A | Yes | `ClipStore.enforceStorageLimit` protects starred clips |
| [–] | Replay raw comma `rlog`/video segments downloaded via SSH | CommaView | N/A | Out of scope | Requires SSH access & runtime daemon on comma |

---

## 7. Multi-Screen, Coolwalk, Phone/Tablet & Car Browser Experience
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Native Android Auto `CarAppService` (`NavigationTemplate` + `SurfaceCallback`) | CommaAuto | Yes | N/A | Drives factory Android Auto screens without AI boxes (`minCarApiLevel = 2`) |
| [x] | Android Auto surface fling & pinch gestures | CommaAuto | Yes | N/A | Horizontal fling cycles `Full -> Detailed -> Minimal` HUD layout; pinch scale toggles `Fill Screen` / `Full Camera` |
| [x] | Coolwalk split-screen compact tile adaptation (alongside Spotify / media) | CommaAuto | Yes | N/A | Width-aware `hudScale` & `isCompactTile` layout stack Speed Limit below `MAX`, plus `720x688 Coolwalk Tile` preview in companion app |
| [x] | Driving-safe 6-row Android Auto setup hierarchy | CommaAuto | Yes | N/A | 3 levels (`Settings` 6 rows -> `Display` 6 rows -> `More HUD & Capture` 5 rows) respecting Car App limits |
| [x] | 4-Tab Companion UI (`Drive`, `Connect`, `HUD`, `Drives`) | CommaAuto | N/A | Yes | Sticky mirror preview with Day/Night/Auto override, one-tap `Send Home` / `Send Work`, link telemetry & monochrome adaptive icon |
| [x] | Fullscreen immersive phone/tablet `LiveViewActivity` | Both | N/A | Yes | Keep-screen-on landscape/portrait viewer with `DetailsDashboardView` toggle and auto-hiding controls |
| [x] | Android Picture-in-Picture (PiP) floating live HUD mode | RiView | N/A | Yes | Compact floating HUD via `isPipMode` (`onUserLeaveHint()` auto-enters PiP while connected) |
| [x] | Interactive Browser View MJPEG + Remote Action Server | CommaView | Toggle | Yes | `BrowserViewServer` serves live MJPEG, `/api/state` JSON, and `POST /api/action` controls (Camera, HUD Layout, Path Theme, Record) over LAN |
| [x] | Auto-open Live View on connect setting | CommaView | N/A | Yes | Launches fullscreen `LiveViewActivity` once per connection session |
| [–] | YouTube / RTMP 1080p live streaming & cloud account sync | CommaView | N/A | Out of scope | CommaAuto remains local-network-only with zero cloud accounts |

---

## 8. Drive Insights, Vehicle Location & Ecosystem
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Weekly & lifetime drive stats (drives, distance, duration, engagement %) | CommaView | N/A | Yes | Tracked locally in `DriveInsightsRepository` with ISO week rollover |
| [x] | Opt-in Vehicle / Parked Location tracking (`gpsLocationExternal`) | CommaView | N/A | Yes | Saves last parked spot while enabled (`Open Map` via `geo:`); deletes stored coords when turned off and redacts diagnostics |
| [–] | Community driving leaderboard & achievements | CommaView | N/A | Out of scope | Requires central cloud backend |
| [–] | Fork param editor & offline OSM speed-limit tile downloader | Both | N/A | Out of scope | Managed directly on comma device (`webrtcd` bridge) |

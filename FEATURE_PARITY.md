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
| [x] | Multi-comma / saved device profiles | CommaView | Display | Yes | `SavedCommaHost` CRUD via `Saved addresses` / `Save address` in `MainActivity` |
| [x] | Graceful takeover disconnect handling | RiView | Yes | Yes | `DataWatchdog.isTakeover` pauses 15s before reconnecting when another viewer connects |
| [x] | Saved-host auto-failover (e.g., Tailscale fallback) & `Check connection` probe | CommaAuto | Yes | Yes | `resolveTargetHost()` falls back through `SavedCommaHost` entries; `probeWebrtcdWithLatency()` checks TCP+HTTP `/schema` RTT |
| [x] | Wired USB AA & Wireless AA P2P coexistence | CommaAuto | Yes | Yes | `CommaDiscoveryManager` prioritizes SoftAP (`swlan*`/`ap*`) ahead of `wlan*`, excludes `p2p*`/cellular/VPN from `/24` scans; `NetworkCallback` drops `NET_CAPABILITY_INTERNET`/`NET_CAPABILITY_NOT_VPN` and preserves healthy streams on secondary link churn; surfaces `AA Topology` diagnostic |
| [~] | Direct link: the comma's private network or a phone-made Wi-Fi Direct group | CommaAuto | Yes | Yes (experimental) | **Not yet tested in a car.** The streaming script makes the private network; one QR code sets it up. `CarLinkPolicy` allows a link only next to steady Android Auto on a free Wi-Fi radio or during setup; `DirectLinkManager` limits every setup and search, and removes the link if Android Auto drops within two minutes |
| [~] | Guided SSH key pairing & streaming setup | CommaView | N/A | Yes (beta) | **Not yet tested on a real comma.** `CommaControlActivity` makes a key, pins the comma's host key and starts `commaauto_stream.py`; every change is refused unless the comma reports it is parked |
| [~] | Comma status, info, reboot, update check & metric units | CommaAuto | N/A | Yes (beta) | **Not yet tested on a real comma.** `DeviceProbe` checks the known address only; actions are a fixed list in `DeviceAction` |

---

## 2. Camera Streams & Video Framing
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | `road` and `wideRoad` camera selection | Both | Yes | Yes | Live switching over DataChannel or reconnect. `driver` appears only after its owner allows it with a command on the comma |
| [x] | Speed-based `Auto` camera switching (wide low-speed, road highway) | Both | Yes | Yes | Switches to `wideRoad` below 10 m/s or legacy EXP, `road` above 15 m/s |
| [x] | Video framing toggle (`Fill Screen` vs `Full Camera`) | Both | Yes | Yes | Letterboxed uncropped `Full Camera` vs `Fill Screen` cover with matching 3D `CameraProjector` intrinsics scaling |
| [x] | Streamed camera & calibration aliases (`narrowRoadCameraState`, `extrinsicsCalibration`, `vehicleParameters`) | RiView | Yes | Yes | Supported natively in `CerealJsonAdapter` and `WebrtcdApiClient` |

---

## 3. Core Driving HUD & Overlays
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Calibrated 3D path, 4x lane lines, 2x road edges projection | Both | Yes | Yes | `CameraProjector` with 3x3 intrinsics & Euler calibration (`extrinsicsCalibration` / `liveCalibration`) |
| [x] | Path themes (`1.0 Autospeed`, `Stock Green`, `Sunny Cyan`, `Dragon Rainbow`) | Both | Yes | Yes | Cycleable from Car `MapActionStrip`, Display Settings, and Phone UI |
| [x] | One-tap HUD Presets (`Highway Cruise`, `Telemetry Pro`, `Night Stealth`, `City Wide`) | CommaAuto | Yes (`preset` API) | Yes | Bundle layout, theme, lead style, badges & HUD sections for instant switching |
| [x] | openpilot 1.0+ `MAX` + `AUTO` target speed & legacy `EXP` mode | Both | Yes | Yes | Supports `1.0+ Autospeed` and `Legacy 0.9–0.11` |
| [x] | Engagement status border (Engaged, Override, MADS/Lat-Only) | Both | Yes | Yes | Color-coded full-perimeter glow |
| [x] | `LONG_ONLY` purple engagement border & state | RiView | Yes | Yes | Longitudinal control active without lateral steering (`status == LONG_ONLY`) |
| [x] | Curved steering torque arc + EVPilot `laneGuard` overlay | Both | Yes | Yes | Bottom curved arc with road-roll compensation (`torqueBarValue`) & `carControlSP.laneGuard` ticks/marks |
| [x] | Regional Speed Limit Sign (`US MUTCD`, `Canada MAX`, `EU Vienna`, `Auto`, `Off`) + tolerance | Both | Yes | Yes | Configurable `+0 / +5 / +10 / +15` overspeed tolerance, pending/active styling, upcoming limit chip |
| [x] | Road name & GPS heading compass (`liveMapDataSP` + bearing) | Both | Yes | Yes | Top-center hanging pill displaying compass cardinal (`N`–`NW`) + street/highway name |
| [x] | 2D G-Force friction circle meter (`Detailed` HUD & Details view) | CommaAuto | Yes | Yes | 24-sample fading lateral/longitudinal G trail with live magnitude readout |
| [x] | Live Trip strip on `Detailed` HUD | CommaAuto | Yes | Yes | Compact session distance, engagement %, and action toasts (`★ BOOKMARKED`, `SNAP SAVED`) |
| [x] | Lead indicator style toggle (`Chevron` vs `Box`) + radar badge | Both | Yes | Yes | Perspective-scaled `CameraProjector.buildLeadBox`, distance, time gap, relative speed, and `RADAR` indicator |
| [x] | Stopped Lead Departure Alert (`LEAD MOVING ▲` + chime) | CommaAuto | Yes | Yes | `LeadDepartureDetector` alerts when a stopped lead vehicle pulls ahead at a green light |
| [x] | Driver monitoring rotating awareness cone + Model Confidence Ball | Both | Yes | Yes | 100° head-pose cone (`visionPolicyState`) & smoothed confidence dot from `disengagePredictions` |
| [x] | Turn-signal blinkers, blind-spot glow & blinker+blindspot red escalation | RiView | Yes | Yes | Escalates to urgent red edge pulse + `◄ BLIND SPOT ►` pill + chime when turn signal conflicts with occupied blind spot |
| [x] | Severity-colored alerts (Small, Mid, Full, FCW, Sleep Warning) + safety audio chimes | Both | Yes | Yes | Respects Android Auto `visibleArea`/`stableArea`; optional `SafetyAudioEngine` tones & critical TTS |
| [x] | `Detailed` HUD layout (Steering & Lead bottom pills + Bottom Status Bar) | RiView | Yes | Yes | `STEER`/`TARGET`/`ACTUAL`, `GAP`/`REL`/`LEAD`, and clock/CPU/MEM/DISK/PWR/Wi-Fi/Calib/Gear bar |
| [x] | Per-section HUD visibility toggles (9 independent flags) | RiView | N/A | Yes | Toggle road name, speed limit, torque arc, confidence ball, nav guidance, status bar, G-force, compass & trip strip |
| [x] | Night dimming (`Off`, `Auto`, `Always`) synced to head unit dark mode | CommaView | Yes | Yes | Follows `carContext.isDarkMode` or sunset/sunrise schedule |
| [x] | 20 Hz Demo Simulation Mode (no comma required) | CommaAuto | Yes | Yes | Generates synthetic telemetry across speed limits, nav turns, torque, laneGuard, G-force, trip stats & DM pose |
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
| [x] | Spoken turn-by-turn voice prompts & critical safety TTS alerts | CommaView | Yes (via Phone) | Yes | `NavSpeechEngine` speaks once per approach (`<=250m`), imminent (`<=60m`), arrival (`<=35m`) & critical alerts |
| [~] | Google Maps / Waze background routing & Heads-Up Notification coexistence | CommaAuto | Adapted | Yes | Omits `NavigationManager.navigationStarted()` so Google Maps or Waze keeps routing focus, voice prompts, and turn HUN banners atop CommaAuto |
| [~] | Embedded mini-map & Mapbox/Stadia token routing | Both | Limited | Limited | Android Auto `NavigationTemplate` forbids third-party embedded map canvases inside the video surface; `navd` telemetry & destination sending work without external SDK keys |

---

## 5. Telemetry Details, Event Logs & Diagnostics
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | 4-Card Live Telemetry Details View + 2D G-Force Circle + PiP camera window | RiView | N/A | Yes | `DetailsDashboardView`: Steering (incl. 2D G-force circle), Longitudinal, Lead, Driver & Road cards (`LINK`, `TRIP`) |
| [x] | Live FPS, telemetry Hz, WebRTC RTT (`ms`), link quality grade & thermal badge | Both | Yes | Yes | `EXCELLENT`/`GOOD`/`FAIR`/`POOR` grading from `PeerConnection.getStats()` surfaced across HUD, Details, Drive tab & Browser |
| [x] | Automatic Safety Event Detector & Manual Moment Bookmarking | CommaAuto | Yes (`★`) | Yes | Logs disengagements, critical alerts, blind-spot conflicts, hard braking, steer saturation, thermal warnings & manual bookmarks |
| [x] | Trip Analytics & Filterable Event Timeline (`TripHistoryActivity`) + CSV export | CommaAuto | N/A | Yes | `DriveSummaryChartView` 4 KPI cards + 7-trip chart, event filter pills, trip history & location-redacted CSV export |
| [x] | Rolling connection log | Both | Yes (Disconnected) | Yes | Visible in Settings → Help and disconnected AA surface (with AA network topology hint) |
| [x] | Support Diagnostics Bundle export | CommaView | N/A | Yes | `DiagnosticsBundleBuilder` creates redacted JSON support bundle via `ACTION_SEND` |

---

## 6. Recording, Snapshots & Clip Gallery
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Live Copy MP4 Recording (`MediaCodec` H.264 + `MediaMuxer`) | Both | Toggle | Yes | `HudVideoRecorder` (`lockHardwareCanvas`) encodes live camera + HUD Canvas directly to local MP4 with road & event metadata |
| [x] | Instant HUD PNG Snapshots & `Pictures/CommaAuto` export | CommaAuto | Browser | Yes | `HudSnapshotCapturer` captures single-frame PNG overlays and JPEG frames (`/snapshot.jpg`) |
| [x] | Foreground session service for background REC & Browser View | CommaAuto | N/A | Yes | `CommaForegroundService` (`dataSync`) with notification `Stop recording` / `Stop Browser view` actions |
| [x] | Auto-record engaged drives & auto-star clips on logged safety events | CommaAuto | N/A | Yes | Auto-records above ~4 mph when engaged and protects event-tagged clips by starring automatically |
| [x] | Clip & Snapshot Gallery (`RecordingsActivity`) with filters & interactive quota cap | Both | N/A | Yes | Async MP4/PNG thumbnails, **All / Starred / With events / Snapshots** filters, `2–16 GB` storage limit & export/share/delete |
| [x] | Quick Record & Bookmark toggles from Android Auto & Live View | Both | Yes | Yes | AA 4th `★` Bookmark star + `MapActionStrip` REC + `LiveViewActivity` buttons & double-tap |
| [x] | Auto-prune oldest unstarred clips at configurable storage limit | Both | N/A | Yes | `ClipStore.enforceStorageLimit` protects starred clips |
| [~] | Browse & download drives from the comma | CommaView | N/A | Yes (beta) | **Not yet tested on a real comma.** `CommaDrivesActivity` reads sunnypilot's copyparty server, parked only; preview video plays in any video app, no `rlog` replay |

---

## 7. Multi-Screen, Coolwalk, Phone/Tablet & Car Browser Experience
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | Native Android Auto `CarAppService` (`NavigationTemplate` + `SurfaceCallback`) | CommaAuto | Yes | N/A | Drives factory Android Auto screens without AI boxes (`minCarApiLevel = 2`) |
| [–] | Android Auto surface gestures | CommaAuto | Removed | N/A | Android Auto only passes touches on to apps with a Pan button; every gesture has a button or a Setup row instead |
| [x] | Coolwalk split-screen compact tile adaptation (alongside Spotify / media) | CommaAuto | Yes | N/A | Width-aware `hudScale` & `isCompactTile` layout stack Speed Limit below `MAX`, plus `720x688 Coolwalk Tile` preview in companion app |
| [x] | Driving-safe 6-row Android Auto setup hierarchy | CommaAuto | Yes | N/A | 4 levels max (`Settings` 6 -> `Display` 6 -> `sunnypilot & Dashcam` 6 / `More HUD & Capture` 6) respecting Car App limits |
| [x] | 4-tab phone app (`Drive`, `Library`, `Device`, `Settings`) | CommaAuto | N/A | Yes (beta) | One status line with the next step, grouped settings with a pinned preview for display options, 5 styles & 12 HUD toggles |
| [x] | Settings, Saved Hosts & Places JSON Backup / Restore | CommaAuto | N/A | Yes | `SettingsBackupCodec` exports and restores complete app config (incl. v1 `audioSafetyChimes` migration) via clipboard or `ACTION_SEND` |
| [x] | Fullscreen immersive phone/tablet `LiveViewActivity` with touch gestures | Both | N/A | Yes | Keep-screen-on viewer with `DetailsDashboardView` toggle, double-tap bookmark, swipe HUD cycle, `Snap` & `Save 20s` capture |
| [x] | Android Picture-in-Picture (PiP) floating live HUD mode | RiView | N/A | Yes | Compact floating HUD via `isPipMode` (`onUserLeaveHint()` auto-enters PiP while connected) |
| [x] | Browser View Cockpit v3 (MJPEG + sunnypilot + Model Showdown + Route Canvas) | CommaView | Toggle | Yes | `BrowserViewServer` serves live MJPEG, `/snapshot.jpg`, `/api/state`, `/api/events`, `/api/trips`, `/api/models`, `/api/routes`, `/api/trip.gpx`, and 13 actions |
| [x] | Auto-open Live View on connect setting | CommaView | N/A | Yes | Launches fullscreen `LiveViewActivity` once per connection session |
| [–] | YouTube / RTMP 1080p live streaming & cloud account sync | CommaView | N/A | Out of scope | CommaAuto remains local-network-only with zero cloud accounts |

---

## 8. sunnypilot Support, Drive Insights & Unique Features
| Status | Feature | Source | Head Unit | Companion | Notes |
|---|---|---|---|---|---|
| [x] | sunnypilot MADS dual-axis states (`MADS`, `PAUSED`, `READY`) & `ICBM` pill | sunnypilot | Yes | Yes | Parses `selfdriveStateSP` (`carControlSP` fallback) & `carParamsSP` |
| [x] | sunnypilot `SCC-V` / `SCC-M` curve & map speed control pills | sunnypilot | Yes | Yes | Parses `longitudinalPlanSP.smartCruiseControl` with target speed readout |
| [x] | sunnypilot Blendful 3D cyan lane centerline ribbon & `EDGE BLOCK` guard | sunnypilot | Yes | Yes | Variance-weighted centerline from `modelDataV2SP` + `modelV2.laneLineStds` (amber when going around) |
| [x] | sunnypilot `GREEN LIGHT ▲` alert & active model / runner / NNLC status | sunnypilot | Yes | Yes | Parses `e2eAlerts`, `modelManagerSP`, `carParamsSP.neuralNetworkLateralControl` |
| [x] | 20s Rolling Dashcam Loop Buffer (`Save 20s` + event auto-save) | CommaAuto | Yes | Yes | RAM-bounded `RollingClipBuffer` (~80 JPEG frames / 6 MB) flushes to starred H.264 MP4 |
| [x] | Audio Co-Pilot Mode (`Off / Chimes / Voice Co-Pilot` TTS) | CommaAuto | Yes | Yes | Speaks safety cues (`Green light`, `Closing fast`, `Road edge blocking lane change`, `Steering paused`) |
| [x] | Live Ride Comfort Score (`0..100` `SMOOTH`–`ROUGH`) & Closing-Rate TTC | CommaAuto | Yes | Yes | `RideComfortScorer` jerk/braking/steer-rate metric + lead TTC pill & standstill wait timer (`STOPPED m:ss`) |
| [x] | Driving Model Showdown leaderboard & Pre-Drive Readiness Check | CommaAuto | Status | Yes | Ranks models by assisted %, MADS %, comfort, and disengagements/100 mi; `ReadinessEvaluator` checks fork/link/thermal/disk/cal/GPS/mapd |
| [x] | Weekly, lifetime & per-session drive stats (`TripSessionRecord`) | CommaView | N/A | Yes | Tracked locally in `DriveInsightsRepository` with MADS %, Comfort, Model, ISO week rollover & CSV export |
| [x] | Opt-in Vehicle / Parked Location & GPX 1.1 Route Breadcrumbs | CommaAuto | N/A | Yes | `TripRouteStore` records only when GPS opt-in is on, exports GPX 1.1 XML, wipes via `clearAll()` when disabled |
| [x] | 3-Scenario Offline Demo Simulator (`Highway 1.0`, `sunnypilot MADS`, `City Green Light`) | CommaAuto | Yes | Yes | Full 20 Hz preview of openpilot & sunnypilot features with no hardware required |
| [–] | Community driving leaderboard & achievements | CommaView | N/A | Out of scope | Requires central cloud backend |
| [–] | Fork param editor & offline OSM speed-limit tile downloader | Both | N/A | Out of scope | Managed directly on comma device (`webrtcd` bridge) |

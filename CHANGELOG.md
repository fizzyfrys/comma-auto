# Changelog

All notable changes to **CommaAuto** are documented in this file.

## [Unreleased]

### Safety and privacy
- Streaming from the comma now uses `tools/comma/commaauto_stream.py`, which changes no openpilot files. The old instructions (registering `webrtcd` with openpilot while driving) could make openpilot disengage, and on versions with 15 message slots a connected phone could disrupt openpilot's own processes. If you followed them, undo them.
- Phones pair with the comma using an access key or QR code. The driver camera and microphone are off, and can only be turned on with a command on the comma.
- Browser View needs a key. Only the real Android Auto can connect to the app. App data is no longer included in Android cloud backup.

### Added
- **Trip replay.** Tap a trip to see its route drawn on your phone, coloured by who was driving. Press play or drag the slider to follow it, tap an event to jump to it, play the recording of that moment, or open the spot in your maps app. No map is downloaded and nothing is sent anywhere.
- **Last 7 days**, on the Trips screen: drives, distance, how much was assisted, how often openpilot disengaged, and **where openpilot stops most**. It says when the numbers are not complete.
- **Your car**, on the Device tab: whether openpilot uses the car's radar or only the camera, who controls the gas and brakes, from what speed it works, and what that means for the car's own emergency braking. With extra detail for Honda. It remembers the last car, never the VIN. It needs the newest script on the comma.
- **A home screen widget** with the comma's status, your last drive and, if you allow it in Privacy, where you parked. It never wakes the phone.
- **Warnings only**, a new choice for Alert sounds: blind spot, road edge, closing fast, take over and steering paused. Every choice explains what you will hear.
- **One low sound when the app's alerts stop** while you drive, and one when they are back.
- **The video rests when the phone gets very hot**, and the stats go on. The HUD says so, and **Show video** brings it back. Not yet tried on a real drive.
- **Update the script on the comma with one tap**, in Set up and manage. The comma checks the new script first and keeps the old one if the check fails. It works only while the comma reports that the car is off. Not yet tested on a real comma.
- After a drive over the phone's hotspot, a silent reminder says that the hotspot is still on.
- **A full backup file**: settings, trips, marks, routes and your own style. Older backups still restore. It never holds the access key or passwords.
- **The HUD says why openpilot can't be engaged**, such as "DOOR OPEN", "SEATBELT" or "CRUISE OFF", instead of only "STANDBY". This needs Wi-Fi or the cable.
- When sunnypilot waits for you to confirm a new speed limit, the HUD says which button to press, such as "PRESS + FOR 45".
- The app sees by itself whether the comma has an Experimental Mode switch. The openpilot version setting is used only if the comma doesn't tell.
- The trip timeline shows when openpilot stopped by itself, and why. A bookmark made on the comma is also saved in the app.
- After a drive, the Drive tab shows your last drive. Tap it to open your trips.
- **Play a test sound**, in Settings, Sounds on the phone and on the car's Sound screen while parked. A sample also plays when you change Alert sounds.
- The script stops the video and the network stats for the rest of the drive if the comma stays at 90 °C or more. `status` shows this. Bluetooth stats go on.
- **The car view fits every screen shape.** Video framing has a new choice, **Automatic**: the picture keeps its shape, and speed, limits, navigation and status go around it or on its edges. It is the default for new installs. If you already used the app, your framing stays as it was, and the Drive tab offers Automatic once.
- **HUD size** (small, normal, large) and **Driver side** (left, right) in the display settings, and in the car under Setup, Display, More. When space runs out, details are hidden and the picture gets smaller before speed, limits, status or navigation go.
- **A guide, "How do you want to connect?"** It asks at most three questions, recommends one way with the reason, and compares the others. Each way has a setup with one action per step and a check at the end, and remembers where you were. Open it from the first card, from **How to connect** on the Device tab, or when a connection fails.
- **Stats only, no video**, a switch on the Device tab and in the car under Setup, Status. The app then asks for no camera and draws the road from the comma's data. With the newest script the stats also come 5 times a second instead of 20.
- **Experimental, not yet tested on a real comma: connect with a USB cable**, for wireless Android Auto or the phone alone. It uses the phone's USB tethering. The script blocks the comma's own traffic over the cable before it gets an address, so uploads can't use the phone's mobile data. It has to be allowed on the comma first. [How it works](docs/LOW_DATA_CONNECTIVITY.md#usb-cable).
- **Experimental, tested only with a simulated radio: stats over Bluetooth**, never video, with every kind of Android Auto and no hotspot. It has to be turned on with a command on the comma, parked, and works only on versions that have Bluetooth: sunnypilot `master`, `staging` and `dev`, and mvl-boston `sp-honda-dev-202608`. The phone and the comma both prove that they have the access key, everything is encrypted, and the phone can't control anything. [How it works](docs/LOW_DATA_CONNECTIVITY.md#bluetooth).
- The [list of versions](docs/INSTALL.md#which-versions-work) now includes the mvl-boston Honda branches, checked in software only.
- **Experimental, not yet tested in a car: connect without the phone's hotspot.** Under Device, **How to connect**, "Same Wi-Fi" stays the default. There are two direct links:
  - **Connect straight to the comma**, for wired Android Auto (Android 13+). The comma makes a private network with its own random name and password, and the phone joins it for this app only. It can come on with the car. The comma's built-in hotspot isn't used or changed. [How to set it up](docs/INSTALL.md#connect-without-the-phones-hotspot).
  - **Phone makes a private link**, the alternative for wireless Android Auto after a parked test. It uses a random password for each phone instead of one public password.
  - One QR code can hold the access key and the private network. Set up and manage can also turn on the automatic network, and fills in the name and password itself.
  - Setup ends by itself once the link has worked, when the car moves, or after a few minutes. A network that can't be found is searched for only a few times per drive.
  - A link starts only next to steady Android Auto or on the setup screen. The phone never joins the comma while its Wi-Fi is in use.
  - If Android Auto stops within two minutes of a link starting, while it is on or just after, the link is turned off and the app explains it.
- Works with openpilot `release3` and sunnypilot 0.11, which previously rejected every connection.
- Hidden demo mode: tap the app title seven times. Simulated data is always labelled.
- One [install guide](docs/INSTALL.md).
- **Beta, not yet tested on a real comma.** In the new Device tab:
  - A status card shows whether the comma streams, needs a key, or has its files open to the network.
  - Drives on the comma can be browsed and downloaded (sunnypilot with copyparty on, parked).
  - Set up and manage sets up streaming over SSH step by step, pairs the phone, and shows software, storage and temperature. It can also reboot the comma, check for updates and change metric units. The comma refuses every change unless it reports that the car is off.

### Changed
- **Mark also saves the last 20 seconds** when "Keep the last 20 s ready" is on. The separate Save clip button in the car is gone. The app keeps up to 1000 marks, and warnings no longer push them out.
- **A calm waiting screen in the car** says in one line what is going on, such as "Reconnecting…", "No hotspot or Wi-Fi" or "Your comma got hot". The technical log is only on the phone.
- During a phone call only warnings chime and nothing is spoken. "Device temperature high" is said once per drive.
- Set up and manage says why nothing is streaming, and when another openpilot version removed autostart.
- **Chimes and spoken alerts play as navigation guidance.** They lower music while they play, and a phone on silent or vibrate no longer mutes them. Not yet tested in a car.
- Long recordings are saved in parts of 5 minutes, so a crash or an empty battery costs at most the last part. Recording stops cleanly when the phone is almost full, and the HUD says so.
- The storage limit now works while you drive. Recordings the app starred itself (☆) are deleted after unstarred ones, and your own stars (★) are never deleted. Recordings tells you when your own stars fill the limit.
- The distance to the car ahead is shown in feet when you use mph.
- Styles no longer change the camera, so switching style does not interrupt the picture. If you use Night or City, your camera stays as it is now until you change it.
- Less heat and battery use: camera pictures are not converted when nothing shows or records them, and when the comma is off the app scans the whole network only once a minute.
- Removed: Destinations and sharing a place to the app. The comma never accepted them, although the app said they were sent.
- **Beta: the phone app has four new tabs**: Drive, Library, Device and Settings. Connect is now in Device, the HUD options are in Settings under Display, and the demo controls are in Settings under Help.
- The Drive tab shows one status line that says what is wrong and offers the next step. Less used actions are under ⋮. Record, Mark and Save last 20 s need a live or demo picture.
- Android Auto: Mark, Save clip, Camera and Setup at the top; Layout and Record at the side, with Reconnect only when needed. Setup has fewer, clearer screens, and rare settings can only be changed while parked. Swipe and pinch gestures were removed because Android Auto never passed them on.
- Plainer wording, larger touch targets and text, and better contrast on every phone screen. Drawn views and icons have descriptions for screen readers.
- HUD options open a list with the current value marked, instead of changing on each tap. A style shows as "Custom" once you change something in it.
- Deleting a recording or snapshot asks first. The storage limit is picked from a list.
- "Save last 20 s" offers to turn the buffer on when it is off.
- The notification permission is asked for once, when you first record or open Browser view.

### Fixed
- The car's details never reached the phone over Wi-Fi or the cable. The script now sends them, without the VIN.
- A critical alert that began while the app was reconnecting was shown but made no sound.
- A crash or a full phone while saving marks or routes no longer destroys the old file.
- Pressing the gas while driving by hand is no longer shown, announced or counted as engaged.
- No more false "BRAKE!" while openpilot is off, or "Sleep Detected" from a single camera frame.
- Newer openpilot versions no longer always show "AUTO SLOW" and a grey path. Normal mode no longer says "AUTO 1.0", and the AUTO speed shows only when openpilot plans to slow down.
- With automatic camera choice, Experimental Mode no longer keeps the wide camera on at high speed.
- The device temperature warning follows the comma's own limits instead of starting at 85 °C.
- With map-only speed limits in sunnypilot, the speed limit sign and the speed warning use the same limit.
- "MADS · PAUSED" and its spoken cue now appear when sunnypilot pauses steering.
- A loose cable or turning the phone no longer splits a drive: within 2 minutes the same trip and route continue.
- Autostart waits while openpilot is still compiling after an update, instead of giving up until the next reboot. It then starts once the car is off, never in the middle of a drive. `status` says what it is waiting for.
- With autostart, the USB cable's upload block stays in place while autostart waits, is paused or could not start. `status` warns you when the cable is not blocked.
- On openpilot `release3`, the script finds openpilot's data under the name that version uses.
- The script no longer says by mistake that streaming was started with an older version of the file.
- In the car, demo mode can only be started or changed while parked. It can be stopped at any time.
- Trying the built-in styles no longer loses your own HUD setup. Choose Custom to get it back.
- Restoring a backup no longer deletes your routes and parked spot, and never starts the demo.
- **Enter address** in Set up and manage asks for the address right there.
- The car's Status screen updates while it is open, and the car screen says why the connection fails, for example when an access key is needed.
- Speed, turn signals and blind spot warnings stay next to small and medium alerts, also on small and square screens. When the data has stopped, the screen says so even over a full-screen alert.
- On newer versions, a comma with a SIM card may have sent the stream out over mobile data instead of back to the phone. The script now answers on the network the phone came from.
- Screens stay clear of the status bar, navigation bar, camera cutout and keyboard, including on Android 15 and newer.
- Text in the Details view no longer overlaps or runs out of its card.
- On a phone held sideways, the Drive and HUD controls can be reached.
- Lane lines, path and lead marker now line up with the video; turn arrows point the right way.
- A dropped connection in Browser View no longer crashes the app.
- Recording and Browser View continue when the screen is off, and stop after 10 minutes without a comma.
- Drives are no longer split into five-minute trips; long GPS routes are saved in full.
- "Save 20 s" clips play at normal speed.
- The camera switch works; voice alerts say the most serious alert first; old data is marked as not live.
- Android Auto settings no longer use up the limited number of screens allowed while driving.

## Earlier unreleased changes

### Added
- **First-Class sunnypilot Support**: Subscribed to `modelDataV2SP`, `modelManagerSP`, `carParamsSP`, `carStateSP`, and `gpsLocationSP` in `webrtcd` bridge; added MADS dual-axis HUD states (`MADS`, `MADS · PAUSED`, `MADS · READY`), `SCC-V` / `SCC-M` curve speed pills, `ICBM` state pill, **Blendful** variance-weighted 3D cyan lane centerline ribbon (amber when going around), `◄ EDGE BLOCK ►` road-edge lane-change guard, `GREEN LIGHT ▲` e2e alert, active driving model / runner / NNLC display, `HudPreset.SUNNYPILOT`, and dedicated 6-row Android Auto `CommaCarSunnypilotScreen`.
- **20-Second Rolling Dashcam Loop Buffer**: Added RAM-bounded `RollingClipBuffer` (~80 frames @ 4 FPS / 6 MB max) with one-tap `Save 20s` flush to starred H.264 MP4 from Phone Companion, Live View, Android Auto, or Browser Cockpit, plus automatic throttled saves on `CRITICAL_ALERT` / `HARD_BRAKE`.
- **Voice Co-Pilot Audio & Closing-Rate TTC**: Added `AudioCopilotMode` (`Off / Chimes / Voice Co-Pilot`) routing safety cues (`GREEN_LIGHT`, `ROAD_EDGE_BLOCK`, `CLOSING_FAST`, `MADS_PAUSED`, etc.) through `NavSpeechEngine` TTS, closing-rate TTC on lead pills/box and `Detailed` HUD, and standstill wait timer (`STOPPED m:ss`).
- **Live Ride Comfort Score & Driving Model Showdown**: Added pure jerk/steering-rate/braking `RideComfortScorer` (`0..100` `SMOOTH`–`ROUGH`), per-trip MADS/Comfort/Model persistence, `ModelShowdownEntry` leaderboard in `TripHistoryActivity`, and `MDL`/`CMFT` bottom status bar cells.
- **Pre-Drive Readiness Check, Opt-In GPX Routes & 3-Scenario Demo**: Added `ReadinessEvaluator` on the Drive tab, privacy-gated `TripRouteStore` with GPX 1.1 export (wiped immediately when GPS opt-in is disabled), and 3-scenario `DemoTelemetrySimulator` (`Highway 1.0`, `sunnypilot MADS + SCC-V`, `City Green Light`).
- **Browser View Cockpit v3 & README Overhaul**: Added `/api/models`, `/api/routes`, `/api/trip.gpx`, `save_loop` / `scenario` / `audio_mode` / `preset_sunny` actions, sunnypilot/Comfort sidebar cards, and offline `<canvas>` GPS route trace; reorganized `README.md` into a scannable feature-first layout.
- **One-Tap HUD Presets & 12-Section Toggle**: Added instant HUD presets (`Highway Cruise`, `Telemetry Pro`, `SunnyPilot Pro`, `Night Stealth`, `City Wide`), expanded `HudSectionVisibility` to 12 toggles (adding `sunnypilot HUD`, `Blendful Ribbon`, and `Closing-Rate TTC`), and added animated on-screen HUD action toasts.
- **2D G-Force Friction Circle, Heading Compass & Color-Coded Link Quality**: Added a 24-sample lateral/longitudinal G-force meter in `Detailed` HUD and `DetailsDashboardView`, GPS heading cardinal display beside the road tab, and WebRTC link quality grading (`EXCELLENT` / `GOOD` / `FAIR` / `POOR`).
- **Lead Departure Alert, Blind-Spot Danger Escalation & Safety Audio Chimes**: Added `LeadDepartureDetector` (`LEAD MOVING ▲`), red edge-glow + `◄ BLIND SPOT ►` danger conflict warning when blinking into an occupied blind spot, configurable overspeed tolerance (`+0`/`+5`/`+10`/`+15`), optional tone chimes (`SafetyAudioEngine`), and critical spoken alerts (`NavSpeechEngine`).
- **Drive Event Timeline, Trip Analytics & Moment Bookmarking**: Added `DriveEventDetector`, `DriveEventRepository`, `TripSessionRecord` history, `DriveSummaryChartView`, and `TripHistoryActivity` with filter pills and CSV export; added 4th Android Auto ActionStrip `★` bookmark star, AA vertical fling gestures, LiveView double-tap bookmarking, and clip event auto-starring.
- **Instant HUD PNG Snapshots & Enhanced Clip Gallery**: Added `HudSnapshotCapturer` (`Pictures/CommaAuto` export and `/snapshot.jpg`), upgraded `RecordingsActivity` with `All / Starred / Events / Snaps` tabs, clip road/event badges, and tap-to-cycle `2–16 GB` storage limits.
- **Saved-Host Failover, Link Latency Probe & Settings JSON Backup**: Added Saved-Host auto-failover (e.g., Tailscale fallback), `Test Link` `/schema` latency probe (`probeWebrtcdWithLatency`), and `SettingsBackupCodec` JSON export/restore.
- **Browser View Cockpit v2**: Upgraded local HTTP server with collapsible telemetry/G-force/trip/events sidebar, `/snapshot.jpg`, `/api/events`, `/api/trips`, and 9 remote quick-action buttons.
- **Live WebRTC RTCP Link Telemetry**: Periodic `PeerConnection.getStats()` polling surfacing live round-trip latency (`RTT ms`), video bitrate (`kbps`), jitter, and packet loss across the HUD, Details Dashboard, Diagnostics Bundle, and Drive tab.
- **Foreground Session Protection**: Added `CommaForegroundService` (`dataSync` foreground service type) with ongoing notification and **Stop REC** / **Stop Web** actions so Live Copy MP4 recording and LAN Browser View continue reliably when the phone screen locks or moves behind Android Auto.
- **Auto-Record Engaged Drives**: Optional HUD toggle to automatically start Live Copy MP4 recording when engaged above ~4 mph and save cleanly on disconnect.
- **4-Tab Companion UI**: Refactored phone UI into `Drive`, `Connect`, `HUD`, and `Drives` bottom-navigation tabs with sticky mirror preview (`800x480 Standard`, `1280x720 Widescreen`, and `720x688 Coolwalk Tile`), preview **Day / Night / Auto** switcher, one-tap **Send Home** / **Send Work** chips, and live WebRTC link summary.
- **Recordings Gallery Upgrades**: Async MP4 video frame thumbnails (`MediaMetadataRetriever`), **All** / **Starred** filter tabs, and visual storage quota progress bar.
- **Interactive Browser View Controls**: Remote LAN buttons (`POST /api/action`) to cycle camera stream, HUD layout, path theme, or toggle Live Copy recording from a car browser.
- **Android Auto Surface Gestures**: Horizontal fling on the head-unit surface cycles HUD layout (`Full -> Detailed -> Minimal`); pinch scale toggles `Fill Screen` / `Full Camera`.
- **Android Lint & Adaptive Monochrome Icon**: Added themed monochrome adaptive icon, removed redundant overdraw/unused drawables, localized UI strings into `strings.xml`, and enabled `lint.abortOnError = true` plus R8 code/resource shrinking for release builds.
- **Community & CI Setup**: Upgraded Gradle Wrapper to `9.9.4`, AGP to `9.5.3`, `compileSdk`/`targetSdk` `36`, CI JDK 21 + optional release APK signing, Dependabot, MIT `LICENSE`, `CONTRIBUTING.md`, `CHANGELOG.md`, and issue templates.

## [1.0.0] — Initial Feature-Parity Release

### Added
- WebRTC `webrtcd` H.264 video stream + `data` channel `cereal` JSON adapter for openpilot `0.9.x` and `1.0+` / sunnypilot / frogpilot / dragonpilot forks.
- Android Auto `NavigationTemplate` projection surface (`minCarApiLevel = 2`) with Coolwalk split-card adaptation, wireless STA+AP hotspot discovery, and full HUD canvas renderer.
- Phone Live View (PiP), RiView-style 4-card Details Dashboard, Live Copy MP4 recorder, local MJPEG Browser View server, drive insights tracker, parked-car locator, and shared Maps destination forwarder.

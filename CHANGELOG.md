# Changelog

All notable changes to **CommaAuto** are documented in this file.

## [Unreleased]

### Added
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

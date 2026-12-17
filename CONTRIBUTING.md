# Contributing to CommaAuto

Thanks for helping improve CommaAuto for comma / openpilot and Android Auto drivers.

## Development Setup

- **JDK**: Java 21 (configured cleanly with Gradle `9.9.4` and AGP `9.5.3`)
- **Android SDK**: `compileSdk = 36`, `targetSdk = 36`, `minSdk = 29`
- **Build & Verify**:
  ```bash
  ./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon --console=plain
  ```
- **Regenerate README Screenshots**:
  `ReadmeScreenshotGeneratorTest` runs inside `testDebugUnitTest` via Robolectric Native Graphics and updates the PNGs under `docs/screenshots/`. Visually inspect any modified PNG before opening a PR.

## Android Auto & Design Guardrails

- **Car App Library Template Quotas**: Keep `CommaCarSettingsScreen` (`<= 6` rows), `CommaCarDisplaySettingsScreen` (`<= 6` rows), `CommaCarMoreSettingsScreen` (`<= 6` rows), `ActionStrip` (`<= 4` actions), and `MapActionStrip` (`<= 4` actions) within Android Auto host template limits (`minCarApiLevel = 2`).
- **Bitmap Lifecycle Safety**: Never call `.recycle()` explicitly on bitmaps published by `I420BitmapConverter` because `CarSurfaceRenderer`, `HudVideoRecorder`, and `BrowserViewServer` may read a published frame across threads.
- **No Unapproved Network/Auth Proxies**: Keep LAN WebRTC signaling (`webrtcd` on port `5001`) scoped gracefully without adding cleartext traffic for public internet domains (`network_security_config.xml`).
- **Lint Cleanliness**: `lint.abortOnError` is enabled. Use `strings.xml` for user-visible UI labels and string formatting.

## Submitting Pull Requests

1. Fork or branch from `main`.
2. Ensure all unit tests, `lintDebug`, and `assembleRelease` pass locally.
3. Update [CHANGELOG.md](CHANGELOG.md) and [FEATURE_PARITY.md](FEATURE_PARITY.md) when adding user-visible features or openpilot fork protocol fields.

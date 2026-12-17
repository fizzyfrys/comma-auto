# Live Road Video on Android Auto — How It Works & Complete Setup Guide

CommaAuto puts the **live road-camera feed from your comma device** (with the openpilot HUD painted on top) onto your car's Android Auto screen, while you drive. This guide explains:

1. [Why Android Auto normally has "no video"](#1-why-android-auto-normally-has-no-video)
2. [How CommaAuto gets video onto the screen anyway](#2-how-commaauto-gets-video-onto-the-screen)
3. [Step-by-step setup](#3-step-by-step-setup)
4. [Verify it works before you drive](#4-verify-before-you-drive)
5. [Troubleshooting](#5-troubleshooting)
6. [What's verified and what's not guaranteed](#6-whats-verified-and-what-cant-be-guaranteed)

---

## 1. Why Android Auto Normally Has "No Video"

Android Auto is a **projection** system. Your phone renders the whole car UI, encodes it as an H.264 video stream, and sends it over USB or Wi-Fi to the head unit. The car is basically a remote display plus touchscreen.

Third-party apps don't get to draw whatever they want on that display. They're split into categories, and each category gets a fixed set of building blocks:

| App category | What the app can show | Raw pixels? |
|---|---|---|
| Media (Spotify, podcasts) | Host-drawn browse lists + now-playing screen | ❌ |
| Messaging | Notifications + voice reply | ❌ |
| POI / Parking / Charging / IoT / Weather | Host-drawn lists, grids, panes (some with a host-drawn map) | ❌ |
| **Navigation** (Google Maps, Waze, …) | Templates **plus a raw `Surface` to draw the map on** | ✅ |

The "no video" rule falls out of this setup. There's no video-player template, and media apps can only show artwork and text. Most apps simply have no way to put moving images on screen. On top of that, **Google Play review policy** only lets navigation apps use the map surface for navigation-type content.

> [!NOTE]
> Nothing on your phone or in the car scans the pixels to look for "video". The limit comes from **which API you're given** (templates vs. a surface) and from **Play Store review**. There's no runtime video detector.

---

## 2. How CommaAuto Gets Video Onto the Screen

CommaAuto uses the same pipeline Google Maps uses. It doesn't exploit, root, patch or hook anything.

```mermaid
flowchart LR
    A["comma device camera"] -->|"H.264 via webrtcd :5001"| B["WebRtcStreamClient (phone)"]
    B -->|"VideoFrame (I420)"| C["I420BitmapConverter"]
    C -->|"ARGB Bitmap (triple-buffered)"| D["CarSurfaceRenderer"]
    T["cereal telemetry (DataChannel)"] --> D
    D -->|"Canvas: camera + HUD"| E["Android Auto Surface (SurfaceCallback)"]
    E -->|"composited + H.264 encoded by Android Auto"| F["Car head unit"]
```

How each piece works:

1. **It declares itself a navigation app.** [`AndroidManifest.xml`](../app/src/main/AndroidManifest.xml) registers `CommaCarAppService` with `androidx.car.app.category.NAVIGATION` and asks for `androidx.car.app.NAVIGATION_TEMPLATES` + `androidx.car.app.ACCESS_SURFACE`. In practice it is one: it shows the road ahead, lane lines, the planned path, the lead car, speed limits and `navd` turn guidance.
2. **Android Auto gives it a surface.** [`CommaCarSession`](../app/src/main/java/ai/comma/auto/car/CommaCarSession.kt) calls `AppManager.setSurfaceCallback(...)`. The host then passes a `SurfaceContainer` (a real `android.view.Surface`) to [`CarSurfaceRenderer`](../app/src/main/java/ai/comma/auto/car/CarSurfaceRenderer.kt). This is the "map canvas" every navigation app draws on.
3. **It paints camera frames like map tiles.** WebRTC frames from the comma are converted to bitmaps by [`I420BitmapConverter`](../app/src/main/java/ai/comma/auto/webrtc/I420BitmapConverter.kt). `CarSurfaceRenderer` locks a hardware canvas about 30 times a second, draws the latest frame plus the HUD ([`OpenpilotCanvasRenderer`](../app/src/main/java/ai/comma/auto/render/OpenpilotCanvasRenderer.kt)), and posts it. To Android Auto this is just a navigation app redrawing its map.
4. **The host shows it.** [`CommaCarScreen`](../app/src/main/java/ai/comma/auto/car/CommaCarScreen.kt) returns a `NavigationTemplate` (action strip + map action strip). Android Auto lays those buttons over the surface, composites everything, encodes it and sends it to the car, the same way it handles Google Maps.

### So what actually "gets around" the limit?

There's nothing to break at runtime. Navigation apps get raw pixels by design, and Android Auto shows them **while driving** (unlike parked-only categories). The only gates left are about **distribution**:

| Gate | Applies to CommaAuto? | How it's handled |
|---|---|---|
| Play Store review ("nav surface must be navigation") | Only if you publish to Play | CommaAuto is **sideloaded**, not published |
| Android Auto hides non-Play apps | **Yes** | Turn on **Unknown sources** in Android Auto's built-in Developer settings (Google's own documented path for testing sideloaded car apps) |
| Driving restrictions on templates (list length, refresh limits) | Yes, for menus only | Menus stay within the 6-row cap; drawing on the surface has no refresh limit |

---

## 3. Step-by-Step Setup

### What you need
- A comma 3 / 3X / 4 running openpilot (or a fork) with **`webrtcd` + `stream_encoderd` running onroad**
- An Android phone on **Android 10 (API 29) or newer** with the Android Auto app
- A car or aftermarket head unit with Android Auto (wired or wireless)

### Step 1: Turn on onroad streaming on the comma
Stock openpilot only runs the streaming services when offroad. SSH into the comma and follow **[ANDROID_AUTO_SETUP.md §2](ANDROID_AUTO_SETUP.md#2-configure-openpilot-on-your-comma-device)**: change `webrtcd` and `stream_encoderd` to `or_(notcar, only_onroad)`, and apply the ALSA audio fix if `POST /stream` returns 500. Check it with:

```bash
curl http://localhost:5001/schema   # run on the comma; must answer
```

### Step 2: Get the APK
- **Build it:** `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`
- **Or download it:** GitHub → *Actions* → latest **Build Android APK** run → *Artifacts*.

### Step 3: Install it on the phone
With USB debugging on:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
Or copy the APK to the phone and open it. You'll need to allow "Install unknown apps" for your file manager.

### Step 4: Allow sideloaded apps in Android Auto
1. Phone **Settings → Connected devices → Connection preferences → Android Auto** (or search "Android Auto").
2. Scroll to **Version** and tap it **10 times**, then confirm the Developer settings prompt.
3. **⋮ → Developer settings →** check **Unknown sources**.
4. Back in Android Auto settings: **Customize launcher** → make sure **CommaAuto** is checked.
5. If the car is already connected, **unplug and reconnect** (or toggle wireless AA) so the launcher refreshes.

### Step 5: Connect the phone and the comma on the same network
Pick one setup (full details and tradeoffs are in [ANDROID_AUTO_SETUP.md §5](ANDROID_AUTO_SETUP.md#5-wired-vs-wireless-android-auto-networking)):

| Your Android Auto | Best setup |
|---|---|
| Wired (USB) | Phone **hotspot** on (5 GHz), comma joins it |
| Wireless | Phone **hotspot** on (needs a phone that can run hotspot and Wi-Fi Direct together, which most 2021+ phones can), comma joins it |
| Either | Both on an in-car LTE router, or Tailscale (save the `100.x` IP under **Saved Hosts**) |

> [!WARNING]
> On **wireless** Android Auto, don't join the phone to the *comma's* hotspot. Wireless AA needs the phone's Wi-Fi radio for its own link, and you'll lose either Android Auto or the comma.

### Step 6: Open it in the car
1. Start the car and let Android Auto connect.
2. Tap **CommaAuto** in the Android Auto launcher.
3. It finds the comma on its own (or uses your saved host) and starts streaming. The road view should show up within a few seconds of the comma going onroad.

---

## 4. Verify Before You Drive

### 4a. At your desk with Google's Desktop Head Unit (no car needed)
1. Android Auto **⋮ → Start head unit server**.
2. `adb forward tcp:5277 tcp:5277`
3. Run `$ANDROID_HOME/extras/google/auto/desktop-head-unit`
4. Open CommaAuto and tap **Demo** to confirm the surface renders. Then tap **Live** with the comma on the same network and confirm real video.

### 4b. In the car, parked, ignition on
Check each item:

- [ ] CommaAuto shows up in the Android Auto launcher
- [ ] The road camera fills the screen (with **Video framing → Fill Screen**) and HUD lines line up with the lanes
- [ ] The video FPS pill reads about **15–20 fps** (turn it on with **Setup → Display & HUD → More → Telemetry pills**)
- [ ] Tapping **Reconnect** in the side strip brings video back within about 5 s
- [ ] Switching to Google Maps or Spotify and back resumes video right away
- [ ] Opening Spotify in split-screen (Coolwalk) shrinks the HUD to fit the tile

If every box is checked, the setup works in your car.

---

## 5. Troubleshooting

| Symptom | Likely cause | Fix |
|---|---|---|
| CommaAuto **not in the launcher** | Unknown sources is off, or the launcher hasn't refreshed | Step 4 again; check **Customize launcher**; reconnect the phone; as a last resort, clear the Android Auto app's cache |
| App shows but **only a dark screen with "Discovering…"** | Phone can't reach the comma | Check that both are on the same network (Step 5); enter the comma IP manually under **Saved Hosts** |
| **HUD and telemetry work, but no camera image** | `stream_encoderd` isn't running onroad | Redo Step 1; check `curl :5001/schema` while onroad |
| `POST /stream` **HTTP 500** in the companion log | ALSA audio device error in `webrtcd` | Apply the audio `try/except` fix in [ANDROID_AUTO_SETUP.md §2.2](ANDROID_AUTO_SETUP.md#22-fix-alsa-audio-device-error-if-post-stream-returns-http-500) |
| Video drops when **wireless** AA connects | Phone joined the comma's Wi-Fi | Use the phone's hotspot instead (Step 5) |
| "Another viewer took over" | comma connect / another phone is streaming | Close the other viewer; CommaAuto retries after 15 s |
| Video is choppy (under 10 fps) | Weak 2.4 GHz hotspot or an older phone | Switch the hotspot to 5 GHz; use **Cam: Road** instead of Wide |
| App closes or restarts on the head unit | Please report it | Grab `adb logcat -s CarSurfaceRenderer AndroidRuntime` and open a GitHub issue |

---

## 6. What's Verified and What Can't Be Guaranteed

**Verified in this repository:**
- Builds, unit tests and Android lint pass (`./gradlew assembleDebug testDebugUnitTest lintDebug`). The same command runs in CI.
- The head-unit render path is protected against crashes:
  - Frames are **triple-buffered**, so the decoder never writes into a frame the head unit is drawing.
  - Bitmaps are **never recycled** while another thread (head unit, recorder, browser view) may still hold them.
  - The previous frame is unpublished **before** WebRTC is torn down on Reconnect, Demo toggle or a network change.
  - Each head-unit frame is wrapped in a try/catch, and the render loop has a coroutine exception handler that restarts it. One bad frame can no longer crash the app and drop the Android Auto session.
- The manifest declares `minCarApiLevel=2`, which matches the APIs actually used (map action strip, stable area).

**Outside this app's control:**
- **Google policy changes.** A future Android Auto update could change how sideloaded apps or navigation surfaces work. Nothing like that exists today, but no third-party app can rule it out.
- **Your specific car or head unit.** Some OEM firmware adds its own limits. Test with the checklist in [§4b](#4b-in-the-car-parked-ignition-on) once.
- **Your network.** Video is only as good as the Wi-Fi link between phone and comma.
- **Local law.** Many places have rules about screens showing video to the driver. Camera and navigation-type displays are often exempt, but check yours.

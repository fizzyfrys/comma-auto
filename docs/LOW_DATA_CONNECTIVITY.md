# Low-Data & Zero-Hotspot Connectivity Options

Streaming live road video from your comma 3 / 3X / 4 to CommaAuto **uses 0 bytes of carrier Mobile Hotspot data** — local LAN packets stay between your phone and comma over Wi-Fi. What actually drains a limited hotspot plan is openpilot treating your phone hotspot like home Wi-Fi and uploading gigabytes of driving logs (`qlog`, `qcamera`, `rlog`/`hevc`) over cellular.

CommaAuto now supports multiple connectivity strategies so you can pick the cleanest fit for your phone, car, and data plan:

| Option | Hotspot Data | Extra Hardware | Wired AA | Wireless AA | Built Into CommaAuto |
|---|---|---|---|---|---|
| **1. Wi-Fi Direct Virtual AP** | **0 MB** *(no hotspot)* | None | Yes | Depends on HU (`wlan0` vs `p2p0`) | `ConnectivityMode.WIFI_DIRECT_AP` + [`WifiDirectGroupController`](../app/src/main/java/ai/comma/auto/discovery/WifiDirectGroupController.kt) |
| **2. Air-Gapped Phone Hotspot** | **0 MB** *(needs hotspot toggle)* | None | Yes | Yes *(STA+AP phones)* | Ready today (`nmcli` rule below) |
| **3. App-Scoped Comma AP** | **0 MB** *(no hotspot)* | None | Yes | Rare *(STA/STA phones)* | `ConnectivityMode.COMMA_AP_SCOPED` |
| **4. Shared 5 GHz AP (`aa-proxy-rs`)** | **0 MB** *(no hotspot)* | ~\$15–\$25 Pi Zero 2 W | Replaces it | **Yes (every phone)** | Ready today (auto-discovered on `wlan0`) |
| **5. Aux USB-C Ethernet** | **0 MB** *(no Wi-Fi)* | ~\$20 cable / hub | No | **Yes (sub-1 ms)** | Ready today (`rndis*`/`ncm*`/`eth*` prioritized) |
| **6. Android AI Box on Comma AP** | **0 MB** *(no phone)* | ~\$120–\$200 | Replaces AA | Replaces AA | Run `LiveViewActivity` fullscreen |
| **7. Telemetry-Only (No-Video) HUD** | **~30–50 MB/hr** *(Tailscale)* | None | Yes | **Yes** | `CommaSettings.telemetryOnly` (`cameras: []`) |

---

## Option 1: Built-In Wi-Fi Direct Virtual AP (`WIFI_DIRECT_AP`)

On Android 10+ (API 29+), CommaAuto can create a non-persistent **5 GHz Wi-Fi Direct Group Owner** (`DIRECT-CA-CommaAuto` on `192.168.49.1`) using [`WifiDirectGroupController`](../app/src/main/java/ai/comma/auto/discovery/WifiDirectGroupController.kt).

- Accepts standard **legacy WPA2 Wi-Fi clients**, so a stock comma 3 / 3X / 4 joins it like any normal Wi-Fi network.
- Requires **no carrier Mobile Hotspot plan** and **never bridges Wi-Fi Direct traffic to cellular**.
- Your phone keeps normal 5G/LTE cellular for Google Maps, Waze, and Spotify.
- Stops automatically when CommaAuto shuts down.

---

## Option 2: "Air-Gapped" Phone Hotspot (1-Line Comma Rule)

If your carrier allows toggling Mobile Hotspot on and you use **Wireless AA + STA+AP**, prevent openpilot from sending any internet/upload traffic over your phone's hotspot:

```bash
nmcli connection modify "<Your-Phone-Hotspot-SSID>" \
  ipv4.never-default yes \
  ipv6.never-default yes \
  connection.metered yes
```

Your comma still gets a local LAN IP so CommaAuto connects at ~2 ms RTT, while **0 bytes** of log uploads or OS updates leave over your cellular tether.

---

## Option 3: App-Scoped Direct-to-Comma Wi-Fi (`COMMA_AP_SCOPED`)

Turn on tethering (Wi-Fi hotspot) on the **comma** itself instead of your phone. With Android's `WifiNetworkSpecifier` (omitting `NET_CAPABILITY_INTERNET`), your phone's default internet route remains on 5G/LTE cellular while CommaAuto talks directly to `192.168.43.1:5001`.

---

## Option 4: Single-Hop Wireless AA Bridge (`aa-proxy-rs`)

For the cleanest **phone-stays-in-your-pocket** Wireless Android Auto experience on *any* Android phone:

1. Plug a Raspberry Pi Zero 2 W (or Radxa Zero) running **`aa-proxy-rs`** into the car's wired Android Auto USB port.
2. Configure `hostapd` to broadcast an **offline 5 GHz AP** (no internet).
3. Join your comma to that SSID once.
4. Your phone auto-joins the Pi's 5 GHz AP for Wireless AA while keeping 5G cellular active — and sees the comma on the exact same subnet with zero hotspot data used.

---

## Option 5: Direct Aux USB-C Ethernet (With Wireless AA)

If your car uses Wireless AA, your phone's USB-C port is free. Connecting a USB-C Ethernet cable/adapter between the comma's **USB 3.1 Gen 2 Aux port** and your phone gives sub-1 ms latency and zero Wi-Fi interference. [`CommaDiscoveryManager`](../app/src/main/java/ai/comma/auto/discovery/CommaDiscoveryManager.kt) already prioritizes `rndis*`, `usb*`, `ncm*`, and `eth*` interfaces ahead of Wi-Fi.

---

## Option 6: Android AI Box on Comma AP

An open Android AI Box (e.g., Carlinkit TBox Plus / Ambient / Ultra with 8 GB RAM) plugged into the car's wired CarPlay/AA USB port can run CommaAuto's `LiveViewActivity` directly on the head unit while joined to the comma's own Wi-Fi hotspot — no phone hotspot or SIM card required.

---

## Option 7: Telemetry-Only / No-Video Mode (`telemetryOnly = true`)

The H.264 road video accounts for ~95%+ of WebRTC bandwidth (~1–2.5 GB/hr). When `telemetryOnly` is enabled:

- [`WebRtcStreamClient`](../app/src/main/java/ai/comma/auto/webrtc/WebRtcStreamClient.kt) skips adding a video transceiver.
- [`WebrtcdApiClient`](../app/src/main/java/ai/comma/auto/webrtc/WebrtcdApiClient.kt) sends `"cameras": []` to `webrtcd`.
- Only the low-bandwidth cereal DataChannel streams (~15–40 KB/s raw, ~30–50 MB/hr over Tailscale/cellular).

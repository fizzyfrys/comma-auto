# Install CommaAuto

You need about 20 minutes, parked, with the car **off**.

- A comma 3, 3X or 4 running openpilot or sunnypilot
- An Android phone on Android 10 or newer
- A car with Android Auto, wired or wireless (optional: the app also works on the phone alone)
- A computer, for step 2, and a free GitHub account

> **No comma yet?** Do step 1, then see [Try it without a comma](#try-it-without-a-comma).

## Before you use this on the road

Streaming while driving is **experimental**. comma only allows its own live view with the car off, and this has not been tested on a real comma yet.

The script in step 2 is built to stay out of openpilot's way: it changes no openpilot files, runs outside openpilot, reads openpilot's data without connecting to it, and uses only spare processor time. It still adds heat and work to the device that helps drive your car. So:

1. Try it parked with the car on for at least 15 minutes.
2. If openpilot shows any new warning, such as high temperature, lagging or a process error, [stop it](#stop-or-remove-everything) and don't use it on the road.
3. Look at the road, not the video.

## 1. Put the app on your phone

1. On GitHub, open **Actions → Build Android APK** and pick the newest run with a green tick. You must be signed in.
2. Under **Artifacts**, download `CommaAuto-debug.apk` and open it on the phone.
3. Android asks to allow installs from your browser or file manager. Allow it, then tap **Install**.

If the download is a `.zip`, open it and use the APK inside. Runs older than 30 days have no download; use a newer one or [build it yourself](#build-the-app-yourself).

## 2. Start streaming on the comma

**Once only: allow SSH.** Add an [SSH key to your GitHub account](https://docs.github.com/en/authentication/connecting-to-github-with-ssh) if you have none. On the comma, open **Settings → Developer**, turn on SSH and enter your GitHub username. (Very old versions keep this under **Network → Advanced**.)

**With the car off:**

1. Find the comma's IP address in its Wi-Fi settings, for example `192.168.1.42`, and connect from a computer on the same Wi-Fi:

   ```bash
   ssh comma@192.168.1.42
   ```

2. Run these on the comma:

   ```bash
   curl -fsSL https://raw.githubusercontent.com/fizzyfrys/comma-auto/main/tools/comma/commaauto_stream.py -o /tmp/commaauto_stream.py
   python3 /tmp/commaauto_stream.py start
   ```

3. **First time only: pair your phone.** The script prints a QR code. Scan it with the phone's camera app and tap **Pair** in CommaAuto. If it won't scan, type the access key on the **Device** tab, under **Connection**.

If it prints **Not started**, your version isn't supported and nothing was changed. Please open an issue with the message.

The comma now streams whenever the car is on, until it reboots. The key stays the same, so you don't need to pair again.

**Optional: start automatically.** Once you've done the parked test above and all is well, run this with the car off:

```bash
python3 /tmp/commaauto_stream.py autostart on
```

You won't need SSH again for normal use. From then on, use `/data/commaauto_stream.py` instead of `/tmp/commaauto_stream.py` in the commands in this guide. This saves the script in `/data` and adds one line to `/data/continue.sh`, the comma's startup file. It starts after openpilot has loaded, checks the version after every update, and stays off if the comma ever restarts in the middle of a drive. Reinstalling openpilot or a fork removes it.

### Beta: do step 2 from the app

> Not yet tested on a real comma. If anything goes wrong, use the commands above.

The app can do this over SSH, without a computer. Turn on SSH on the comma as above, turn the car **off**, and put the phone and comma on the same network.

1. In the app, open **Device**, type the comma's IP address and tap **Connect**. A parked comma isn't streaming yet, so no picture appears.
2. Under **Beta**, open **Set up and manage** and tap **Make a key**. Add that key to your [GitHub account](https://github.com/settings/keys), then enter your GitHub username again in the comma's SSH settings.
3. Tap **Connect**. The app shows the comma's fingerprint. Only accept it on your own Wi-Fi or hotspot.
4. Tap **Start streaming**. The app pairs itself, so there is no code to scan. After the parked test you can also **Turn on autostart**.

The same screen shows the comma's software, storage and temperature, and can check for updates, reboot it, or switch it between miles and kilometres. The comma refuses every change unless it reports that the car is off.

The key gives full access to your comma. If you lose the phone, remove the key from GitHub, then enter your username on the comma again.

## 3. Put the phone and comma on the same network

Turn on your phone's **hotspot** (5 GHz if offered) and join it from the comma's Wi-Fi settings. This works for both wired and wireless Android Auto.

With **wireless** Android Auto, don't join the phone to the comma's hotspot instead: the two connections compete for the phone's Wi-Fi. Other setups are in [networking options](ANDROID_AUTO_SETUP.md#5-wired-vs-wireless-android-auto-networking).

## 4. Show the app in Android Auto

Android Auto hides apps that aren't from Google Play until you allow them:

1. On the phone, open **Settings** and search for **Android Auto**.
2. Tap **Version** ten times and accept the developer prompt.
3. Tap **⋮ → Developer settings** and tick **Unknown sources**.
4. Go back, open **Customize launcher** and tick **CommaAuto**.
5. Disconnect the phone from the car and connect it again.

This lets any app you install yourself appear in Android Auto, so only install apps you trust.

## 5. Check it before you drive

Stay parked and start the car:

1. Open CommaAuto on the phone, go to **Device** and tap **Find my comma**.
2. The road camera should appear within a few seconds. If the scan finds nothing, look up the comma's IP address again (it changes when it joins your hotspot), type it in and tap **Connect**.
3. Open **CommaAuto** on the car screen.

## Who can see what

| | |
|---|---|
| **Video and data from the comma** | Only paired phones. Encrypted. The key itself is never sent over the network. |
| **Driver camera** | Off. Only you can [turn it on](#driver-camera-and-microphone), on the comma. |
| **Microphone** | Off. Only you can [turn it on](#driver-camera-and-microphone), on the comma. |
| **Control of the car** | None. The app can only choose the camera and picture quality. If you set up the [beta SSH option](#beta-do-step-2-from-the-app), it can also reboot the comma and make a few other changes listed there, but only while the car is off. |
| **Browser View** | Off until you turn it on. It needs the key in its address, but plain web pages aren't encrypted, so use it only on your own hotspot. |

These limits cover CommaAuto's stream. Three other things on the comma are worth checking in its own Settings:

- **Driver camera recording** and **microphone recording** save to your drives, which comma can receive. Turn both off if you don't want that. openpilot still uses the driver camera on the device to check you're paying attention, so don't cover it.
- **copyparty** (sunnypilot, Developer settings) lets anyone on the same Wi-Fi download your drives and add files to openpilot while the car is off. Keep it off when you aren't using it.
- **SSH** gives full control to anyone who has your GitHub SSH key.

The script tells you if any of the first three are on. Lost your phone? With the car off, run the script with `newkey`, then `start`, and scan the new code.

## Driver camera and microphone

Both are off until you run a command on the comma. The app can't turn them on, and neither can anyone on the Wi-Fi.

| To | Run on the comma |
|---|---|
| Allow the driver camera | `python3 /tmp/commaauto_stream.py driver-camera on` |
| Allow the microphone | `python3 /tmp/commaauto_stream.py microphone on` |
| Turn either off again | the same command with `off` |
| See what's on | `python3 /tmp/commaauto_stream.py status` |

- **Turning on** needs the car off. It stays on, even after a reboot, until you turn it off.
- **Turning off** works at any time and disconnects anyone watching or listening.
- **In the app**, **Driver** joins the camera choices, and **Listen to the comma's microphone** appears on the **Device** tab. Listening stops when you leave the app or lock the phone. The driver camera goes back to Auto once the app has closed.
- **Use headphones** when listening inside the car. Otherwise the comma hears your phone and it echoes.
- While you view the driver camera, app recordings and Browser View show it too, but Browser View can't switch to it. Sound is never recorded by the app.

Tell your passengers. In many places, listening to or recording people without their knowledge is illegal.

## Try it without a comma

Every build, including the one from GitHub Actions, has a hidden demo mode with simulated driving data.

1. Open the app and quickly tap the **CommaAuto** title at the top **seven times**. The demo starts straight away.
2. In **Settings → Help**, use **Demo drive** to switch between highway, sunnypilot and city driving.
3. To see it on a car screen, do step 4 above and open CommaAuto in Android Auto. No car? Use the [desktop head unit](ANDROID_AUTO_SETUP.md#4-test-indoors-with-desktop-head-unit-dhu).

Tap the title seven more times to turn the demo off and hide it again.

The demo draws a synthetic road, not camera video, and doesn't test the connection to a comma. Recording, clips, snapshots, Browser View, HUD layouts and the Android Auto screens all work in it. Drives and automatic events are not logged.

## Something not working?

| What you see | What to do |
|---|---|
| Scan finds nothing | The car must be **on**. Check both devices are on the same network, then type the comma's current IP address and tap **Connect**. |
| It worked yesterday | The comma probably rebooted. Repeat step 2 with the car off, or turn on autostart. |
| "Needs an access key" or "access key is wrong" | Pair again: run `start` on the comma and scan the code. |
| "Did not prove it has your access key" | The app reached something that isn't your paired comma. Check the IP address. |
| Data but no picture | Turn the car off and on. If that fails, read `/tmp/commaauto_stream.log` on the comma. |
| "Another device" or "Another viewer" | Close the other phone. The app retries after 15 seconds. |
| A short gap every five minutes | Normal: newer openpilot versions end a stream after five minutes and the app reconnects. |
| The road camera never switches to wide | Normal on openpilot `release3` and sunnypilot 0.11 while connected. Pick the camera yourself and the app reconnects with it. |
| Not on the car screen | Repeat step 4, including reconnecting the phone. |
| "App not installed" when updating | GitHub Actions builds are signed with a different key each time unless [signing is set up](#keep-the-same-signature-between-builds). In **Settings → Backup**, share or copy a backup, uninstall the old app, install the new one, then use **Restore from pasted text** and pair again. Uninstalling deletes recordings and trips stored in the app, so export those first. |

## Stop or remove everything

If you turned autostart on, run `python3 /data/commaauto_stream.py autostart off` first. Then reboot the comma. That's all.

To stop without rebooting, run `python3 /tmp/commaauto_stream.py stop`. To also remove the access key and any driver camera or microphone permission, run `rm -f /data/commaauto.key /data/commaauto.key.allowed`.

## Which versions work

Checked against the streaming service in these branches on 22 December 2026. That confirms the script can load it with the limits above, not that each version was run on a comma.

| | Branches |
|---|---|
| openpilot | `release3`, `release-tizi`, `release-mici`, `nightly`, `master` |
| sunnypilot | `release-tizi`, `release-mici`, `staging`, `dev`, `master` |

## Keep the same signature between builds

For maintainers. With a fixed key, new GitHub Actions builds install over the old one and keep your data. Add these repository secrets under **Settings → Secrets and variables → Actions**:

| Secret | Value |
|---|---|
| `SIGNING_KEYSTORE_B64` | Your keystore file, base64-encoded |
| `SIGNING_STORE_PASSWORD` | Keystore password |
| `SIGNING_KEY_ALIAS` | Key name |
| `SIGNING_KEY_PASSWORD` | Key password |

To create a keystore, run `keytool -genkeypair -v -keystore commaauto.jks -alias commaauto -keyalg RSA -keysize 4096 -validity 10950`. Back it up and never commit it: without it, everyone has to uninstall before the next update. Pull requests from forks can't use the secrets, so their builds are signed differently.

## Build the app yourself

You need JDK 21 and the Android SDK (platform 36).

```bash
git clone https://github.com/fizzyfrys/comma-auto.git
cd comma-auto
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Google only ships the Android build tools for x86-64 Linux, macOS and Windows, so an ARM Linux machine can't run this build without x86 emulation.

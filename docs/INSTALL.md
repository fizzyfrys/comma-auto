# Install CommaAuto

You need about 20 minutes, parked. Leave the car **off** until a step tells you to turn it on.

- A comma 3, 3X or 4 running openpilot or sunnypilot
- An Android phone on Android 10 or newer
- A car with Android Auto, wired or wireless (optional: the app also works on the phone alone)
- A computer, for step 2, and a free GitHub account

> **No comma yet?** Do step 1, then see [Try it without a comma](#try-it-without-a-comma).

## Before you use this on the road

Streaming while driving is **experimental**. comma only allows its own live view with the car off, and this has not been tested on a real comma yet.

The script in step 2 is built to stay out of openpilot's way: it changes no openpilot files, runs outside openpilot, reads openpilot's data without connecting to it, and uses only spare processor time. It still adds heat and work to the device that helps drive your car. If the comma stays at 90 °C or more for a few seconds, the script stops the video and stats over the network for the rest of that drive. [Bluetooth stats](#get-stats-over-bluetooth) go on. So:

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

The comma now streams whenever the car is on, until it reboots. After a reboot, repeat number 2 above, unless you turn on autostart below. The key stays the same, so you don't need to pair again.

**Optional: start automatically.** Once you've done the parked test above and all is well, run this with the car off:

```bash
python3 /tmp/commaauto_stream.py autostart on
```

You won't need SSH again for normal use. From then on, use `/data/commaauto_stream.py` instead of `/tmp/commaauto_stream.py` in the commands in this guide, except where a step downloads a new copy to `/tmp`. This saves the script in `/data` and adds one line to `/data/continue.sh`, the comma's startup file. It starts after openpilot has loaded, checks the version after every update, and stays off if the comma ever restarts in the middle of a drive. Reinstalling openpilot or a fork removes it: run `python3 /data/commaauto_stream.py autostart on` afterwards. The app also says so under **Set up and manage**, if it saw autostart on before.

**To update the script later,** with the car off: tap **Update the script on the comma** in the app (see below), or download it again to `/tmp` as in number 2, then run `stop`, `start` and, if you use autostart, `autostart on` with the new copy.

After an update, some versions first compile for a while, for example the mvl-boston branches. Autostart then waits until openpilot runs, and starts once the car is off, never in the middle of that drive. `status` says what it is waiting for, or why it did not start.

### Beta: do step 2 from the app

> Not yet tested on a real comma. If anything goes wrong, use the commands above.

The app can do this over SSH, without a computer. Turn on SSH on the comma as above, turn the car **off**, and put the phone and comma on the same network.

1. In the app, open **Device**, type the comma's IP address and tap **Connect**. A parked comma isn't streaming yet, so no picture appears.
2. Under **Beta**, open **Set up and manage** and tap **Make a key**. Add that key to your [GitHub account](https://github.com/settings/keys), then enter your GitHub username again in the comma's SSH settings.
3. Tap **Connect**. The app shows the comma's fingerprint. Only accept it on your own Wi-Fi or hotspot.
4. Tap **Start streaming**. The app pairs itself, so there is no code to scan. After the parked test you can also **Turn on autostart**.
5. After an app update, the main button may say **Update the script on the comma**. The comma then checks the new script, stops streaming, replaces the old file where it is, and starts streaming again if it was on. The key, permissions and autostart stay. If the check fails, the old script stays as it was. If the car is started in the middle, streaming can be left off. The app then says so: tap **Start streaming** once the car is off.

The same screen shows the comma's software, storage and temperature, and can check for updates, reboot it, set up its [private network](#connect-without-the-phones-hotspot), or change between miles and kilometres. The comma refuses every change unless it reports that the car is off.

This screen, and downloading drives, need a Wi-Fi network that the phone and the comma **share**. If you use the private network, wait about 5 minutes after parking: the comma is then back on your home Wi-Fi. Connect the phone to it too.

The key gives full access to your comma. If you lose the phone, remove the key from GitHub, then enter your username on the comma again.

## 3. Put the phone and comma on the same network

**Easiest: let the app guide you.** On the **Device** tab, tap **How to connect** and then **Help me choose**. It asks three short questions, recommends one way, and shows one step at a time. [All ways compared](LOW_DATA_CONNECTIVITY.md), including a USB cable and Bluetooth.

To do the most common way by hand: turn on your phone's **hotspot** (5 GHz if offered) and join it from the comma's Wi-Fi settings. This works for both wired and wireless Android Auto, on phones that can use both at once.

Done? Go on with [step 4](#4-show-the-app-in-android-auto). Want to leave the hotspot off? Then do the next section instead.

### Connect without the phone's hotspot

> Experimental: not yet tested on a real comma or in a car. Try it parked first.

The comma can make its own private Wi-Fi network, and the phone joins it for CommaAuto only. The phone stays on mobile data for everything else, and the comma needs no internet. The comma's built-in hotspot isn't used or changed.

You need **wired** Android Auto and Android 13 or newer. Do step 2 first. It works on every version [listed below](#which-versions-work) except openpilot `release3` and `master`.

**Set up once, from a computer**

1. With the car **off**, connect to the comma as in step 2. Copy the newest script and turn on the automatic network. It then comes on with the car:

   ```bash
   curl -fsSL https://raw.githubusercontent.com/fizzyfrys/comma-auto/main/tools/comma/commaauto_stream.py -o /tmp/commaauto_stream.py
   python3 /tmp/commaauto_stream.py stop
   python3 /tmp/commaauto_stream.py start
   python3 /tmp/commaauto_stream.py network auto on
   ```

   Leave the window with the last QR code open. If you use autostart, also run `python3 /tmp/commaauto_stream.py autostart on`, so that it uses the new script too. Then scroll back up to the code.
2. Turn the car on and stay parked. The comma's network should come on within a minute. Your SSH connection drops, which is normal.
3. On the phone, leave Wi-Fi on but disconnect from any network it uses.
4. Scan the last QR code with the camera app and tap **Pair**. This saves the access key, the network name and the password, and changes how the phone connects.
5. Accept Android's question about joining `CommaAuto-` and four characters. It normally asks only once. If the question doesn't come or runs out, tap **Connect** to try again.
6. Wait until the app says **It works!** The link then turns off by itself, so that it can't get in the way of Android Auto.

**Set up once, from the app** (beta)

1. Do [step 2 from the app](#beta-do-step-2-from-the-app) first, up to **Start streaming**.
2. On the same screen, tap **Automatic network** and confirm. The app fills in the name and password itself.
3. Turn the car on, stay parked, and disconnect the phone from other Wi-Fi networks. Leave Wi-Fi on.
4. Open **Device → Set up the direct link**, tap **Connect** and accept Android's question.
5. Wait until the app says **It works!** The link then turns off by itself.

**Either way:** to have this after every reboot of the comma, also [turn on autostart](#2-start-streaming-on-the-comma) once the parked test went well. Then go on with [step 4](#4-show-the-app-in-android-auto).

**Before each drive:** nothing to switch on. The network comes on with the car. Leave the phone's Wi-Fi on, but not connected to a network. Plug in the phone and open CommaAuto on the car screen. The app joins by itself, usually after about 30 seconds. If it can't find the network, it tries a few times and then waits for the next time Android Auto starts.

**Limits**

- The comma has one Wi-Fi radio, so it can't use your home Wi-Fi while its network is on. The network goes off once the car has been off for 5 minutes, and the comma then goes back to home Wi-Fi.
- The app can only manage the comma and download drives over a Wi-Fi network both share. Wait those 5 minutes, then connect the phone to your home Wi-Fi as well.
- It uses 2.4 GHz, which is slower and more easily disturbed than 5 GHz.
- It doesn't work with **wireless** Android Auto, which needs the phone's Wi-Fi itself. The app then leaves the Wi-Fi alone. Use a [USB cable](#connect-with-a-usb-cable) instead.

**Undo it:** park, wait until the comma is back on home Wi-Fi, and run `python3 /tmp/commaauto_stream.py network auto off`, then `python3 /tmp/commaauto_stream.py network off`. In the app, choose **Same Wi-Fi** under **How to connect**.

**What used your hotspot data?** Not the video: it goes directly from the comma to the phone and never used hotspot data. The comma's own uploads did, because it used the hotspot as its internet connection. If you go back to the hotspot, [you can reduce them](LOW_DATA_CONNECTIVITY.md#keep-hotspot-data-use-low).

### Connect with a USB cable

> Experimental: not yet tested on a real comma. Not for **wired** Android Auto, which needs the phone's USB port.

With the car **off** and the newest script from step 2, run this on the comma once:

```bash
python3 /tmp/commaauto_stream.py cable on
```

Then plug the phone into the comma's **spare** USB port and turn on **USB tethering** in the phone's hotspot settings. The script blocks the comma's uploads over the cable, so they can't use your mobile data. **After a reboot of the comma, plug the phone in only once streaming is ready.** [How it works and how to stop it](LOW_DATA_CONNECTIVITY.md#usb-cable).

### Get stats over Bluetooth

> Experimental: tested only with a simulated radio, never on a real comma. Do the parked test below before you drive with it.

Bluetooth carries **stats only, never video**. It works with wired and wireless Android Auto and with the phone alone, and needs no hotspot. You need Android 12 or newer, and a comma version that [has Bluetooth](#which-versions-work). Release versions of sunnypilot and all openpilot versions don't have it.

With the car **off**, streaming [set up](#2-start-streaming-on-the-comma) and the newest script on the comma:

1. If your version has a **Bluetooth** switch in the comma's settings, turn it **off**. sunnypilot's own Bluetooth and this one can't share the radio.
2. Run this on the comma. It tries the radio for up to a minute, puts everything back, and only then turns the option on:

   ```bash
   python3 /tmp/commaauto_stream.py bluetooth on
   ```

3. In the app, choose **Bluetooth, stats only** under **How to connect**. Don't pair the comma in Android's Bluetooth settings.

If the command refuses, it says why and changes nothing. Bluetooth runs only while the car is on and streaming is ready, so turn on [autostart](#2-start-streaming-on-the-comma) once the parked test went well. To stop, run `bluetooth off`. That works at any time.

**Parked test.** Do it in this order, and stop at the first problem:

1. With the car off, run `systemctl is-active btattach bluetooth` before and after `bluetooth on`. Both answers must be the same as before.
2. Turn the car on, stay parked and connect the phone. Android must not ask to pair.
3. Leave it running for 30 minutes. If openpilot shows any new warning, such as a sensor problem, lagging or a process error, run `bluetooth off` and don't use it on the road.
4. Play music and make a call over Android Auto. If either stutters more than without Bluetooth, turn it off.
5. Walk away with the phone. The app must say within a few seconds that the data stopped.
6. Turn the car off, wait half a minute, and run the command from number 1 again.

[How it works](LOW_DATA_CONNECTIVITY.md#bluetooth).

## 4. Show the app in Android Auto

Android Auto hides apps that aren't from Google Play until you allow them:

1. On the phone, open **Settings** and search for **Android Auto**.
2. Tap **Version** ten times and accept the developer prompt.
3. Tap **⋮ → Developer settings** and tick **Unknown sources**.
4. Go back, open **Customize launcher** and tick **CommaAuto**.
5. Disconnect the phone from the car and connect it again.

This lets any app you install yourself appear in Android Auto, so only install apps you trust.

## 5. Check it before you drive

Stay parked and start the car.

> **Using the private network?** Skip the scan below: outside setup, the phone joins only while Android Auto runs. Plug the phone in, open **CommaAuto** on the car screen and wait about 30 seconds for the road camera. The app's **Device** tab says what it is waiting for.

1. Open CommaAuto on the phone, go to **Device** and tap **Find my comma**.
2. The road camera should appear within a few seconds. If the scan finds nothing, look up the comma's IP address again (it changes when it joins your hotspot), type it in and tap **Connect**.
3. Open **CommaAuto** on the car screen.

## Who can see what

| | |
|---|---|
| **Video and data from the comma** | Only paired phones. Encrypted. The key itself is never sent over the network. |
| **Driver camera** | Off. Only you can [turn it on](#driver-camera-and-microphone), on the comma. |
| **Microphone** | Off. Only you can [turn it on](#driver-camera-and-microphone), on the comma. |
| **Control of the car** | None. The app can only choose the camera and picture quality. If you set up the [beta SSH option](#beta-do-step-2-from-the-app), it can also reboot the comma, turn its private network off or on with the car, and make a few other changes listed there, but only while the car is off. |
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

Tap **Exit demo** on the **Drive** tab, or the title seven more times, to turn the demo off and hide it again.

The demo draws a synthetic road, not camera video, and doesn't test the connection to a comma. Recording, clips, snapshots, Browser View, HUD layouts and the Android Auto screens all work in it. Drives and automatic events are not logged.

## Something not working?

| What you see | What to do |
|---|---|
| Scan finds nothing | Using the private network? Don't scan: do [step 5](#5-check-it-before-you-drive) instead. Otherwise, the car must be **on**. Check both devices are on the same network, then type the comma's current IP address and tap **Connect**. |
| It worked yesterday | The comma probably rebooted. Repeat step 2 with the car off, or turn on autostart. |
| Autostart is on, but nothing streams | Run `status` on the comma. After an update, autostart may wait until openpilot has compiled and the car is off. |
| Video stopped during a drive and does not come back | The comma may have been too hot: `status` then says so until the car has been off for 5 minutes. Streaming can start again on the next drive. |
| "Needs an access key" or "access key is wrong" | Pair again: run `start` on the comma and scan the code. |
| "Did not prove it has your access key" | The app reached something that isn't your paired comma. Check the IP address. |
| Data but no picture | Is **Stats only, no video** on, on the **Device** tab? Then that is why. Otherwise, turn the car off and on. If that fails, read `/tmp/commaauto_stream.log` on the comma. |
| "Direct link turned off" | Android Auto stopped soon after the direct link started, so the app went back to **Same Wi-Fi**. If you unplugged the phone yourself, choose the link again. |
| The USB cable doesn't connect | Is USB tethering on, and did you run `cable on` on the comma? Unplug the cable and plug it in again. `/tmp/commaauto_stream.log` on the comma lists problems with it. |
| Bluetooth finds nothing | Is the car on, is streaming ready, and did you run `bluetooth on`? Only one phone can connect at a time. `/tmp/commaauto_stream.log` on the comma lists problems with it. |
| The direct link doesn't start | The **Device** tab says why, under **How to connect**. Usually the phone's Wi-Fi is in use. |
| The phone can't find or join the comma's network | It is on only with the car, and until about 5 minutes after. Streaming must be running too: after a reboot of the comma, repeat step 2 or use autostart. With the car off, `network status` shows whether **Automatic network** is on. |
| "Not set up on this phone, or Android has to ask again" | Android's question was declined, or came back, on two drives. While parked with the car on, open **Device → Set up the direct link** and tap **Connect**. |
| **Set up and manage** or drives can't connect | They need a shared Wi-Fi network. With the private network, wait about 5 minutes after parking and connect the phone to your home Wi-Fi. |
| "Another device" or "Another viewer" | Close the other phone. The app retries after 15 seconds. |
| A short gap every five minutes | Normal: newer openpilot versions end a stream after five minutes and the app reconnects. |
| The road camera never switches to wide | Normal on openpilot `release3` and sunnypilot 0.11 while connected. Pick the camera yourself and the app reconnects with it. |
| Not on the car screen | Repeat step 4, including reconnecting the phone. |
| "App not installed" when updating | New builds from this repository install over the old one and keep your data, because they have the same signature. This message means that the installed app has another one: you [built it yourself](#build-the-app-yourself), it is from a fork, or you are moving between a debug and a release build. In **Settings → Backup**, tap **Save a backup file**, and in **Library → Recordings** save the recordings worth keeping to the gallery. Uninstall the old app, install the new one, tap **Restore a backup file** and pair again. |
| A new phone, or the phone was reset | Before you switch, save a backup file and keep it off the phone. After installing the app, use **Settings → Backup → Restore a backup file** and pair again. The backup has no recordings, snapshots, access key or passwords. |

## Stop or remove everything

Do this parked, with the car **off**. **Only want to stop streaming for now?** Run `python3 /tmp/commaauto_stream.py stop`.

To remove everything, connect to the comma as in step 2 and go through these in order. Use `/data/commaauto_stream.py` if autostart is on. If the comma has rebooted without autostart, download the script again first.

1. **If you ever used the private network,** wait until the comma is back on home Wi-Fi, about 5 minutes after parking. Then run:

   ```bash
   python3 /tmp/commaauto_stream.py network auto off
   python3 /tmp/commaauto_stream.py network off
   ```

   This also deletes the copy of that network which openpilot saved on the comma, so do it before you delete any files.
2. **If you ever used Bluetooth,** run `python3 /tmp/commaauto_stream.py bluetooth off`. If the script has something left to tidy up, it does that now, so run it before you delete any files.
3. **If you turned autostart on,** run `python3 /data/commaauto_stream.py autostart off`. This also deletes the script in `/data`.
4. **To remove the access key and every permission** (driver camera, microphone, private network, USB cable, Bluetooth), run:

   ```bash
   rm -f /data/commaauto.key /data/commaauto.key.allowed /data/commaauto.key.network /data/commaauto.key.network-auto /data/commaauto.key.cable /data/commaauto.key.bluetooth /data/commaauto.key.bluetooth-found
   ```

   The private network's name and password are in `/data/commaauto.key.network`. Whether it may come on by itself is in `/data/commaauto.key.network-auto`, and whether phones may use the USB cable in `/data/commaauto.key.cable`. Whether stats may go over Bluetooth is in `/data/commaauto.key.bluetooth`. `/data/commaauto.key.bluetooth-found` exists only while Bluetooth is in use, and holds how the radio was before.
5. Reboot the comma. In the app, set **How to connect** to **Same Wi-Fi**.

## Which versions work

Checked against the source code of these branches on 22 December 2026. That confirms the script can load the streaming service with the limits above, not that each version was run on a comma.

| | Streaming | [Private network](#connect-without-the-phones-hotspot) | [Bluetooth stats](#get-stats-over-bluetooth) |
|---|---|---|---|
| openpilot | `release3`, `release-tizi`, `release-mici`, `nightly`, `master` | All but `release3` and `master` | None |
| sunnypilot | `release-tizi`, `release-mici`, `staging`, `dev`, `master` | All | `staging`, `dev`, `master` |
| [mvl-boston/openpilot](https://github.com/mvl-boston/openpilot) | `sp-honda-202607`, `sp-honda-dev-202608`, `0111-op-honda`, `0112-op-honda`, `op-honda-100` | All | `sp-honda-dev-202608` |

The mvl-boston branches load with the script in our software check. None of them was tried on a comma.

Bluetooth depends on the comma's system, which comes with the openpilot or sunnypilot version. `bluetooth on` checks it for you.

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

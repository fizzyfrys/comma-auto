# Ways to connect the phone and the comma

CommaAuto only needs the phone and the comma to reach each other. The video stays on that local link and doesn't use mobile data, unless you connect through a VPN such as Tailscale.

**Start in the app:** on the **Device** tab, tap **How to connect**. It asks three short questions, recommends one way and takes you through it step by step.

**"Same Wi-Fi" is the default.** The others need no hotspot. They are **experimental**: built and tested in software, but not yet in a car.

| Way | Wired Android Auto | Wireless Android Auto | Phone alone | Hotspot data | Needs | Each drive |
|---|---|---|---|---|---|---|
| **Same Wi-Fi or phone hotspot** (default) | Yes | Yes, if your phone can run its hotspot at the same time | Yes | Not for video or stats. The comma's own uploads may use it | Nothing extra | Hotspot on |
| **Connect straight to the comma** (experimental) | Yes, recommended without a hotspot | No | No | None | Android 13+. Not for openpilot `release3` and `master` | Nothing |
| **Phone makes a private link** (experimental) | Yes | Only after you pass a test | No | None | A one-time setup | Nothing |
| **USB cable** (experimental) | No, the car needs the phone's USB port | Yes | Yes | None, while the script runs | A data cable and the comma's spare USB port | Plug in, turn on USB tethering |
| **Bluetooth, stats only** (experimental) | Yes | Yes | Yes | None | Android 12+, and [a comma version that has Bluetooth](#bluetooth) | Nothing |

Every way except Bluetooth can show **video and stats** or [only stats](#stats-only). Bluetooth never carries video.

A wireless adapter in the car's USB port counts as **wireless**.

## Stats only

Turn on **Stats only, no video** on the **Device** tab, or press **Stats only** in the car under **Setup → Status**. The app reconnects without asking for a camera and draws the road from the comma's data. Recording, snapshots and **Save last 20 s** then keep that drawing.

- **Data:** with the newest script the comma sends stats 5 times a second instead of 20. We estimate about 1 GB per hour, against 3 to 6 GB with video. An older script saves only the video part. On every way in the table this data stays between the two devices.
- **The phone** has no video to decode, so it should stay cooler. We have no measurements.
- **The comma** saves little: its video encoder still runs whenever the car is on.

## Will it disturb Android Auto?

- **Wired:** it shouldn't. The picture travels over the cable. Google doesn't promise this, so test it parked first.
- **Wireless:** it can. Android Auto already uses the phone's Wi-Fi, and whether a second link fits depends on the phone. Nobody can promise it for every phone.

So the app is careful with direct links:

- It starts one only after Android Auto has run steadily for 15 seconds, or while you are on the setup screen.
- If anything seems to use the phone's Wi-Fi, it assumes wireless Android Auto and does nothing. The **Device** tab says why. Some phones look busy even with a cable.
- It never joins the comma's private network while the phone's Wi-Fi is in use.
- While you set it up, the link ends by itself: once it has worked, as soon as the car moves, and after a few minutes in any case.
- If it can't find the comma's network, it stops after a few tries and waits for the next time Android Auto starts. It doesn't keep searching.
- If Android's question about joining comes back on the road and isn't accepted, the app tries at most once more on that drive. After two such drives it waits until you set it up again.
- If Android Auto stops within two minutes of a link starting, while the link is on or just after, the app removes the link, goes back to "Same Wi-Fi" and tells you.

## Connect straight to the comma

The comma makes its own **private network** and the phone joins it, for CommaAuto only. Other apps keep using mobile data, and the comma needs no internet. Use this with **wired** Android Auto.

[Set it up in the install guide](INSTALL.md#connect-without-the-phones-hotspot). One QR code holds the access key, the network name and the password.

**How it works**

- The streaming script makes the network. It has its own random name (`CommaAuto-` and four characters) and a random 16-character password, both kept in `/data/commaauto.key.network`.
- openpilot saves every Wi-Fi connection it sees, including this one. So the script deletes that saved copy whenever it turns the network off. A copy left behind by a reboot or power cut is deleted the next time the script turns the network on or off.
- The comma's built-in hotspot and saved networks are neither used nor changed. If the built-in hotspot is on, the script leaves it alone and doesn't start the private network.
- The script turns internet sharing off for it. Phones on it still need the access key to see anything.
- With **network auto on**, it comes on with the car and goes off once the car has been off for 5 minutes. Streaming must be running, so turn on autostart to keep this after a reboot.

| To (with the car off) | Run on the comma |
|---|---|
| Turn it on with the car, or stop that | `python3 /tmp/commaauto_stream.py network auto on` or `network auto off` |
| Turn it on or off now | `network on` or `network off` |
| See its state | `network status` |
| Show the QR code and password again | `network show` |

With autostart on, use `/data/commaauto_stream.py`. In the app, **Set up and manage** has **Automatic network**, **Use it on this phone** and **Turn off the private network**. It can't turn the network on right away: the parked phone would then lose the comma and could not turn it off again.

**Good to know**

- The comma has one Wi-Fi radio. While its network is on, it can't use home Wi-Fi, and an SSH connection over home Wi-Fi drops.
- **Managing the comma and downloading drives need a shared Wi-Fi network.** Wait about 5 minutes after parking, until the comma is back on home Wi-Fi, and connect the phone to it too. If you turned the network on yourself with `network on`, it stays on until you run `network off` or reboot the comma.
- It uses 2.4 GHz, which is slower and more easily disturbed than 5 GHz.
- openpilot `release3` and `master` aren't supported.
- Android may ask again about joining after you clear the app's data, or on some phones when another app uses Wi-Fi.

## Phone makes a private link

An alternative to try if a [USB cable](#usb-cable) doesn't suit you with **wireless** Android Auto. The phone makes a small Wi-Fi network (a Wi-Fi Direct group) and the comma joins it like any other. It isn't your hotspot, so it needs no hotspot plan and shares no mobile data.

**Set up once, parked:**

1. Turn the car on, so that the comma streams. It must be [set up for that](INSTALL.md#2-start-streaming-on-the-comma).
2. On the **Device** tab, tap **How to connect** and choose **Phone makes a private link**. At the step **Turn on the link once**, tap **Set up the direct link** and allow the permission.
3. With wireless Android Auto, stop it first, for example by turning off the phone's Bluetooth. Leave Wi-Fi on. The link can't start next to it before the test below.
4. Tap **Turn on the link**. It stays on for up to 10 minutes.
5. On the comma, open the Wi-Fi settings, choose the name shown in the app and type the password.
6. Wait until the app says **It works!** The link then turns off by itself.

Each phone gets its own random password. The comma remembers it and should join by itself on later drives. Leaving home Wi-Fi can take it a minute.

**Good to know**

- While joined, the comma may lose its own mobile internet, so comma connect and uploads can pause.
- On Android 10 to 12, Android asks for the location permission and Location has to be on. The app doesn't use your location for this.

**With wireless Android Auto,** start it again and run the wireless test on the same screen. Do it parked, with music playing. It takes two minutes and then asks whether everything stayed smooth. Another car or phone can behave differently.

## USB cable

A cable between the phone and the comma, with no Wi-Fi between them. Use it with **wireless** Android Auto or with the phone alone. With **wired** Android Auto it can't work, because the car needs the phone's only USB port.

It uses the phone's **USB tethering**. Tethering normally shares the phone's internet, so the comma could use up your mobile data with its uploads. The streaming script prevents that: before the cable gets an address, it blocks everything that the comma itself tries to send over it. The comma can only answer the phone. If the script can't make the block, it leaves the cable off.

**Set up once, parked with the car off:**

1. [Start streaming](INSTALL.md#2-start-streaming-on-the-comma) with the newest script, and turn on autostart once your parked test went well.
2. On the comma, run `python3 /tmp/commaauto_stream.py cable on`. Or in the app, open **Set up and manage** and turn on **Allow the USB cable**.

**Each drive:**

1. Plug the phone into the comma's **spare USB port**. Leave the cable that goes to the car where it is.
2. Turn on **USB tethering** in the phone's hotspot settings. Android turns it off when you unplug.

**Good to know**

- **The block works only while streaming is ready.** Without autostart, a rebooted comma has no block until you run `start`, and some versions then use the phone's mobile data by themselves. With autostart, the block is also there while autostart waits, is paused or could not start. `status` tells you when the cable is not blocked. Then unplug the phone until streaming is ready. To be sure on the first try, also turn off mobile data on the phone.
- Some carriers block tethering or charge for it.
- The comma's other USB devices, such as Ethernet adapters, are left alone. The spare port can't be used for something else at the same time.
- We don't know yet whether every phone and comma agree on who is the USB host and who charges whom.
- To stop, run `cable off`, or turn it off in the app, and unplug the phone.

## Bluetooth

The comma sends its **stats** straight to the phone over Bluetooth. There is no video, no Wi-Fi link and no cable between them, so the hotspot can stay off. It works next to wired and wireless Android Auto.

**It needs a comma version that has Bluetooth:** sunnypilot `master`, `staging` or `dev`, or mvl-boston `sp-honda-dev-202608`. On all openpilot versions, sunnypilot's release versions and the other mvl-boston branches the comma's system has Bluetooth switched off, and neither an app nor a script can change that. A USB Bluetooth stick doesn't help, because the driver is missing too.

It is off until you turn it on with a command on the comma, parked. [How to turn it on, and the parked test](INSTALL.md#get-stats-over-bluetooth).

**What you get:** speed, set speed, status, alerts, blind spots, turn signals, lead car, speed limits and the comma's temperature. Speed comes up to 5 times a second, and a new alert is sent right away. **Not available:** video, lanes and the road drawing, driver monitoring, position and navigation. Downloading drives and managing the comma still need Wi-Fi.

**How it stays safe and private**

- The phone and the comma both have to prove that they have the access key. Everything after that is encrypted, and changed, repeated or late messages are thrown away.
- The phone can only send that proof. After it, anything the phone sends ends the connection.
- If openpilot's data stops, the comma sends nothing, so the app says so instead of showing an old speed.
- The comma's name on the air is `comma`, without its serial number. Don't pair it in Android's Bluetooth settings.
- One phone at a time. Others can't find the comma meanwhile.

**What it does on the comma**

- It uses the Bluetooth that is already in the comma's system, and only while the car is on. No openpilot or system file and no setting of openpilot changes.
- Afterwards it turns the radio off and puts its name back. After a power cut the name may stay `comma` until the next drive, or until you run `bluetooth off`.
- It never runs while sunnypilot's own Bluetooth is on. If you turn that on during a drive, this one stops.
- If it fails, streaming goes on. It is tried at most 3 times per drive.

We don't know yet how it affects music and calls over Android Auto, or the comma's own Wi-Fi, which uses the same radio.

## Not possible, or not supported

- **Video over Bluetooth.** It is far too slow for that. [Stats work](#bluetooth) on some versions.
- **USB cable next to wired Android Auto.** The phone has one USB port, and the car uses it.
- **True Wi-Fi Direct from the comma.** openpilot doesn't use it, and its newest version turns it off. The private network is ordinary Wi-Fi, which does the same job here.
- **Turning on your phone's hotspot from the app.** Android doesn't let apps do that.
- **Less battery use or heat.** Joining a network may heat the phone less than running a hotspot, but we have no measurements, so we make no promise.

## Keep hotspot data use low

**The video never used hotspot data.** It goes directly from the comma to the phone. What did use it were the comma's own uploads, because the comma uses your hotspot as its internet connection.

With **Connect straight to the comma**, the **USB cable** or **Bluetooth**, the comma gets no internet from your phone, so this can't happen. It uploads later over home Wi-Fi, or over its own SIM if it has one.

If you stay on the hotspot, join it from the comma, then open the comma's **network settings** (under **Advanced** on the comma 3 and 3X) and set **Wi-Fi Network Metered** to **metered**. This applies to the network the comma is on now. The comma then skips the preview videos, but still uploads the small logs.

When Android Auto stops after a drive over the hotspot, the app reminds you that the hotspot is still on. A tap opens its settings, because an app can't turn it off. The reminder goes away by itself after 30 minutes or with the next drive, and can be turned off in Android's notification settings. On some phones it never appears: the app stays silent unless it is sure.

## Other setups

- **A router or hotspot in the car** that both devices join works like any shared Wi-Fi.
- **Tailscale or another VPN** works without Wi-Fi if the comma has its own mobile data. It is heavy, because both sides then pay for everything: we estimate 3 to 6 GB per hour with video, or about 1 GB with [stats only](#stats-only). Nobody has tested this with CommaAuto.

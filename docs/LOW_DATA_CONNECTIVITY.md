# Ways to connect the phone and the comma

CommaAuto only needs the phone and the comma to reach each other. The video stays on that local link and doesn't use mobile data, unless you connect through a VPN such as Tailscale.

**"Same Wi-Fi" is the default.** The two direct links need no hotspot. They are **experimental**: built and tested in software, but not yet in a car.

| How to connect (on the **Device** tab) | Wired Android Auto | Wireless Android Auto | Each drive |
|---|---|---|---|
| **Same Wi-Fi** (default) | Yes | Yes, if your phone can run its hotspot at the same time, or both devices join another Wi-Fi | Nothing, if the shared Wi-Fi or hotspot is already on |
| **Connect straight to the comma** (experimental, Android 13+) | Yes, recommended if you don't want to use the hotspot | No | Nothing. Open CommaAuto in the car |
| **Phone makes a private link** (experimental) | Yes | Only after you pass a test | Nothing. Open CommaAuto in the car |

A wireless adapter in the car's USB port counts as **wireless**.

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

The alternative to try with **wireless** Android Auto. The phone makes a small Wi-Fi network (a Wi-Fi Direct group) and the comma joins it like any other. It isn't your hotspot, so it needs no hotspot plan and shares no mobile data.

**Set up once, parked:**

1. Turn the car on, so that the comma streams. It must be [set up for that](INSTALL.md#2-start-streaming-on-the-comma).
2. On the **Device** tab, tap **How to connect**, choose **Phone makes a private link** and allow the permission.
3. Tap **Turn on the link**. It stays on for up to 10 minutes.
4. On the comma, open the Wi-Fi settings, choose the name shown in the app and type the password.
5. Wait until the app says **It works!** The link then turns off by itself.

Each phone gets its own random password. The comma remembers it and should join by itself on later drives. Leaving home Wi-Fi can take it a minute.

**Good to know**

- While joined, the comma may lose its own mobile internet, so comma connect and uploads can pause.
- On Android 10 to 12, Android asks for the location permission and Location has to be on. The app doesn't use your location for this.

**With wireless Android Auto,** run the wireless test on the same screen. Do it parked, with music playing. It takes two minutes and then asks whether everything stayed smooth. Another car or phone can behave differently.

## Not possible

- **True Wi-Fi Direct from the comma.** openpilot doesn't use it, and its newest version turns it off. The private network is ordinary Wi-Fi, which does the same job here.
- **Turning on your phone's hotspot from the app.** Android doesn't let apps do that.
- **Less battery use or heat.** Joining a network may heat the phone less than running a hotspot, but we have no measurements, so we make no promise.

## Keep hotspot data use low

**The video never used hotspot data.** It goes directly from the comma to the phone. What did use it were the comma's own uploads, because the comma uses your hotspot as its internet connection.

With **Connect straight to the comma**, the comma gets no internet from your phone, so this can't happen. It uploads later over home Wi-Fi, or over its own SIM if it has one.

If you stay on the hotspot, join it from the comma, then open the comma's **network settings** (under **Advanced** on the comma 3 and 3X) and set **Wi-Fi Network Metered** to **metered**. This applies to the network the comma is on now. The comma then skips the preview videos, but still uploads the small logs.

## Other setups

- **A router or hotspot in the car** that both devices join works like any shared Wi-Fi.
- **Tailscale or another VPN** works, but the video then uses mobile data, roughly 1 to 2.5 GB per hour.

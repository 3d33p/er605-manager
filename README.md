# ER605 Manager

An unofficial Android app for the TP-Link ER605 router in standalone mode, with no Omada controller needed.

> **Not a TP-Link product.** This is an independent hobby project. It has no connection to TP-Link or Omada, and neither has approved, sponsored or reviewed it. Please read the [disclaimer](#disclaimer) before you use it.

## Screenshots

| | | |
|---|---|---|
| <img src="docs/home.jpg" width="240" alt="Home page with internet status, CPU and memory"> | <img src="docs/devices.jpg" width="240" alt="List of devices with their addresses"> | <img src="docs/icons.jpg" width="240" alt="Choosing an icon for a device"> |
| <img src="docs/vpn.jpg" width="240" alt="WireGuard and dynamic DNS switches"> | <img src="docs/schedule.jpg" width="240" alt="Setting up a weekly restart"> | <img src="docs/more-dark.jpg" width="240" alt="More page in the dark theme"> |

These were taken with the pretend router, so the devices and addresses are made up.

## What it does

**Home**
- Internet status for each connection, CPU and memory, uptime and ports.

**Devices**
- See who has an address, and search by name, IP or MAC address.
- Give a device a name and one of 36 icons. Both follow the MAC address and stay in the app, but a reserved device's name is saved on the router too, with spaces and special characters turned into `_`.
- See when a device joined or last renewed its address, how long the lease has left, and the network's lease time.
- Reserve an address, or block a device.

**Network**
- Change DHCP ranges, lease times and DNS.
- Name your internet connections, for example after your providers. The names stay in the app and show wherever it mentions the connection.
- WAN and LAN addresses are view-only.

**VPN**
- Turn WireGuard and dynamic DNS on and off.
- Add a WireGuard device, then scan its QR code or save its setup as a file.

**More**
- **Firmware**: find, check and install updates. The app looks for a new version when it opens, and shows TP-Link's release notes.
- **Backup**: save the router's settings to a file, with an optional password, which can be your router password.
- **Restarts**: now, or by day, week or month.
- **Blocked devices**: every blocked device in one place, even after its lease ends.
- **Firewall**: access rules and address groups.
- **Data usage**: live download and upload speed for each device, and how much data it has used. Off until you turn it on.
- **Speed limits**: for a network or a single device.
- **Load balancing and failover**: share traffic between connections, or keep one in reserve.
- **UPnP** and **port forwarding**.

**Settings** (the gear at the top)
- Light or dark theme, or the same as the phone.
- App lock with fingerprint, face or the phone's screen lock.
- Fibre ONT monitoring, described below.

### Data usage

The router normally passes traffic through a hardware shortcut that skips its per-device counters. Turning on monitoring gives each network a 999 Mbps limit, which sends the traffic through the processor so that it's counted. That uses more CPU and may slow very fast connections. Turning it off removes those limits and leaves your own alone. Traffic between devices on the same network isn't counted.

### Fibre signal

If your fibre comes in through a TP-Link XZ000-G7 ONT, the app can show its RX power next to each connection, with a warning when the signal is weak. It also shows a history, TX power, temperature, voltage, CPU, memory and uptime. Turn it on in Settings and add each ONT's address and password.

## What it works with

| | |
|---|---|
| Router | ER605 v2 in standalone mode, firmware 2.4.5 and 2.4.10 |
| ONT (optional) | TP-Link XZ000-G7 |
| Phone | Android 10 or later |

Other hardware versions, other firmware and routers managed by an Omada controller are untested. It works away from home too, over a VPN to your network.

TP-Link has no public API for this, so the app sends the same requests as the router's own web page. A firmware update can break it. Back up the router before you make changes, and keep its web page at hand in case something doesn't work.

## Install

Add this repository's URL to [Obtainium](https://github.com/ImranR98/Obtainium), or download the APK from [Releases](https://github.com/3d33p/er605-manager/releases).

## Privacy and safety

- **No cloud, account or tracking.** The app talks only to your router and any ONTs you add. The one exception is TP-Link's site: the app reads its public firmware page when it opens, and downloads firmware when you ask it to.
- **Passwords** are encrypted with a key held by Android. If the router or an ONT refuses one, the app asks you for it again and doesn't retry by itself, because repeated failures lock the device.
- **The router's certificate** is self-signed, so the app remembers it on first use and warns you if it changes.
- **ONTs have no encryption**, so an ONT password travels to it as plain text. The app sends it only to a private address that answers like an XZ000-G7. Use a password you don't use elsewhere.
- **App lock** guards the app's screen. Anyone who knows your phone's PIN can also open it.
- **WireGuard codes and files** hold a private key. Anyone who gets one can join your network.
- **Firmware** is installed only if it comes from TP-Link's page for your exact hardware version, arrives undamaged, is labelled with the right model, region, version and hardware family, and you've saved a backup first. Its contents are encrypted, so the final check is the router's own.
- **One sign-in at a time** is all the router allows, so the app signs out when you leave it.

## Disclaimer

- This is an unofficial, independent project. It is not affiliated with, endorsed by, sponsored by or supported by TP-Link or Omada.
- "TP-Link", "Omada" and product names such as ER605 and XZ000-G7 are trademarks of their owners. They're used here only to say what the app works with.
- Please don't ask TP-Link for help with this app. Report problems in this repository's [issues](https://github.com/3d33p/er605-manager/issues) instead.
- The app changes real settings on your router and can install firmware on it. A mistake, a bug or an interrupted update could cut off your internet, lock you out, or leave the router needing a reset or repair. It might also affect your warranty.
- The app is provided as is, without a warranty of any kind. You use it at your own risk, and the author isn't responsible for any damage or loss that comes from it.
- Use it only with equipment you own or have permission to manage.

## Development

`tools/mock_router.py` is a pretend router to test against (sign in with `admin` / `test-password`). It also runs a pretend ONT on the next port, with the password `ont-password !`. `tools/er605_probe.py` and `tools/ont_probe.py` save the data format of a real router or ONT, with secrets masked, without changing anything.

Pushing to `ci-check` walks through the whole app on an emulator against the pretend router.

To release, raise `VERSION_NAME` and `VERSION_CODE` in `gradle.properties` and push to `main`. The signing key is read from the `SIGNING_KEY` repository secret, as `password:base64-of-the-PKCS12-keystore`.

## Credits

The sign-in method was worked out by [omada-gateway-client](https://github.com/Mahocke/omada-gateway-client) (MIT). Icons are Google's [Material Symbols](https://fonts.google.com/icons), under the Apache License 2.0.

## Licence

Copyright (C) 2026 3d33p

ER605 Manager is free software under the [GNU General Public License, version 3](LICENSE). You can use, study, change and share it. If you share a changed version, you must share its source code under the same licence. It comes without any warranty.

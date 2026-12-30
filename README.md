# ER605 Manager

An Android app for the TP-Link ER605 router in standalone mode, with no Omada controller needed.

- **Home**: internet status for each WAN, CPU and memory, uptime, and a restart button.
- **Devices**: who has an address, with search. Tap one to reserve its IP.
- **Ports**: add, edit, switch and delete port forwarding rules.
- **Network**: change DHCP ranges, lease times and DNS. WAN and LAN addresses are view-only.
- **VPN**: WireGuard peers and dynamic DNS, with on and off switches.

> **Early version.** 0.1 is view-only apart from restarting the router. Editing follows once the save formats are confirmed on a real router. TP-Link has no public API for this, so the app uses the same requests as the router's web page. A firmware update can break it.

## How it stays safe

- The app talks only to your router. There is no cloud, account or tracking.
- The router signs its own certificate, so the app remembers it on first use and warns you if it changes.
- The password is encrypted with a key held by Android. If the router refuses it, the app asks you again and never retries by itself, because repeated failures lock the router.
- The router allows one sign-in at a time, so the app signs out when you leave it.

It works away from home too, over a VPN to your network.

## Install

Add this repository's URL to [Obtainium](https://github.com/ImranR98/Obtainium), or download the APK from Releases. Needs Android 10 or later.

## Development

`tools/mock_router.py` is a pretend router to test against (sign in with `admin` / `test-password`). `tools/er605_probe.py` saves the data format of a real router, with secrets masked, without changing anything.

To release, raise `VERSION_NAME` and `VERSION_CODE` in `gradle.properties` and push to `main`. The signing key is read from the `SIGNING_KEY` repository secret, as `password:base64-of-the-PKCS12-keystore`.

## Credits

The sign-in method was worked out by [omada-gateway-client](https://github.com/Mahocke/omada-gateway-client) (MIT). Icons are Google's [Material Symbols](https://fonts.google.com/icons), under the Apache License 2.0.

Not affiliated with or endorsed by TP-Link.

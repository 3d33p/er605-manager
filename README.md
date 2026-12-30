# ER605 Manager

An Android app for the TP-Link ER605 router in standalone mode, with no Omada controller needed.

- **Home**: internet status for each WAN, CPU and memory, uptime, firmware update check, and a restart button.
- **Devices**: who has an address, with search. Tap one to reserve its IP.
- **Ports**: add, edit, switch and delete port forwarding rules.
- **Network**: change DHCP ranges, lease times and DNS. WAN and LAN addresses are view-only.
- **VPN**: WireGuard peers and dynamic DNS, with on and off switches.
- Light and dark themes that follow your phone, or your own choice.

> **Early version.** TP-Link has no public API for this, so the app sends the same requests as the router's web page, matched to ER605 v2 firmware 2.4.5. A firmware update can break it. Back up the router's settings on its web page before you make changes.

## How it stays safe

- The app talks only to your router. The one exception is **Check for firmware update**, which reads TP-Link's download page when you tap it. There is no cloud, account or tracking.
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

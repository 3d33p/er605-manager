# ER605 Manager

An Android app for the TP-Link ER605 router in standalone mode, with no Omada controller needed.

- **Home**: internet status for each WAN, CPU and memory, and uptime.
- **Devices**: who has an address, with search. Tap one to name it, reserve its IP or block it. Names and icons stay in the app, tied to the MAC address.
- **Network**: change DHCP ranges, lease times and DNS. WAN and LAN addresses are view-only, but you can give each internet connection a name in the app.
- **VPN**: WireGuard and dynamic DNS switches. Add a device and scan its QR code with the WireGuard app.
- **More**: firmware updates, settings backup, restarts now or on a schedule, blocked devices, firewall rules and address groups, speed limits, load balancing and failover, UPnP, and port forwarding.
- **Fibre signal**: optional RX power, temperature and history from a TP-Link XZ000-G7 ONT, shown with each connection on Home and in Network.
- **Settings**: the gear at the top, for the theme, ONTs, an optional fingerprint, face or screen lock, and signing out.
- Light and dark themes that follow your phone, or your own choice.

> **Early version.** TP-Link has no public API for this, so the app sends the same requests as the router's web page, matched to ER605 v2 firmware 2.4.5 and also in use on 2.4.10. A firmware update can break it. Back up the router's settings on its web page before you make changes.

## How it stays safe

- The app talks only to your router. The one exception is the firmware update page, which reads and downloads from TP-Link's site when you ask it to. There is no cloud, account or tracking.
- The router signs its own certificate, so the app remembers it on first use and warns you if it changes.
- The password is encrypted with a key held by Android. If the router refuses it, the app asks you again and never retries by itself, because repeated failures lock the router.
- Firmware is only installed if it comes from TP-Link's page for your exact hardware version, arrives undamaged, is labelled with the right model, region, version and hardware family, and you have saved a backup first. The contents are encrypted, so the final check is the router's own.
- ONT passwords are encrypted on the phone too, but the ONT itself has no encryption, so they travel to it as plain text. The app only sends one to a private address that answers like an XZ000-G7, and never retries a refused one.
- The router allows one sign-in at a time, so the app signs out when you leave it.

It works away from home too, over a VPN to your network.

## Install

Add this repository's URL to [Obtainium](https://github.com/ImranR98/Obtainium), or download the APK from Releases. Needs Android 10 or later.

## Development

`tools/mock_router.py` is a pretend router to test against (sign in with `admin` / `test-password`). `tools/er605_probe.py` and `tools/ont_probe.py` save the data format of a real router or ONT, with secrets masked, without changing anything.

To release, raise `VERSION_NAME` and `VERSION_CODE` in `gradle.properties` and push to `main`. The signing key is read from the `SIGNING_KEY` repository secret, as `password:base64-of-the-PKCS12-keystore`.

## Credits

The sign-in method was worked out by [omada-gateway-client](https://github.com/Mahocke/omada-gateway-client) (MIT). Icons are Google's [Material Symbols](https://fonts.google.com/icons), under the Apache License 2.0.

Not affiliated with or endorsed by TP-Link.

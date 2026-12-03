<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="WhiteGame icon">

# WhiteGame

**A gaming VPN client and network optimizer for Android, Windows and Linux.**
Measure your route first, then connect the tunnel, DNS and relay that are actually fastest for your games.

[![Pipeline](https://github.com/WhiteDNS/whitegame/actions/workflows/pipeline.yml/badge.svg?branch=main)](https://github.com/WhiteDNS/whitegame/actions/workflows/pipeline.yml)
[![Latest release](https://img.shields.io/github/v/release/WhiteDNS/whitegame?label=release&color=0f8a5f)](https://github.com/WhiteDNS/whitegame/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/WhiteDNS/whitegame/total?color=0f8a5f)](https://github.com/WhiteDNS/whitegame/releases)
![Platforms](https://img.shields.io/badge/platforms-Android%20%7C%20Windows%20%7C%20Linux-informational)
![Engines](https://img.shields.io/badge/engines-WireGuard%20%7C%20AmneziaWG%20%7C%20Xray-informational)

[**Download**](#download) · [**Guides**](#guides) · [**Screenshots**](#screenshots) · [**فارسی**](README.fa.md) · [Technical docs](README-technical.md)

<img src="docs/images/desktop-status.png" width="860" alt="WhiteGame desktop: connected to a tunnel through a relay, with live latency and session statistics">

</div>

## Why WhiteGame

Most VPN apps connect you and hope for the best. WhiteGame measures first: it
compares your saved tunnels, DNS resolvers and relay paths against the servers of
the games you play, then keeps the connection healthy while you are in a match.

| Feature | What it does |
| --- | --- |
| **Three engines, one app** | WireGuard, AmneziaWG (junk packets, header obfuscation and I1–I5 signature packets) and Xray (VLESS, VMess, Trojan, Shadowsocks). Import a `.conf` file, a `wireguard://` link or a subscription URL; export any WireGuard profile as a file or QR code. |
| **Live route probe** | Choose a catalog endpoint with **Use for probe** on desktop or **Follow in match** on Android. The app shows the latest probe result. Android also shows it in the VPN notification. |
| **Automatic failover** | **Switch on timeout** moves to the next fastest saved tunnel (or the other relay path) the moment the current one stops answering. **Reconnect automatically** retries stale handshakes. |
| **Competitive mode** | Only your games use the tunnel, with faster drop detection and a 15 s keepalive. Everything else stays on your normal connection. |
| **DNS scanner** | Tests a 500-resolver list with real DNS queries, ranks them by latency, jitter and loss, and applies a primary and secondary pair in one tap. Shows your public IP for DNS services that need it registered. |
| **Game catalog** | 365+ titles across PC, mobile and consoles (PlayStation Network, Xbox network). Scans your device for installed games and compares HTTPS delay to their publisher endpoints across every route. |
| **Cloudflare WARP** | Generates keys on the device, registers a WARP profile and scans WARP endpoints to save the fastest one. Reserved bytes are handled for you. |
| **Share with consoles** | Android exposes the tunnel as a LAN proxy for PlayStation and PCs. Windows shares the tunnel to an adapter so Xbox, PlayStation and Switch send game traffic through it too. |
| **Relay path** | Put a small relay you control (for example a domestic VPS) in front of a foreign exit, and let the app compare **direct vs relay** and pick the faster path. |
| **Self-hosted WireGuard** | Enroll a phone on your own WireGuard server with a token. The private key never leaves the device. |
| **English and Persian** | Full right-to-left Persian interface, light and dark themes. |

## Download

Also in the [WhiteDNS F-Droid repository](https://whitedns.github.io/WhiteDNS-F-Droid/), which installs the right APK for your phone and keeps it updated.

Every release is built, tested and signed by the [pipeline](https://github.com/WhiteDNS/whitegame/actions/workflows/pipeline.yml).
Get the files from the [latest release](https://github.com/WhiteDNS/whitegame/releases/latest).

| Platform | File | Requirements |
| --- | --- | --- |
| Android (most phones) | `WhiteGame-<version>-arm64-v8a.apk` | Android 6.0+ (Xray and WARP scans need 7.0+) |
| Android (older 32-bit phones) | `WhiteGame-<version>-armeabi-v7a.apk` | Android 6.0+ |
| Android (any device, larger) | `WhiteGame-<version>-universal.apk` | Android 6.0+ |
| Android (emulators, Chromebooks, x86 tablets) | `WhiteGame-<version>-x86_64.apk` or `-x86.apk` | Android 6.0+ |
| Windows | `WhiteGame-Windows-x64-<version>.zip` | Windows 10 or 11, x64 |
| Linux | `WhiteGame-Linux-x64-<version>.tar.gz` | x86-64 with systemd-resolved |

Not sure which Android file? Take the **universal** APK. Every APK is signed with
the same release key, so a new version installs over the old one and keeps your
tunnels.

**Windows:** extract the ZIP and run `WhiteGame.exe`. Java, Xray and Wintun are
bundled. Install [WireGuard for Windows](https://www.wireguard.com/install/) for
standard WireGuard tunnels, or the [AmneziaWG client](https://github.com/amnezia-vpn/amneziawg-windows-client/releases)
for AmneziaWG. **Linux:** extract and run `WhiteGame/bin/WhiteGame`.
[Desktop guide](desktop/README.md)

## Guides

| Guide | What it covers |
| --- | --- |
| [Getting started](docs/guides/getting-started.md) | Install, add your first tunnel, connect, read the status screen |
| [Pick the fastest route](docs/guides/fastest-route.md) | Network optimizer, live ping, failover and competitive mode |
| [DNS](docs/guides/dns.md) | Scan resolvers, apply primary and secondary DNS, public IP registration |
| [Cloudflare WARP](docs/guides/warp.md) | Create a WARP profile and scan for the best endpoint |
| [Play on PlayStation, Xbox or PC](docs/guides/console-sharing.md) | LAN proxy on Android, adapter sharing on Windows, router notes |
| [Relay path](docs/guides/relay.md) | Run a UDP relay and compare it with the direct path |
| [Self-hosted WireGuard server](server/README.md) | Provisioning API, enrollment tokens, deployment |
| [Troubleshooting](docs/guides/troubleshooting.md) | Common errors and what they mean |

## Screenshots

### Android

<table>
  <tr>
    <td align="center"><img src="docs/images/android-connect.png" width="200" alt="Connect screen"><br><sub>Connect</sub></td>
    <td align="center"><img src="docs/images/android-tunnels.png" width="200" alt="Tunnels screen"><br><sub>Tunnels</sub></td>
    <td align="center"><img src="docs/images/android-dns.png" width="200" alt="DNS scanner"><br><sub>DNS scanner</sub></td>
    <td align="center"><img src="docs/images/android-games.png" width="200" alt="Game catalog"><br><sub>Games</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/images/android-settings.png" width="200" alt="Settings"><br><sub>Settings</sub></td>
    <td align="center"><img src="docs/images/android-dark.png" width="200" alt="Dark theme"><br><sub>Dark theme</sub></td>
    <td align="center"><img src="docs/images/android-fa-connect.png" width="200" alt="Persian interface"><br><sub>فارسی</sub></td>
    <td align="center"><img src="docs/images/android-fa-dns.png" width="200" alt="Persian DNS scanner"><br><sub>فارسی · DNS</sub></td>
  </tr>
</table>

### Desktop

<table>
  <tr>
    <td><img src="docs/images/desktop-tunnels.png" alt="Desktop tunnels page"><br><sub>Tunnels, relays and endpoint scans</sub></td>
    <td><img src="docs/images/desktop-dns.png" alt="Desktop DNS page"><br><sub>DNS scanner</sub></td>
  </tr>
  <tr>
    <td><img src="docs/images/desktop-games.png" alt="Desktop games page"><br><sub>Installed games and route comparison</sub></td>
    <td><img src="docs/images/desktop-settings.png" alt="Desktop settings page"><br><sub>Console sharing, LAN proxy and engines</sub></td>
  </tr>
  <tr>
    <td><img src="docs/images/desktop-light.png" alt="Desktop light theme"><br><sub>Light theme</sub></td>
    <td><img src="docs/images/desktop-fa-status.png" alt="Desktop in Persian"><br><sub>فارسی</sub></td>
  </tr>
</table>

## Privacy

WhiteGame has no account, no analytics and no ads. Tunnel keys are generated and
stored on your device. The app contacts only the servers you configure, the
endpoints it measures, and the public catalog and DNS lists it downloads when you
press **Update**. WARP registration talks to Cloudflare only after you accept
their terms.

## Build and contribute

```bash
./gradlew testDebugUnitTest assembleDebug   # Android
./gradlew -p desktop test                   # Desktop
python3 -m unittest discover -s server/tests # Provisioning server
```

Every push to `main` runs the full test matrix on Android, Windows, Ubuntu 24.04
and 26.04, then versions, signs and publishes a release automatically. See the
[technical docs](README-technical.md), [contributing guide](CONTRIBUTING.md) and
[security policy](SECURITY.md).

## Credits

WireGuard is a registered trademark of Jason A. Donenfeld. WhiteGame bundles
WireGuard, AmneziaWG, Xray and Wintun under their own licenses; see
[third-party notices](NOTICE.md).

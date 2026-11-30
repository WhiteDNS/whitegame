# Getting started

[Guides](../../README.md#guides) › Getting started

## 1. Install

| Platform | Steps |
| --- | --- |
| Android | Download an APK from the [latest release](https://github.com/WhiteDNS/whitegame/releases/latest) and open it. Allow installs from your browser or file manager if Android asks. `arm64-v8a` fits most phones; `universal` fits every phone. |
| Windows | Extract `WhiteGame-Windows-x64-<version>.zip` and run `WhiteGame.exe`. Keep the folders next to the executable. Install [WireGuard for Windows](https://www.wireguard.com/install/) or the [AmneziaWG client](https://github.com/amnezia-vpn/amneziawg-windows-client/releases) for those tunnel types; Xray and WARP work with the bundled engine. |
| Linux | Extract `WhiteGame-Linux-x64-<version>.tar.gz` and run `WhiteGame/bin/WhiteGame`. Install `wireguard-tools` (and `awg-quick` for AmneziaWG). |

Updates install over the previous version and keep your tunnels and settings.

## 2. Add a tunnel

1. Open **Tunnels** and press **New tunnel**.
2. Paste the config from your provider into **Configuration**, or press **Import file** to open a `.conf`.
   WhiteGame accepts:
   - WireGuard and AmneziaWG `.conf` text
   - `wireguard://` and `wg://` links
   - Xray links: `vless://`, `vmess://`, `trojan://`, `ss://`
3. Give it a name and press **Save tunnel**.

<img src="../images/android-tunnels.png" width="260" alt="Tunnels screen with three saved profiles">

Have a list of servers from your provider? Put its link in **Subscription URL**,
press **Load list**, then **Rank by ping** and add the fastest ones.

## 3. Connect

Go back to **Connect** and press **Connect**. The first time, Android asks you to
allow a VPN connection; Windows asks for administrator approval.

The status card shows the live latency graph. **Session** shows the handshake
age, data used and throughput. The tunnel picker under the button switches
between saved profiles.

<img src="../images/android-connect.png" width="260" alt="Connect screen">

## 4. Next steps

- [Pick the fastest route](fastest-route.md) for your games
- [Choose a DNS resolver](dns.md)
- [Share the tunnel with a console](console-sharing.md)

# WhiteGame desktop

[Back to WhiteGame](../README.md)

The desktop app runs on Windows 10 and 11 (x64) and x86-64 Linux. It has the
same four pages as Android, **Connect**, **Tunnels**, **Network** and
**Settings**, in English or Persian with light and dark themes.

![WhiteGame desktop connected through a relay](../docs/images/desktop-status.png)

## Install

**Windows.** Extract `WhiteGame-Windows-x64-<version>.zip` from the
[latest release](https://github.com/WhiteDNS/whitegame/releases/latest) and run
`WhiteGame.exe`. Keep the folders next to the executable: they hold Java,
Xray and Wintun. Profiles and settings are saved under `%LOCALAPPDATA%\WhiteGame`.

**Linux.** Extract `WhiteGame-Linux-x64-<version>.tar.gz` and run
`WhiteGame/bin/WhiteGame`. The archive includes Java and Xray. Profiles and
settings are saved under `$XDG_DATA_HOME/whitegame`, by default
`~/.local/share/whitegame`.

## Tunnel engines

| Profile | Windows | Linux |
| --- | --- | --- |
| Xray | Bundled Xray and Wintun | Local HTTP and SOCKS5 proxy |
| WARP with Reserved bytes | Bundled Xray and Wintun | Import and test only |
| Standard WireGuard | [WireGuard for Windows](https://www.wireguard.com/install/) | `wg-quick` from `wireguard-tools` |
| AmneziaWG | [AmneziaWG Windows client](https://github.com/amnezia-vpn/amneziawg-windows-client/releases) | `awg-quick` and its kernel or userspace engine |

**Settings › Engines** shows what WhiteGame found. For a nonstandard install,
set `WHITEGAME_WIREGUARD`, `WHITEGAME_AMNEZIAWG` or `WHITEGAME_XRAY` to the
executable's full path and restart WhiteGame. An alternate Xray needs
`wintun.dll` next to `xray.exe`.

The window runs with normal user rights. On Windows the first connection installs
the **WhiteGame Network** service, with one administrator approval: WhiteGame
copies itself to `C:\Program Files\WhiteGame` and the service, running as SYSTEM,
starts tunnels, changes DNS and shares the tunnel without asking again. A new
version updates the service with one more approval. **Settings › Engines ›
Network service** shows its state and removes it. Linux uses PolicyKit for the
same changes, so a desktop authentication agent must be running.

Closing the window keeps WhiteGame in the notification area, with the tunnel
running; right-click the tray icon to connect, disconnect, pick a tunnel or quit.

## Pages

**Connect.** Start or stop the selected tunnel, watch live latency and the
session (handshake age, data used, active path *direct* or *via relay*), and run
the network optimizer. Press <kbd>Ctrl</kbd>+<kbd>Enter</kbd> to connect or
disconnect from anywhere in the app.

**Tunnels.** Create, import and edit WireGuard, AmneziaWG and Xray profiles;
export WireGuard-format profiles as a file or QR code; load and rank a
subscription; set a [relay path](../docs/guides/relay.md) and compare
**direct vs relay**; run a WireGuard [endpoint scan](../docs/guides/warp.md);
create a WARP or [self-hosted](../server/README.md) profile.

![Tunnels page](../docs/images/desktop-tunnels.png)

**Network › DNS.** Test the resolver list, add your own resolvers, set primary and
secondary DNS for this PC (or for the tunnel while one is connected), check your
public IP, and restore system DNS. [DNS guide](../docs/guides/dns.md)

**Network › Games.** Finds installed Steam titles and, on Windows, Epic Games and
registered apps that match the catalog. Compares HTTPS delay to each game's
publisher endpoints across routes. **Use for probe** selects a catalog endpoint
for the live TCP or TLS route probe. [Route guide](../docs/guides/fastest-route.md)

**Settings.** Connection behaviour (switch on timeout, competitive mode,
auto-reconnect, kill switch, split by `AllowedIPs`), DNS override, **Share with
console** (Windows adapter sharing for Xbox, PlayStation and Switch), **LAN
proxy for PlayStation and PCs**, detected engines, language, theme and the
event log. [Console guide](../docs/guides/console-sharing.md)

## Linux notes

- Tunnel DNS is applied to the tunnel adapter through `systemd-resolved` when
  available. Systems using `resolvconf` rely on the tunnel tool's own DNS hook.
- **Use DNS** changes the default-route adapter through `systemd-resolved`.
  **Restore system DNS**, or closing WhiteGame, puts the previous values back.
- Xray runs as a local proxy under your user account. Connect an Xray profile and
  enter the HTTP or SOCKS5 address shown in Connect in the applications you
  want to route. WireGuard and AmneziaWG provide device-wide or AllowedIPs routing.
- Console sharing over IPv4 uses `iptables`. The separate kill switch is
  available on Windows.

## Build from source

With JDK 17, from the repository root:

```powershell
# Windows x64
.\gradlew.bat -p desktop test
.\desktop\package.ps1
```

```bash
# Linux x64 (runs the tests, then packages)
bash desktop/package-linux.sh
```

The packaging scripts verify the Xray archive's SHA-256 digest and write the
portable package to `dist/`. Release packages are built by the
[pipeline](../README-technical.md#release-pipeline), not by hand.

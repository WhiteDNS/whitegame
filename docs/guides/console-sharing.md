# Play on PlayStation, Xbox or PC

[Guides](../../README.md#guides) › Console sharing

Consoles cannot run a VPN app. WhiteGame shares its tunnel with them in two ways.

| Method | Runs on | Works for | Game traffic (UDP) |
| --- | --- | --- | --- |
| LAN proxy | Android or desktop | PlayStation, PCs, routers with an HTTP proxy option | No: store, login, chat and downloads only |
| Adapter sharing | Windows | Xbox, PlayStation, Switch, anything with a cable or Wi-Fi | Yes |

## LAN proxy (Android)

1. Connect a tunnel.
2. Put the console and the phone on the same Wi-Fi, or connect the console to
   the phone's hotspot.
3. Open **Settings › Share with console** and turn on **Share tunnel over Wi-Fi**.
4. The **Proxy server** rows list one address per network, for example
   `192.168.43.1:8899`. Tap one to copy it.
5. Enter that address and port as the proxy on the device:

| Device | Where |
| --- | --- |
| PlayStation | Settings › Network › Set Up Internet Connection › your network › Advanced Settings › Proxy Server › Use |
| Windows PC | Settings › Network & internet › Proxy › Manual proxy setup |
| Router | Only models with an HTTP proxy option |
| Xbox | No proxy setting. Use adapter sharing on Windows. |

Turn on **Ignore battery restrictions** so Android keeps the proxy running with
the screen off. **Devices using it** shows how many devices are connected.

The desktop app has the same option under **Settings › LAN proxy for PlayStation
and PCs**.

## Adapter sharing (Windows)

This sends all of the console's traffic, including game UDP, through the tunnel.

1. Connect a tunnel in WhiteGame.
2. Connect the console to the PC: turn on Windows *Mobile hotspot*, or plug the
   console into a second network adapter.
3. Open **Settings › Share with console**, press **Refresh adapters** and pick the
   adapter the console uses (the hotspot is usually
   *Microsoft Wi-Fi Direct Virtual Adapter*).
4. Press **Share here**. Windows asks for administrator approval. **Stop sharing**
   turns it off.

<img src="../images/desktop-settings.png" width="720" alt="Desktop settings with console sharing and LAN proxy">

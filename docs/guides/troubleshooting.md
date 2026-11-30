# Troubleshooting

[Guides](../../README.md#guides) › Troubleshooting

Start with **Settings › Log**. It lists every connection, drop, switch and
DNS change, and **Copy log** puts it on the clipboard for a bug report.

| Symptom | Cause and fix |
| --- | --- |
| `Config error: ...` | The profile is incomplete or malformed. Check `PrivateKey`, `Address`, `PublicKey` and `Endpoint`, or get the config again from your provider. The message names the field that failed. |
| Connected, but **Handshake** stays at *none yet* | The server or its UDP port does not answer from your network. Try another endpoint (WARP: run an [endpoint scan](warp.md)), a [relay](relay.md), or an AmneziaWG profile. |
| Connects, then drops every few minutes | Turn on **Reconnect automatically** and **Switch on timeout**. On Android also turn on **Ignore battery restrictions**. |
| Websites work, game login does not | Usually DNS. Run the [DNS scanner](dns.md) and apply a resolver from **Best for logins**. |
| DNS resolver never answers | Some services answer only registered IPs. Register the address from **Check public IP**. |
| Console cannot reach the proxy | Both devices must be on the same network. Use the proxy address for that network, and keep the phone screen-on or battery restrictions off. See [console sharing](console-sharing.md). |
| Windows: WireGuard tunnel will not start | Install [WireGuard for Windows](https://www.wireguard.com/install/) (or the AmneziaWG client for AmneziaWG). **Settings › Engines** shows what WhiteGame detected. For a nonstandard install set `WHITEGAME_WIREGUARD`, `WHITEGAME_AMNEZIAWG` or `WHITEGAME_XRAY` to the executable's full path. |
| Linux: DNS change fails | WhiteGame needs `systemd-resolved` and a PolicyKit agent for the approval prompt. |
| Android update will not install | Only APKs from this repository's releases share the release key. Uninstall a build from elsewhere first (this deletes its tunnels). |

Still stuck? [Open an issue](https://github.com/WhiteDNS/whitegame/issues/new/choose)
with the event log, your platform and the app version (**Settings › App version**).
Remove keys and server addresses from anything you paste.

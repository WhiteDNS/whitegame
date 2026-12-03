# Pick the fastest route

[Guides](../../README.md#guides) › Fastest route

WhiteGame measures before it connects. These tools work together.

## Network optimizer

On **Connect**, press **Analyze network**. WhiteGame sends a
series of probes over your current path, reports latency, jitter and loss, rates
the connection, tells you what to try next and suggests a DNS resolver. Results
change with your ISP, time of day and server load, so run it again when a match
feels laggy.

To compare **tunnels**, use the game route comparison below, or load a
subscription in **Tunnels** and press **Rank by ping**.

## Compare routes to publisher endpoints

1. Open **Network › Games** and press **Scan device** (Android) or **Scan for
   games** (desktop). Installed games from the 365-title catalog appear under
   **My games** / **Installed only**.
2. Open a game and compare routes. WhiteGame measures HTTPS delay to the game's
   publisher endpoints through each DNS and saved tunnel. This estimates
   connection setup to the game's services; it is not in-match UDP ping.
3. On desktop, press **Use for probe** to set the live route probe to a catalog
   endpoint. The connection panel shows its protocol and address. On Android,
   press **Follow in match** to sample a catalog endpoint in **Connect** and in
   the VPN notification.

<img src="../images/desktop-games.png" width="720" alt="Desktop games page comparing routes">

On desktop, **Find and apply route** checks the device's current route and up to four saved IPv4 TUN profiles. It first checks a shared publisher HTTPS endpoint and then measures UDP replies from `stun.cloudflare.com:3478`. Among routes that pass both checks, it ranks lower UDP loss, p95 latency and jitter first. The app retests a selected tunnel after applying it and disconnects it if verification fails. It supports Xray in a TUN mode on Windows and eligible standard WireGuard profiles on Windows and Linux. The selected profile applies its saved traffic scope. These tests measure publisher reachability and a separate UDP destination. Match latency depends on the actual game server. [Cloudflare STUN documentation](https://developers.cloudflare.com/realtime/turn/)

## Test a controlled UDP route

In **Network › Games › UDP route test**, enter the numeric IP address and port of a STUN server you control, then choose **Test device route**. Use `IP:port` for IPv4 and `[IP]:port` for IPv6. When a desktop local Xray proxy is active, **Test local proxy** checks the same endpoint over SOCKS5. On Android the device test uses WhiteGame's app route, which can differ from the game's route when app-specific VPN rules are active. Use **Copy UDP report** to share the sample count and statistics. The report omits both the target IP and the IP observed by STUN.

Keep the endpoint, game region, profile and local network the same when comparing TUN with TUN + System Proxy. Check login and the game's own match statistics for each run. For a project-controlled endpoint, use a maintained Coturn instance in `stun-only` mode on its own listener. Scope firewall access to the test participants and keep the host's existing TURN service configuration separate. [STUN protocol](https://www.rfc-editor.org/rfc/rfc8489.html) · [Coturn configuration](https://github.com/coturn/coturn/blob/master/examples/etc/turnserver.conf)

## Keep the connection alive

Open **Settings › Connection**:

| Setting | What it does |
| --- | --- |
| **Switch on timeout** | When the current tunnel stops answering, moves to the next fastest saved tunnel. With a relay set, the other path (direct or relay) is tried first. |
| **Reconnect automatically** | Retries up to 3 times when the handshake goes stale. |
| **Competitive mode** | Only your games use the tunnel, with faster drop detection and a 15 s keepalive. Everything else uses your normal connection. |
| **Block traffic while connected** | Kill switch. On Android also turn on *Always-on VPN* in system settings for full protection. |
| **Ignore battery restrictions** | Android only. Stops the system from pausing the tunnel, live ping and console sharing when the screen is off. |

The **Log** section at the bottom of Settings lists connections, drops, switches
and DNS changes since the app opened. **Copy log** when you report a problem.

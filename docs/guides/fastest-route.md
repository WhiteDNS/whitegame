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

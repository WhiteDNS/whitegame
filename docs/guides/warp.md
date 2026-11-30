# Cloudflare WARP

[Guides](../../README.md#guides) › WARP

WhiteGame can create a free Cloudflare WARP profile and find the WARP endpoint
that works best from your network.

## Create a profile

1. Open **Tunnels › WARP setup / endpoint scan** (desktop: **WARP setup**).
2. Press **Read Cloudflare terms**, then **Accept Cloudflare terms** if you agree.
   Nothing is sent to Cloudflare before you accept.
3. Leave **Test endpoints during setup** on and press **Create WARP profile**.
   WhiteGame generates the key on your device, registers only the public key,
   tests the endpoints Cloudflare returns and saves the fastest one that
   completes a probe.
4. Connect it like any other tunnel.

Pressing **Create / refresh profile** again reuses your existing WARP key.

## Scan your own endpoint list

WARP and some WireGuard servers answer on many IPs and ports. When the default
one is blocked or slow:

1. Select the profile and open the endpoint scan.
2. Enter one `host:port` or `[IPv6]:port` per line.
3. Press **Scan endpoints**. Each probe completes HTTPS over an authenticated
   WireGuard tunnel, so a result means the endpoint really works, not only that
   it answered a ping.
4. Press **Use best** to save the fastest endpoint for the next connection.

Endpoint scans need Android 7.0 or later.

## Notes

- WARP uses three *Reserved* bytes per packet. WhiteGame adds them for you on
  Android and with the bundled Xray engine on Windows.
- If registration fails on your network, import a WARP `.conf` made elsewhere
  with **New tunnel**; the WARP template fills the right fields.

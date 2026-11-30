# Relay path

[Guides](../../README.md#guides) › Relay path

A relay is a small UDP forwarder you run on a server with a better route to you
than the tunnel server has, for example a domestic VPS in front of a foreign
exit. Packets stay encrypted end to end: the relay holds no keys and forwards
only to the one target you give it.

```
phone / PC ──► relay (domestic VPS) ──► WireGuard server (abroad) ──► game
          └──────────── direct path ───────────────►┘
```

## 1. Run the relay

On the relay host (Python 3.10+, no WireGuard tools needed):

```sh
sudo install -d /opt/whitegame/server
sudo install -m 0644 server/relay.py /opt/whitegame/server/relay.py
printf 'RELAY_LISTEN=0.0.0.0:51820\nRELAY_TARGET=vpn.example.com:51820\n' | sudo tee /etc/whitegame-relay.env
sudo install -m 0644 server/deploy/whitegame-relay.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now whitegame-relay
```

Open the listen port for UDP in the relay's firewall. Full options are in the
[server guide](../../server/README.md#host-relay-path-optional-udp-relay).

## 2. Use it in WhiteGame

1. Edit a WireGuard or AmneziaWG tunnel (desktop: **Add relay** on the tunnel).
2. Enter the relay's `host:port` in **Relay path** and save.
3. Press **Test direct vs relay** (standard WireGuard). WhiteGame measures both
   paths and connects through the faster one. **Connect** shows *via relay* or
   *direct path*.

With **Switch on timeout** on, a path that stops answering is replaced by the
other one before another tunnel is tried.

Xray links and configs with more than one peer cannot use a relay.

<img src="../images/desktop-tunnels.png" width="720" alt="Desktop tunnels page with a relay set">

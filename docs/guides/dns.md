# DNS

[Guides](../../README.md#guides) › DNS

A slow or blocked resolver makes game logins, store pages and matchmaking feel
broken even when the tunnel is fast. WhiteGame tests resolvers with real DNS
queries and counts wrong or missing answers as failures.

## Find the fastest resolver

1. Open **Network › DNS**.
2. Press **Test all** (Android) or **Test all resolvers** (desktop). The list is
   ranked by latency once jitter and loss are counted.
3. Press **Use** next to a resolver in **Best for logins**.

<img src="../images/android-dns.png" width="260" alt="DNS scanner results">

**Update list** downloads the latest resolver list. On desktop you can also add
your own resolvers and search by provider or IP.

## Set primary and secondary DNS

Type one or two addresses into **Primary and secondary DNS**, for example
`178.22.122.100, 185.51.200.2`, then press **Apply**. The second address is used
when the first does not answer.

- While a tunnel is connected, the DNS applies inside the tunnel. The DNS page
  shows the servers configured on the tunnel.
- With no tunnel, Android routes only DNS through a local VPN; desktop changes
  the system resolver. **Android default** / **Restore system DNS** undoes it.
- Android shows which resolver answered the last request. Windows confirms the
  addresses it reads back from the active network adapters.

## Services that need your IP registered

Some DNS services answer only IP addresses registered in their dashboard. Press
**Check public IP**, then **Copy IP**, and register it with the service. While a
tunnel is connected, this is the tunnel's exit IP, so register that one when you
use the DNS through the tunnel.

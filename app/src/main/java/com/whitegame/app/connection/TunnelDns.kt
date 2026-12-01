package com.whitegame.app.connection

import java.net.Inet6Address
import java.net.InetAddress

/** Which resolvers a tunnel uses, shared by Android and desktop so both behave the same. */
object TunnelDns {
    private val fallback = listOf("1.1.1.1", "8.8.8.8")
    private val ipv4 = Regex("(?:\\d{1,3}\\.){3}\\d{1,3}")
    private val ipv6 = Regex("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*")

    /** False for LAN, loopback, link-local and carrier-grade NAT resolvers, which a tunnel server cannot reach. */
    fun reachable(address: String): Boolean {
        val text = address.trim()
        // Numeric only: a host name here would trigger a DNS lookup.
        if (!text.matches(ipv4) && !text.matches(ipv6)) return false
        val ip = runCatching { InetAddress.getByName(text) }.getOrNull() ?: return false
        if (ip.isSiteLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isAnyLocalAddress) return false
        val bytes = ip.address.map { it.toInt() and 0xFF }
        return if (ip is Inet6Address) (bytes[0] and 0xFE) != 0xFC else !(bytes[0] == 100 && bytes[1] in 64..127)
    }

    /**
     * The user's reachable choices first, then the profile's own DNS (public resolvers for a full
     * tunnel without any), so a chosen resolver that refuses the tunnel's exit IP still has a fallback.
     * The profile's DNS is kept as is: a resolver inside the tunnel network is valid there.
     */
    fun servers(chosen: List<String>, profile: List<String>, fullTunnel: Boolean): List<String> =
        (chosen.filter(::reachable) + profile.ifEmpty { if (fullTunnel) fallback else emptyList() }).distinct()
}

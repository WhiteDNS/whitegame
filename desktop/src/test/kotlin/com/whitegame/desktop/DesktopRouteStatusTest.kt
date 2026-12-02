package com.whitegame.desktop

import com.whitegame.app.connection.PingTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class DesktopRouteStatusTest {
    @Test
    fun runningTunnelOnlyShowsConnectedAfterTheCurrentProbeResponds() {
        val running = DesktopState(phase = DesktopPhase.CONNECTED, pingProbe = "TLS · 1.1.1.1:443")
        assertEquals("Waiting for route check", running.routeCheck)
        assertEquals("Tunnel running", running.connectionLabel)
        assertEquals("Connected", running.copy(latencyHistory = listOf(150.0)).connectionLabel)
        val failed = running.copy(latencyHistory = listOf(150.0, null))
        assertEquals("No response", failed.routeCheck)
        assertEquals("Tunnel running", failed.connectionLabel)
    }

    @Test
    fun cloudflareObservationIsHiddenWhenOnlySelectedDestinationsAreRouted() {
        val profile = DesktopProfile("profile", "Example", "WireGuard", "", "", ipv4Default = true, ipv6Default = false)
        val running = DesktopState(phase = DesktopPhase.CONNECTED, activeId = profile.id, profiles = listOf(profile),
            cloudflareIpv4OnTunnel = true)
        assertTrue(running.showsObservedIp)
        assertFalse(running.copy(profiles = listOf(profile.copy(ipv4Default = false))).showsObservedIp)
        assertFalse(running.copy(phase = DesktopPhase.RECONNECTING).showsObservedIp)
        assertFalse(running.copy(activeId = null).showsObservedIp)
        val hybrid = running.copy(activeConnectionMode = WindowsConnectionMode.TUN_AND_PROXY, proxyPort = 1080,
            cloudflareIpv4OnTunnel = false, pingProbe = "TLS", latencyHistory = listOf(50.0))
        assertTrue(hybrid.cloudflareBypassesTunnel)
        assertTrue(hybrid.showsProxyIp)
        assertFalse(hybrid.showsObservedIp)
        assertEquals("Tunnel running", hybrid.connectionLabel)
    }

    @Test
    fun ipv6OnlyProfileProbesIpv6AndHidesTheIpv4CloudflareObservation() {
        val profile = desktopProfile("""
            [Interface]
            PrivateKey = AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=
            Address = fd00::2/128

            [Peer]
            PublicKey = AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=
            Endpoint = 192.0.2.1:51820
            AllowedIPs = ::/0
        """.trimIndent())
        val ipv4 = InetAddress.getByName("1.1.1.1")
        val ipv6 = InetAddress.getByName("2606:4700:4700::1111")
        assertTrue(profile.fullTunnel)
        assertEquals("IPv6 default route", profile.routeLabel)
        assertEquals("2606:4700:4700::1111", profile.probeHost(PingTarget.DEFAULT))
        assertFalse(profile.routesProbeAddress(ipv4))
        assertTrue(profile.routesProbeAddress(ipv6))
        assertFalse(DesktopState(phase = DesktopPhase.CONNECTED, profiles = listOf(profile), activeId = profile.id).showsObservedIp)
        assertNull(profile.copy(ipv6Default = false).probeHost(PingTarget.DEFAULT))
    }
}

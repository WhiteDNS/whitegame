package com.whitegame.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
        val profile = DesktopProfile("profile", "Example", "WireGuard", "", "", fullTunnel = true)
        val running = DesktopState(phase = DesktopPhase.CONNECTED, activeId = profile.id, profiles = listOf(profile))
        assertTrue(running.showsObservedIp)
        assertFalse(running.copy(profiles = listOf(profile.copy(fullTunnel = false))).showsObservedIp)
        assertFalse(running.copy(phase = DesktopPhase.RECONNECTING).showsObservedIp)
        assertFalse(running.copy(activeId = null).showsObservedIp)
    }
}

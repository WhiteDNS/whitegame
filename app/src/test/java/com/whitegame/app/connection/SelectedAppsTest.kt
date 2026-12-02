package com.whitegame.app.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SelectedAppsTest {
    private val app = "com.whitegame.app"

    @Test
    fun xrayExcludesWhiteGameAndWireGuardIncludesItForProbes() {
        val apps = listOf("example.game", app, "example.chat", "example.game")
        assertEquals(setOf("example.game", "example.chat"), selectedVpnPackages(apps, app, includeOwn = false))
        assertEquals(setOf("example.game", "example.chat", app), selectedVpnPackages(apps, app, includeOwn = true))
    }

    @Test
    fun emptyExplicitSelectionCannotFallBackToAllApps() {
        assertThrows(IllegalArgumentException::class.java) { selectedVpnPackages(emptyList(), app, includeOwn = false) }
        assertThrows(IllegalArgumentException::class.java) { selectedVpnPackages(listOf(app, ""), app, includeOwn = true) }
    }
}

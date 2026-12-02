package com.whitegame.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.awt.GraphicsEnvironment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopWindowRenderTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val compose = createComposeRule()

    @Test
    fun busyProgressShowsAndThemeToggleDispatches() {
        val actions = mutableListOf<DesktopAction>()
        var state by mutableStateOf(DesktopState(busy = "Measuring resolvers · 1/514"))
        val shell = ShellState { actions += it }
        compose.setContent { DesktopRoot(state, shell) }

        compose.onNodeWithText("Measuring resolvers · 1/514").assertExists()
        state = state.copy(busy = "Measuring resolvers · 240/514")
        compose.onNodeWithText("Measuring resolvers · 240/514").assertExists()

        compose.onNodeWithContentDescription("Switch to light mode").performClick()
        assertEquals(DesktopAction.Theme(false), actions.single())
        state = state.copy(dark = false)
        compose.onNodeWithContentDescription("Switch to dark mode").assertExists()
    }

    @Test
    fun dnsResultsShowFailuresAndKeepExtraResolversSelectable() {
        val actions = mutableListOf<DesktopAction>()
        val state = DesktopState(
            resolvers = listOf(DesktopDnsResolver("catalog", "Example catalog resolver", "192.0.2.10")),
            dns = listOf(
                DesktopMeasurement("192.0.2.11", "Example extra resolver", "192.0.2.11", latencyMs = 12.0),
                DesktopMeasurement("192.0.2.10", "Example catalog resolver", "192.0.2.10", lossPercent = 100.0)
            )
        )
        val shell = ShellState { actions += it }
        shell.navigate(DesktopPage.NETWORK, DesktopNetworkTab.DNS)
        compose.setContent { DesktopRoot(state, shell) }

        compose.onNodeWithText("2 tested · 1 responded · 1 no response").assertExists()
        compose.onNodeWithContentDescription("Example extra resolver", substring = true).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Test resolver").performScrollTo().performClick()
        assertEquals(DesktopAction.TestDns(resolverId = "report-192.0.2.11"), actions.single())
        compose.onNodeWithContentDescription("Example catalog resolver", substring = true).performScrollTo().performClick()
        // Both the list row and the selected resolver's details report the failure.
        compose.onAllNodesWithText("No response", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun windowsDnsShowsAppliedOnlyWhileTheResolverIsConfirmed() {
        assumeFalse(DesktopPlatform.linux)
        val actions = mutableListOf<DesktopAction>()
        val address = "192.0.2.10"
        var state by mutableStateOf(DesktopState(preferredDns = address,
            resolvers = listOf(DesktopDnsResolver("catalog", "Example resolver", address))))
        val shell = ShellState { actions += it }
        shell.navigate(DesktopPage.NETWORK, DesktopNetworkTab.DNS)
        compose.setContent { DesktopRoot(state, shell) }

        compose.onNodeWithText("Use DNS").performScrollTo().performClick()
        assertEquals(DesktopAction.ApplyDns(address), actions.single())
        state = state.copy(effectiveDns = listOf(address), systemDnsSession = true)
        compose.onNodeWithContentDescription("Applied").assertIsNotEnabled()
        state = state.copy(effectiveDns = emptyList())
        compose.onNodeWithText("DNS could not be confirmed").assertExists()
        compose.onNodeWithText("Use DNS").assertExists()
    }

    @Test
    fun themePreferenceIsSavedWhileTheControllerIsBusy() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        assumeTrue(DesktopPlatform.linux)
        val store = DesktopStore(folder.newFolder().toPath())
        val closed = CountDownLatch(1)
        SwingUtilities.invokeAndWait {
            val controller = DesktopController(store) { closed.countDown() }
            try {
                controller.show()
                controller.dispatch(DesktopAction.Theme(false))
                assertFalse(DesktopStore(store.directory).flag("dark", true))
            } finally {
                controller.dispatch(DesktopAction.Close)
            }
        }
        assertTrue(closed.await(10, TimeUnit.SECONDS))
    }
}

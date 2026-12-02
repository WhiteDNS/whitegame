package com.whitegame.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WindowsSystemProxyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun restoresExistingConfigurationAfterRestartAndLeavesAnotherClientsProxyAlone() {
        val path = folder.root.toPath().resolve("proxy.json")
        val original = ProxySettings(13, "", "<local>", "http://proxy.example/automatic.pac")
        var settings = original
        fun journal() = WindowsSystemProxy(path, { settings }, { settings = it })

        journal().enable(12345)
        assertEquals("127.0.0.1:12345", settings.server)
        assertEquals(3, settings.flags)
        assertEquals(true, journal().restoreUnless(12345))
        assertEquals("127.0.0.1:12345", settings.server)
        journal().restoreUnless(null)
        assertEquals(original, settings)
        assertFalse(path.toFile().exists())

        journal().enable(12345)
        val replaced = original.copy(server = "127.0.0.1:23456", flags = 3)
        settings = replaced
        journal().restoreUnless(null)
        assertEquals(replaced, settings)
        assertFalse(path.toFile().exists())
    }

    @Test
    fun reportsWindowsDecliningAWriteAndPreservesUserChangesBeforeRestoring() {
        val path = folder.root.toPath().resolve("proxy.json")
        val original = ProxySettings(9, "", "<local>", "")
        var settings = original
        val ignored = WindowsSystemProxy(path, { settings }, {})
        assertThrows(IllegalStateException::class.java) { ignored.enable(12345) }
        ignored.restoreUnless(null)
        assertFalse(path.toFile().exists())

        val journal = WindowsSystemProxy(path, { settings }, { settings = it })
        journal.enable(12345)
        settings = settings.copy(flags = 1, pac = "http://proxy.example/changed.pac")
        assertEquals(false, journal.restoreUnless(12345))
        journal.restoreUnless(null)
        assertEquals(original.copy(flags = 1, pac = "http://proxy.example/changed.pac"), settings)
    }
}

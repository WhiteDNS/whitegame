package com.whitegame.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class LinuxNetworkHelperTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun dnsOverrideIsRestoredWhenOwnerClosesPipe() = verifyDnsSession("192.0.2.53", null, "192.0.2.53")

    @Test
    fun dnsChangedByAnotherProgramIsPreserved() = verifyDnsSession("192.0.2.53", "192.0.2.54", "192.0.2.54")

    @Test
    fun missingLinkDnsReturnsToAnEmptySetting() = verifyDnsSession("", null, "")

    @Test
    fun partialDnsUpdateIsRolledBack() = verifyDnsSession("192.0.2.53", null, "192.0.2.53", failApply = true)

    @Test
    fun resolverThatSilentlyRejectsRestoreDoesNotReportSuccess() =
        verifyDnsSession("192.0.2.53", null, "198.51.100.53", refuseRestore = true)

    @Test
    fun readsOnlyTheObservedLinkDnsAndNormalizesBothAddressFamilies() {
        assertEquals(
            listOf("192.0.2.53", "2001:db8:0:0:0:0:0:53"),
            parseLinuxLinkDns("Link 2 (eth0): 192.0.2.53 2001:db8::53")
        )
        assertEquals(emptyList<String>(), parseLinuxLinkDns("Link 2 (eth0):"))
        assertNull(parseLinuxLinkDns("Global: 192.0.2.53"))
        assertNull(parseLinuxLinkDns("Link 2 (eth0): unknown"))
    }

    private fun verifyDnsSession(
        initial: String,
        externalChange: String?,
        expected: String,
        failApply: Boolean = false,
        refuseRestore: Boolean = false
    ) {
        assumeTrue(DesktopPlatform.linux)
        val source = checkNotNull(javaClass.getResourceAsStream("/whitegame/LinuxNetwork.sh"))
            .bufferedReader().use { it.readText() }
        val state = temporary.newFile("dns-state").toPath()
        Files.writeString(state, "$initial\n")
        val mock = temporary.newFile("resolvectl").toPath()
        Files.writeString(mock, """
            #!/bin/bash
            set -eu
            [[ "$1" == dns && "$2" == eth0 ]]
            shift 2
            if (( $# == 0 )); then
                printf 'Link 2 (eth0): '
                cat "${'$'}DNS_STATE"
            else
                if [[ "${'$'}REFUSE_RESTORE" == true && "$1" == "192.0.2.53" ]]; then exit 0; fi
                printf '%s\n' "$*" > "${'$'}DNS_STATE"
                if [[ "${'$'}FAIL_APPLY" == true && "$1" == "198.51.100.53" ]]; then exit 1; fi
            fi
        """.trimIndent())
        assertTrue(mock.toFile().setExecutable(true))
        val process = ProcessBuilder("/bin/bash", "-c", source, "whitegame", "dns",
            mock.toString(), "eth0", "198.51.100.53")
            .redirectError(ProcessBuilder.Redirect.INHERIT).apply {
                environment()["DNS_STATE"] = state.toString()
                environment()["FAIL_APPLY"] = failApply.toString()
                environment()["REFUSE_RESTORE"] = refuseRestore.toString()
            }.start()
        try {
            val ready = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readLine() } }
            assertEquals(if (failApply) null else "READY", ready.get(5, TimeUnit.SECONDS))
            if (!failApply) assertEquals("198.51.100.53", Files.readString(state).trim())
            if (externalChange != null) Files.writeString(state, "$externalChange\n")
            process.outputStream.close()
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(if (failApply || refuseRestore) 1 else 0, process.exitValue())
            assertEquals(expected, Files.readString(state).trim())
        } finally {
            process.outputStream.close()
            if (process.isAlive) process.destroy()
        }
    }

    @Test
    fun consoleSharingAddsNatAndRemovesItWithForwardingWhenOwnerCloses() {
        assumeTrue(DesktopPlatform.linux)
        val source = checkNotNull(javaClass.getResourceAsStream("/whitegame/LinuxNetwork.sh"))
            .bufferedReader().use { it.readText() }
        val calls = temporary.newFile("iptables-calls").toPath()
        val forward = temporary.newFile("ip_forward").toPath()
        Files.writeString(forward, "0\n")
        val mock = temporary.newFile("iptables").toPath()
        Files.writeString(mock, "#!/bin/bash\nprintf '%s\\n' \"$*\" >> \"${'$'}CALLS\"\n")
        assertTrue(mock.toFile().setExecutable(true))
        val process = ProcessBuilder("/bin/bash", "-c", source, "whitegame", "share",
            mock.toString(), "wg0123456789", "eth1")
            .redirectError(ProcessBuilder.Redirect.INHERIT).apply {
                environment()["CALLS"] = calls.toString()
                environment()["WHITEGAME_FORWARD_FILE"] = forward.toString()
            }.start()
        try {
            val ready = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readLine() } }
            assertEquals("READY", ready.get(5, TimeUnit.SECONDS))
            assertEquals("1", Files.readString(forward).trim())
            val added = Files.readAllLines(calls)
            assertEquals(3, added.size)
            assertTrue(added.all { it.startsWith("-w -A ") && it.contains("whitegame-share-wg0123456789") })
            assertTrue(added.any { it.contains("-t nat -o wg0123456789") && it.endsWith("-j MASQUERADE") })
            process.outputStream.close()
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            val removed = Files.readAllLines(calls).drop(3)
            assertEquals(added.map { it.replace("-w -A ", "-w -D ") }, removed)
            assertEquals("0", Files.readString(forward).trim())
        } finally {
            process.outputStream.close()
            if (process.isAlive) process.destroy()
        }
    }

    @Test
    fun consoleSharingRejectsUnsafeInterfaceNames() {
        assumeTrue(DesktopPlatform.linux)
        val source = checkNotNull(javaClass.getResourceAsStream("/whitegame/LinuxNetwork.sh"))
            .bufferedReader().use { it.readText() }
        for (lan in listOf("eth1;id", "wg0123456789", "", "-o")) {
            val process = ProcessBuilder("/bin/bash", "-c", source, "whitegame", "share", "/bin/false", "wg0123456789", lan)
                .redirectErrorStream(true).start()
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(lan, 2, process.exitValue())
        }
    }

    @Test
    fun localProxyWorkerStopsItsOwnEngineWhenTheOwnerCloses() {
        assumeTrue(DesktopPlatform.linux && System.getProperty("user.name") != "root")
        val source = checkNotNull(javaClass.getResourceAsStream("/whitegame/LinuxNetwork.sh"))
            .bufferedReader().use { it.readText() }
        val pid = temporary.newFile("engine-pid").toPath()
        val engine = temporary.newFile("fixture-engine").toPath()
        Files.writeString(engine, """
            #!/bin/bash
            cat >/dev/null
            printf '%s\n' "$$" > "${'$'}ENGINE_PID"
            exec sleep 600
        """.trimIndent())
        val sockets = temporary.newFile("ss").toPath()
        Files.writeString(sockets, """
            #!/bin/bash
            [[ -s "${'$'}ENGINE_PID" ]] || exit 0
            printf 'LISTEN 0 1 127.0.0.1:12345 0.0.0.0:* users:(("xray",pid=%s,fd=3))\n' "$(<"${'$'}ENGINE_PID")"
        """.trimIndent())
        assertTrue(engine.toFile().setExecutable(true))
        assertTrue(sockets.toFile().setExecutable(true))
        val process = ProcessBuilder("/bin/bash", "-c", source, "whitegame", "proxy",
            engine.toString(), "12345", sockets.toString())
            .redirectError(ProcessBuilder.Redirect.INHERIT).apply {
                environment()["ENGINE_PID"] = pid.toString()
            }.start()
        try {
            process.outputStream.write("e30=\n".toByteArray())
            process.outputStream.flush()
            val ready = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readLine() } }
            assertEquals("READY", ready.get(6, TimeUnit.SECONDS))
            val child = ProcessHandle.of(Files.readString(pid).trim().toLong()).orElseThrow()
            assertTrue(child.isAlive)
            process.outputStream.close()
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            assertFalse(child.isAlive)
        } finally {
            process.outputStream.close()
            if (process.isAlive) process.destroy()
        }
    }
}

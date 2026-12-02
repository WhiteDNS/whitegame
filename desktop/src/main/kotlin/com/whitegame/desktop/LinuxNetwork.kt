package com.whitegame.desktop

import com.whitegame.app.connection.AwgConfig
import com.whitegame.app.xray.XrayConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Linux networking leases end when the UI closes its pipe or exits. */
internal class LinuxNetwork : DesktopNetwork {
    private data class Tunnel(
        val adapter: String,
        val name: String,
        val worker: Process,
        val engine: String,
        val hasDns: Boolean,
        val share: Process? = null,
        val shareError: String? = null
    )
    private data class DnsSession(val adapter: String, val worker: Process)
    private data class LocalProxy(val name: String, val port: Int, val worker: Process)

    private var tunnel: Tunnel? = null
    private var dns: DnsSession? = null
    private var proxy: LocalProxy? = null
    private val workerSource by lazy {
        checkNotNull(javaClass.getResourceAsStream("/whitegame/LinuxNetwork.sh"))
            .bufferedReader().use { it.readText() }
    }

    @Synchronized
    override fun connect(name: String, text: String, killSwitch: Boolean, autoReconnect: Boolean, preferredDns: List<String>,
        share: String?, fragment: Boolean, mode: WindowsConnectionMode) {
        require(share == null || (share.matches(LINK) && !share.startsWith("wg"))) { "Choose a valid adapter for console sharing." }
        if (XrayConfig.looksLikeXray(text)) {
            require(mode == WindowsConnectionMode.PROXY && share == null && !killSwitch) {
                "Linux Xray supports a local proxy for apps that you configure."
            }
            startProxy(name, XrayConfig.parse(text), fragment)
            return
        }
        require(mode == WindowsConnectionMode.TUN) { "Proxy modes require an Xray profile." }
        val profile = AwgConfig.parse(text)
        require(profile.peers.none { it.reserved.isNotEmpty() }) { "WARP Reserved profiles can be tested in Network → Configs on Linux." }
        require(profile.iface.includedApplications.isEmpty() && profile.iface.excludedApplications.isEmpty()) {
            "Remove Android app inclusion or exclusion rules before connecting this profile on Linux."
        }
        require(!killSwitch) { "The separate WhiteGame kill switch is available on Windows." }
        val amnezia = profile.iface.amnezia.isNotEmpty()
        val engine = if (amnezia) DesktopEngines.amnezia() else DesktopEngines.wireGuard()
        val config = if (preferredDns.isEmpty()) profile else profile.copy(iface = profile.iface.copy(
            dnsServers = preferredDns.map(::numericAddress), dnsSearchDomains = emptyList()
        ))
        val adapter = "wg" + UUID.randomUUID().toString().replace("-", "").take(10)
        disconnect()
        val payload = Base64.getEncoder().encodeToString(config.toConfText().toByteArray(Charsets.UTF_8))
        val dnsArguments = config.iface.dnsServers + listOf("--") + config.iface.dnsSearchDomains
        val worker = startWorker(listOf("tunnel", engine.toString(), adapter) + dnsArguments, payload,
            "Linux could not start the tunnel. Check administrator approval, the tunnel tool, and the profile's DNS settings.")
        val active = Tunnel(adapter, name, worker, if (amnezia) "amnezia" else "wireguard", config.iface.dnsServers.isNotEmpty())
        tunnel = active
        if (share != null) {
            // Sharing failing must not take the tunnel down; the status reports why instead.
            tunnel = try {
                active.copy(share = startWorker(
                    listOf("share", DesktopEngines.linuxExecutable("iptables").toString(), adapter, share), null,
                    "Linux could not share the tunnel. Check administrator approval and that iptables is installed."
                ))
            } catch (e: Exception) {
                active.copy(shareError = e.message ?: "Console sharing failed.")
            }
        }
    }

    override fun shareAdapters(): List<DesktopField> = runCatching {
        Files.list(Path.of("/sys/class/net")).use { links ->
            links.map { it.fileName.toString() }.toList()
                .filter { it != "lo" && !it.matches(Regex("wg[0-9a-f]{10}")) && it.matches(LINK) }
                .sorted()
                .map { DesktopField(it, runCatching { Files.readString(Path.of("/sys/class/net", it, "operstate")).trim() }.getOrDefault("")) }
        }
    }.getOrDefault(emptyList())

    @Synchronized
    override fun disconnect() {
        proxy?.let { active ->
            try {
                active.worker.outputStream.close()
                check(active.worker.waitFor(10, TimeUnit.SECONDS)) { "Linux could not stop the local Xray proxy." }
            } finally {
                if (!active.worker.isAlive) proxy = null
            }
        }
        val active = tunnel ?: return
        try {
            active.share?.let { endWorker(it, "Linux could not remove the console sharing rules.") }
        } finally {
            try {
                endWorker(active.worker, "Linux could not finish shutting down the tunnel.")
            } finally {
                if (!active.worker.isAlive) tunnel = null
            }
        }
    }

    @Synchronized
    override fun status(): WindowsTunnelStatus {
        val dnsSession = dns?.takeIf { it.worker.isAlive }
        proxy?.let { active ->
            val running = active.worker.isAlive
            return WindowsTunnelStatus(running, active.name,
                if (running) "Xray proxy running" else "The Linux Xray proxy stopped.",
                phase = if (running) "running" else "failed", engine = "xray",
                dnsServers = dnsSession?.let { readLinkDns(it.adapter) }.orEmpty(), systemDnsSession = dnsSession != null,
                mode = WindowsConnectionMode.PROXY, proxyPort = active.port.takeIf { running })
        }
        val active = tunnel ?: return WindowsTunnelStatus(false, null, "Disconnected", phase = "stopped",
            dnsServers = dnsSession?.let { readLinkDns(it.adapter) }.orEmpty(), systemDnsSession = dnsSession != null)
        val adapter = Path.of("/sys/class/net", active.adapter)
        val up = active.worker.isAlive && Files.isDirectory(adapter)
        return WindowsTunnelStatus(
            up, active.name, if (up) "Tunnel running" else "The Linux tunnel stopped.",
            rxBytes = counter(adapter, "rx_bytes"),
            txBytes = counter(adapter, "tx_bytes"),
            phase = if (up) "running" else "failed",
            share = active.shareError ?: active.share?.let { if (it.isAlive) "on" else "Console sharing stopped." },
            engine = active.engine,
            dnsServers = when {
                up && active.hasDns -> readLinkDns(active.adapter).orEmpty()
                dnsSession != null -> readLinkDns(dnsSession.adapter).orEmpty()
                else -> emptyList()
            },
            systemDnsSession = dnsSession != null
        )
    }

    @Synchronized
    override fun applyDns(addresses: List<String>) {
        val servers = addresses.map(::numericAddress).distinct()
        if (servers.isEmpty()) {
            restoreDns()
            return
        }
        check(tunnel?.worker?.isAlive != true) { "Disconnect the tunnel before applying system DNS." }
        val resolver = DesktopEngines.linuxExecutable("resolvectl")
        val adapter = activeDefaultLink()
        restoreDns()
        val worker = startWorker(listOf("dns", resolver.toString(), adapter) + servers, null,
            "Linux could not set DNS. Check that systemd-resolved is active and administrator approval was granted.")
        dns = DnsSession(adapter, worker)
        val reported = readLinkDns(adapter)
        if (reported == null || reported.size != servers.size || !dnsSelectionMatches(servers, reported)) {
            restoreDns()
            error("Linux did not apply the selected DNS servers.")
        }
    }

    @Synchronized
    override fun restoreDns() {
        val active = dns ?: return
        try {
            endWorker(active.worker, "Linux could not restore the previous DNS settings.")
        } finally {
            if (!active.worker.isAlive) dns = null
        }
    }

    override fun close() {
        try {
            disconnect()
        } finally {
            restoreDns()
        }
    }

    private fun activeDefaultLink(): String {
        val ip = DesktopEngines.linuxExecutable("ip").toString()
        for (family in listOf("-4", "-6")) {
            val output = commandOutput(listOf(ip, "-j", family, "route", "show", "default"))
            val routes = JSONArray(output)
            val adapter = (0 until routes.length()).mapNotNull(routes::optJSONObject)
                .filter { it.optString("dev").matches(LINK) }
                .minByOrNull { it.optInt("metric") }?.optString("dev")
            if (adapter != null) return adapter
        }
        error("No active default-route network adapter was found.")
    }

    private fun readLinkDns(adapter: String): List<String>? = runCatching {
        val resolver = DesktopEngines.linuxExecutable("resolvectl").toString()
        val output = commandOutput(listOf(resolver, "dns", adapter))
        parseLinuxLinkDns(output)
    }.getOrNull()

    private fun startProxy(name: String, profile: XrayConfig.Parsed, fragment: Boolean) {
        require(profile.protocol.lowercase() !in setOf("freedom", "blackhole", "dns", "loopback")) {
            "This config has no tunnel outbound."
        }
        check(commandOutput(listOf(DesktopEngines.linuxExecutable("id").toString(), "-u")).trim() != "0") {
            "Run WhiteGame as a regular user to use the Linux Xray proxy."
        }
        val engine = DesktopEngines.xray()
        val ss = DesktopEngines.linuxExecutable("ss")
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val config = JSONObject(XrayConfig.socksConfig(listOf(port to profile)))
        config.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").put("udp", true)
        val text = config.toString().let { if (fragment) XrayConfig.withTlsFragment(it) else it }
        val payload = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        disconnect()
        val worker = startWorker(listOf("proxy", engine.toString(), port.toString(), ss.toString()), payload,
            "Linux could not start the local Xray proxy. Check the profile and the Xray engine.", requiresAdmin = false)
        proxy = LocalProxy(name, port, worker)
    }

    private fun startWorker(args: List<String>, payload: String?, failure: String, requiresAdmin: Boolean = true): Process {
        val privilege = if (!requiresAdmin || commandOutput(listOf(DesktopEngines.linuxExecutable("id").toString(), "-u")).trim() == "0") {
            emptyList()
        } else {
            listOf(DesktopEngines.linuxExecutable("pkexec").toString(), "--disable-internal-agent")
        }
        val process = ProcessBuilder(privilege + listOf("/bin/bash", "-c", workerSource, "whitegame") + args)
            .redirectError(ProcessBuilder.Redirect.DISCARD).apply {
                environment().keys.removeIf {
                    it.equals("xray.location.confdir", ignoreCase = true) || it.equals("XRAY_LOCATION_CONFDIR", ignoreCase = true)
                }
            }.start()
        try {
            if (payload != null) {
                process.outputStream.write((payload + "\n").toByteArray(Charsets.UTF_8))
                process.outputStream.flush()
            }
            val ready = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readLine() } }
            check(ready.get(90, TimeUnit.SECONDS) == "READY") { failure }
            return process
        } catch (e: Exception) {
            runCatching { process.outputStream.close() }.onFailure(e::addSuppressed)
            if (process.isAlive && !process.waitFor(30, TimeUnit.SECONDS)) process.destroy()
            throw IOException(failure, e)
        }
    }

    private fun endWorker(process: Process, failure: String) {
        process.outputStream.close()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { failure }
    }

    private fun commandOutput(args: List<String>): String {
        val process = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).apply {
            environment()["LC_ALL"] = "C"
        }.start()
        val result = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readText() } }
        try {
            check(process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0) { "Could not inspect the Linux network." }
            return result.get(1, TimeUnit.SECONDS)
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun counter(adapter: Path, field: String): Long? =
        runCatching { Files.readString(adapter.resolve("statistics").resolve(field)).trim().toLong() }.getOrNull()

    private fun numericAddress(ip: String): String =
        requireNotNull(normalizedDnsAddress(ip)) { "Enter a numeric DNS address." }

    private companion object {
        val LINK = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,14}")
    }
}

internal fun parseLinuxLinkDns(output: String): List<String>? =
    output.takeIf { it.startsWith("Link ") && "):" in it }?.substringAfter("):")?.let(::dnsAddressList)

package com.whitegame.desktop

import com.whitegame.app.connection.AwgConfig
import com.whitegame.app.connection.ConfigException
import com.whitegame.app.connection.WireGuardProbe
import com.whitegame.app.xray.XrayConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import com.whitegame.app.i18n.tr

object WindowsEngines {
    fun xray(): Path = executable("WHITEGAME_XRAY", "xray.exe", "Xray", emptyList())

    fun wireGuard(): Path = executable("WHITEGAME_WIREGUARD", "wireguard.exe", "WireGuard for Windows", listOf("WireGuard"))

    fun amnezia(): Path = executable(
        "WHITEGAME_AMNEZIAWG", "amneziawg.exe", "AmneziaWG for Windows", listOf("AmneziaWG", "AmneziaVPN")
    )

    private fun executable(variable: String, file: String, label: String, installedFolders: List<String>): Path {
        System.getenv(variable)?.takeIf(String::isNotBlank)?.let { override ->
            val location = Path.of(override).toAbsolutePath().normalize()
            check(Files.isRegularFile(location)) { tr("%s does not point to a %s executable.", variable, label) }
            return location
        }
        val codeHome = runCatching {
            Path.of(WindowsEngines::class.java.protectionDomain.codeSource.location.toURI())
        }.getOrNull()
        val appRoots = listOfNotNull(codeHome?.parent, codeHome?.parent?.parent)
        // The elevated supervisor runs this file, so never pick one up from PATH, where
        // non-admin folders can shadow it. Only Xray ships inside the package.
        val bundled = if (installedFolders.isNotEmpty()) emptyList()
            else appRoots.flatMap { listOf(it.resolve("engines/xray/$file"), it.resolve("engines/$file")) }
        val installed = listOfNotNull(System.getenv("ProgramW6432"), System.getenv("ProgramFiles"))
            .flatMap { root -> installedFolders.map { Path.of(root, it, file) } }
        return (installed + bundled).firstOrNull(Files::isRegularFile)?.toAbsolutePath()?.normalize()
            ?: error(tr("%s was not found. Install it or set %s to the executable path.", label, variable))
    }
}

data class WindowsTunnelStatus(
    val connected: Boolean,
    val name: String?,
    val detail: String,
    val rxBytes: Long? = null,
    val txBytes: Long? = null,
    val lastHandshakeSeconds: Long? = null,
    val phase: String? = null,
    /** "on" while consoles are shared, an error message when sharing failed, null when not asked. */
    val share: String? = null,
    /** The tunnel is up locally but its server has not answered yet. */
    val awaitingHandshake: Boolean = false,
    /** "wireguard", "amnezia" or "xray" while a Windows tunnel session exists. */
    val engine: String? = null,
    val dnsServers: List<String> = emptyList(),
    val systemDnsSession: Boolean = false,
    val mode: WindowsConnectionMode = WindowsConnectionMode.TUN,
    val proxyPort: Int? = null,
    val cloudflareIpv4OnTunnel: Boolean? = null,
    val systemProxyApplied: Boolean? = null
)

enum class WindowsConnectionMode(val label: String, val usesTun: Boolean, val setsSystemProxy: Boolean) {
    TUN("TUN", true, false),
    PROXY("Local proxy", false, false),
    SYSTEM_PROXY("System proxy", false, true),
    TUN_AND_PROXY("TUN + system proxy", true, true)
}

/** Privilege is confined to each explicitly started network session. */
class WindowsTunnels(directory: Path) : AutoCloseable {
    private val root = directory.toAbsolutePath().normalize().resolve("windows-network")
    private val tunnel = root.resolve("tunnel")
    private val dns = root.resolve("dns")
    private val supervisor by lazy {
        requireNotNull(javaClass.getResourceAsStream("/whitegame/WindowsNetwork.ps1"))
            .bufferedReader().use { it.readText() }
    }

    @Synchronized
    fun connect(
        name: String,
        text: String,
        killSwitch: Boolean = false,
        autoReconnect: Boolean = true,
        preferredDns: List<String> = emptyList(),
        share: String? = null,
        fragment: Boolean = false,
        mode: WindowsConnectionMode = WindowsConnectionMode.TUN
    ) {
        require(share == null || (share.isNotBlank() && share.length <= 256 && share.none(Char::isISOControl))) {
            "Choose a valid adapter for console sharing."
        }
        require(mode == WindowsConnectionMode.TUN || XrayConfig.looksLikeXray(text)) {
            tr("Proxy modes require an Xray profile.")
        }
        require(mode.usesTun || (!killSwitch && share == null)) {
            tr("The kill switch and console sharing require TUN.")
        }
        val proxyPort = if (mode == WindowsConnectionMode.TUN) null
            else ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val adapter = "WG" + UUID.randomUUID().toString().replace("-", "").take(10)
        val dnsServers = normalizeDns(preferredDns)
        val backend = prepare(text, adapter, dnsServers, killSwitch, fragment, mode, proxyPort)
        disconnect()
        val manifest = JSONObject()
            .put("kind", backend.kind).put("name", name).put("adapter", adapter)
            .put("reconnect", autoReconnect)
            .put("share", share)
            .put("mode", mode.name).put("proxyPort", proxyPort).put("usesTun", mode.usesTun)
        start(tunnel, manifest, backend.executable, backend.payload)
    }

    @Synchronized
    fun disconnect() = stop(tunnel)

    fun status(): WindowsTunnelStatus {
        val systemDnsSession = Files.isDirectory(dns)
        val manifest = read(tunnel.resolve("session.json"))
            ?: return WindowsTunnelStatus(false, null, "Disconnected", phase = "stopped",
                dnsServers = currentDns(), systemDnsSession = systemDnsSession)
        val state = read(tunnel.resolve("status.json"))
        val status = state?.optString("phase")
        if (status in setOf("starting", "running", "stopping") && !fresh(tunnel)) {
            return WindowsTunnelStatus(
                false, manifest.optString("name"), "The Windows tunnel supervisor stopped. Disconnect to clean up.",
                phase = "recovery", systemDnsSession = systemDnsSession
            )
        }
        val mode = WindowsConnectionMode.entries.firstOrNull { it.name == manifest.optString("mode") }
            ?: WindowsConnectionMode.TUN
        val handshake = state?.optLong("handshake", -1)?.takeIf { it >= 0 }
        // A WireGuard service runs before its server ever answers; nothing passes until the first handshake.
        val awaiting = status == "running" && handshake == null && manifest.optString("kind") in setOf("wireguard", "amnezia")
        return WindowsTunnelStatus(
            status == "running" && !awaiting,
            manifest.optString("name"),
            state?.optString("detail")?.takeIf(String::isNotEmpty) ?: "Waiting for Windows to start the tunnel…",
            state?.optLong("rx", -1)?.takeIf { it >= 0 },
            state?.optLong("tx", -1)?.takeIf { it >= 0 },
            handshake,
            phase = status,
            share = state?.optString("share")?.takeIf(String::isNotEmpty),
            awaitingHandshake = awaiting,
            engine = manifest.optString("kind").takeIf(String::isNotEmpty),
            dnsServers = if (status == "running" && mode.usesTun) readDnsAddresses(state.optJSONArray("dns")) else currentDns(),
            systemDnsSession = systemDnsSession,
            mode = mode,
            proxyPort = manifest.optInt("proxyPort").takeIf { it in 1..65535 },
            cloudflareIpv4OnTunnel = state?.opt("cloudflareIpv4OnTunnel") as? Boolean
        )
    }

    @Synchronized
    fun applyDns(addresses: List<String>) {
        val servers = normalizeDns(addresses)
        if (servers.isEmpty()) {
            restoreDns()
            return
        }
        val active = status()
        check(active.phase != "running" || !active.mode.usesTun) { "Disconnect the active tunnel before changing Windows DNS." }
        restoreDns()
        start(dns, JSONObject().put("kind", "dns").put("servers", JSONArray(servers)), null, null)
    }

    @Synchronized
    fun restoreDns() = stop(dns)

    fun currentDns(): List<String> {
        val state = read(dns.resolve("status.json"))
        if (state?.optString("phase") != "running" || !fresh(dns)) return emptyList()
        return readDnsAddresses(state.optJSONArray("dns"))
    }

    @Synchronized
    override fun close() {
        // Both running helpers can restore their own settings without another administrator prompt.
        val sessions = listOf(tunnel, dns).filter(Files::isDirectory)
        for (session in sessions) Files.writeString(session.resolve("stop"), "")
        val failed = sessions.filterNot { session ->
            if (fresh(session)) await(session, Duration.ofSeconds(35)) { it.optString("phase") in terminal }
            cleanupIfFinished(session)
        }
        if (failed.isNotEmpty()) {
            error("Windows still needs to restore network settings. Use Disconnect or Restore DNS before closing.")
        }
    }

    private data class Backend(val kind: String, val executable: Path, val payload: String)

    private fun prepare(
        text: String, adapter: String, dnsServers: List<String>, killSwitch: Boolean, fragment: Boolean,
        mode: WindowsConnectionMode, proxyPort: Int?
    ): Backend {
        if (XrayConfig.looksLikeXray(text)) {
            val profile = XrayConfig.parse(text)
            if (profile.protocol.lowercase() in setOf("freedom", "blackhole", "dns", "loopback")) {
                throw ConfigException("This config has no tunnel outbound.")
            }
            val routes = listOf("0.0.0.0/0", "::/0")
            // Resolved now, before the tunnel owns DNS: Xray cannot look its own server up through itself.
            val resolved = withServerAddress(profile, resolvedEndpoint(profile.endpoint).let { AwgConfig.splitHostPort(it).first })
            return xrayBackend(resolved, adapter, tunnelDns(dnsServers, emptyList(), fullTunnel = true), routes,
                killSwitch, wireGuard = false, fragment = fragment, mode = mode, proxyPort = proxyPort)
        }

        val config = AwgConfig.parse(text)
        if (config.iface.includedApplications.isNotEmpty() || config.iface.excludedApplications.isNotEmpty()) {
            throw ConfigException("This profile contains Android app exclusions or inclusions. Remove those fields to use it on Windows.")
        }
        val overridden = config.copy(iface = config.iface.copy(
            dnsServers = tunnelDns(dnsServers, config.iface.dnsServers, config.isFullTunnel),
            dnsSearchDomains = if (dnsServers.isEmpty()) config.iface.dnsSearchDomains else emptyList()
        ))
        if (config.peers.any { it.reserved.isNotEmpty() }) {
            // Resolved now, before the tunnel owns DNS, so Xray never has to look its server up through itself.
            val profile = WireGuardProbe.forSpeedTest(overridden.copy(peers = overridden.peers.map { peer ->
                peer.copy(endpoint = peer.endpoint?.let(::resolvedEndpoint))
            }))
            return xrayBackend(profile, adapter, overridden.iface.dnsServers, overridden.allowedIps, killSwitch, wireGuard = true)
        }
        val updated = windowsWireGuardConfig(overridden, killSwitch)
        val amnezia = config.iface.amnezia.isNotEmpty()
        val executable = if (amnezia) WindowsEngines.amnezia() else WindowsEngines.wireGuard()
        return Backend(if (amnezia) "amnezia" else "wireguard", executable, updated.toConfText())
    }

    private fun xrayBackend(
        profile: XrayConfig.Parsed, adapter: String, dns: List<String>, routes: List<String>,
        killSwitch: Boolean, wireGuard: Boolean, fragment: Boolean = false,
        mode: WindowsConnectionMode = WindowsConnectionMode.TUN, proxyPort: Int? = null
    ): Backend {
        val executable = WindowsEngines.xray()
        check(!mode.usesTun || Files.isRegularFile(executable.resolveSibling("wintun.dll"))) {
            "Xray device-wide routing requires the Windows Wintun DLL next to xray.exe."
        }
        return Backend("xray", executable,
            windowsXrayConfig(profile, adapter, dns, routes, killSwitch, wireGuard, fragment, mode, proxyPort))
    }

    private fun start(session: Path, manifest: JSONObject, executable: Path?, payload: String?) {
        Files.createDirectories(root)
        Files.createDirectory(session)
        var launched = false
        try {
            manifest.put("lease", UUID.randomUUID().toString())
            if (payload != null) manifest.put("payloadSha", sha256(payload.toByteArray(Charsets.UTF_8)))
            Files.writeString(session.resolve("session.json"), manifest.toString())
            if (payload != null) Files.writeString(configPath(session, manifest), payload)
            val worker = launch(session, manifest, executable, recover = false)
            launched = true
            val state = await(session, Duration.ofSeconds(45)) {
                it.optString("worker") == worker && it.optString("phase") !in setOf("starting", "stopping")
            }
            check(state?.optString("phase") == "running") {
                state?.optString("detail")?.takeIf(String::isNotBlank)
                    ?: "Windows did not finish setting up the network session."
            }
        } catch (e: Exception) {
            if (launched) Files.writeString(session.resolve("stop"), "")
            else cleanupIfFinished(session, allowMissing = true)
            throw e
        }
    }

    private fun stop(session: Path) {
        if (!Files.isDirectory(session)) return
        if (cleanupIfFinished(session)) return
        val manifest = read(session.resolve("session.json"))
            ?: error("The Windows network session is being started by another WhiteGame window.")
        Files.writeString(session.resolve("stop"), "")
        // A fresh worker has the original adapter/service handles and can restore without UAC.
        val previousPhase = read(session.resolve("status.json"))?.optString("phase")
        if (previousPhase != "recovery" && fresh(session)) {
            val state = await(session, Duration.ofSeconds(35)) { it.optString("phase") in terminal }
            if (cleanupIfFinished(session)) return
            if (state == null && fresh(session)) error("Windows is still closing the network session. Try again in a moment.")
        }
        val executable = when (manifest.getString("kind")) {
            "wireguard" -> WindowsEngines.wireGuard()
            "amnezia" -> WindowsEngines.amnezia()
            "xray" -> WindowsEngines.xray()
            else -> null
        }
        val worker = launch(session, manifest, executable, recover = true)
        val state = await(session, Duration.ofSeconds(35)) {
            it.optString("worker") == worker && it.optString("phase") in terminal
        }
        check(cleanupIfFinished(session)) {
            state?.optString("detail")?.takeIf(String::isNotBlank) ?: "Windows could not restore the prior network settings."
        }
    }

    private fun launch(session: Path, manifest: JSONObject, executable: Path?, recover: Boolean): String {
        val shell = Path.of(System.getenv("SystemRoot") ?: "C:/Windows", "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
        val workerId = UUID.randomUUID().toString()
        val child = buildString {
            appendLine("\$session = " + psLiteral(session.toString()))
            appendLine("\$engine = " + psLiteral(executable?.toString().orEmpty()))
            appendLine("\$ownerProcessId = " + ProcessHandle.current().pid())
            appendLine("\$workerId = " + psLiteral(workerId))
            appendLine("\$recover = " + if (recover) "\$true" else "\$false")
            appendLine("\$manifest = ConvertFrom-Json -InputObject " + psLiteral(manifest.toString()))
            appendLine(supervisor)
        }
        val worker = session.resolve("network-worker.ps1")
        Files.writeString(worker, child)
        // Verify the exact bytes before the elevated process evaluates a script handed over by the UI.
        val bootstrap = """
            ${'$'}ErrorActionPreference = 'Stop'
            ${'$'}contents = [IO.File]::ReadAllBytes(${psLiteral(worker.toString())})
            ${'$'}hash = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash(${'$'}contents)).Replace('-', '')
            if (${'$'}hash -ne '${sha256(child.toByteArray(Charsets.UTF_8))}') { exit 1 }
            & ([ScriptBlock]::Create([Text.Encoding]::UTF8.GetString(${'$'}contents)))
        """.trimIndent()
        val outer = """
            ${'$'}ErrorActionPreference = 'Stop'
            try {
                ${'$'}identity = [Security.Principal.WindowsIdentity]::GetCurrent()
                ${'$'}principal = [Security.Principal.WindowsPrincipal]::new(${'$'}identity)
                ${'$'}launch = @{
                    FilePath = ${psLiteral(shell.toString())}
                    WindowStyle = 'Hidden'
                    ArgumentList = '-NoProfile -NonInteractive -EncodedCommand ${encoded(bootstrap)}'
                }
                if (!${'$'}principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
                    ${'$'}launch.Verb = 'RunAs'
                }
                Start-Process @launch | Out-Null
                exit 0
            } catch { exit 1 }
        """.trimIndent()
        val process = ProcessBuilder(shell.toString(), "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded(outer))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            Files.writeString(session.resolve("stop"), "")
            process.destroyForcibly()
            error("Windows did not respond to the administrator request.")
        }
        check(process.exitValue() == 0) { "Windows administrator permission was declined or unavailable." }
        return workerId
    }

    private fun configPath(session: Path, manifest: JSONObject): Path {
        val adapter = manifest.optString("adapter")
        check(adapter.matches(Regex("WG[0-9a-f]{10}"))) { "Invalid Windows tunnel session." }
        val suffix = if (manifest.getString("kind") == "xray") ".json" else ".conf"
        return session.resolve(adapter + suffix)
    }

    private fun cleanupIfFinished(session: Path, allowMissing: Boolean = false): Boolean {
        val state = read(session.resolve("status.json"))
        val phase = state?.optString("phase")
        if (phase !in setOf("stopped", "failed") && !(allowMissing && phase == null)) return false
        // The supervisor signals a terminal phase only after it is finished using these files.
        Files.newDirectoryStream(session).use { files -> files.forEach(Files::deleteIfExists) }
        Files.deleteIfExists(session)
        return true
    }

    private fun await(session: Path, timeout: Duration, accept: (JSONObject) -> Boolean): JSONObject? {
        val deadline = System.nanoTime() + timeout.toNanos()
        do {
            val state = read(session.resolve("status.json"))
            if (state != null && accept(state)) return state
            Thread.sleep(180)
        } while (System.nanoTime() < deadline)
        return null
    }

    private fun fresh(session: Path): Boolean = runCatching {
        val modified = Files.getLastModifiedTime(session.resolve("status.json")).toInstant()
        Duration.between(modified, Instant.now()) < Duration.ofSeconds(14)
    }.getOrDefault(false)

    private fun read(path: Path): JSONObject? =
        runCatching { JSONObject(Files.readString(path).removePrefix("\uFEFF")) }.getOrNull()

    private companion object {
        val terminal = setOf("stopped", "failed", "recovery")

        fun psLiteral(value: String): String = "'" + value.replace("'", "''") + "'"

        fun encoded(value: String): String =
            Base64.getEncoder().encodeToString(value.toByteArray(StandardCharsets.UTF_16LE))

        fun sha256(value: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }

        fun normalizeDns(addresses: List<String>): List<String> = addresses.map {
            normalizedDnsAddress(it) ?: throw ConfigException("Enter numeric IPv4 or IPv6 DNS server addresses.")
        }.distinct()
    }
}

internal fun readDnsAddresses(array: JSONArray?): List<String> = array?.toList().orEmpty()
    .mapNotNull { (it as? String)?.let(::normalizedDnsAddress) }.distinct()

internal fun tunnelDns(chosen: List<String>, profileDns: List<String>, fullTunnel: Boolean): List<String> =
    com.whitegame.app.connection.TunnelDns.servers(chosen, profileDns, fullTunnel)

internal fun windowsWireGuardConfig(config: AwgConfig, killSwitch: Boolean): AwgConfig {
    if (killSwitch) {
        if (config.peers.size != 1 || !config.isFullTunnel)
            throw ConfigException("Windows WireGuard leak blocking needs one peer with a default route.")
        return config
    }
    // The Windows client's automatic VPN firewall is keyed to a literal /0 route.
    val peers = config.peers.map { peer ->
        peer.copy(allowedIps = peer.allowedIps.flatMap { route ->
            when (route) {
                "0.0.0.0/0" -> listOf("0.0.0.0/1", "128.0.0.0/1")
                "::/0" -> listOf("::/1", "8000::/1")
                else -> listOf(route)
            }
        }.distinct())
    }
    return config.copy(peers = peers)
}

internal fun windowsXrayConfig(
    profile: XrayConfig.Parsed, adapter: String, dns: List<String>, routes: List<String>,
    killSwitch: Boolean, wireGuard: Boolean, fragment: Boolean = false,
    mode: WindowsConnectionMode = WindowsConnectionMode.TUN, proxyPort: Int? = null
): String {
    val servers = dns.ifEmpty { listOf("1.1.1.1") }
    val root = JSONObject(XrayConfig.tunConfig(profile, servers, fragment = fragment))
    val tun = root.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings")
    tun.put("name", adapter)
        .put("gateway", JSONArray(listOf("198.18.0.1/30", "fd01:7767::1/64")))
        .put("dns", JSONArray(servers))
        .put("autoSystemRoutingTable", JSONArray(routes))
        .put("autoOutboundsInterface", "auto")
        .put("autoSystemWfpBlockLeak", JSONArray(if (killSwitch) listOf("all") else listOf("dns", "misconfigtun")))
    val inbounds = if (mode.usesTun) root.getJSONArray("inbounds") else JSONArray()
    if (mode != WindowsConnectionMode.TUN) {
        require(proxyPort != null && proxyPort in 1..65535)
        // The bundled Xray SOCKS inbound also accepts HTTP CONNECT on the same port.
        inbounds.put(JSONObject().put("tag", "local-proxy").put("listen", "127.0.0.1")
            .put("port", proxyPort).put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true)))
    }
    root.put("inbounds", inbounds)
    // Xray's own lookups, such as the WARP endpoint's name, would otherwise go into the very tunnel
    // they are needed to open, and the endpoint would never resolve.
    root.getJSONObject("dns").put("tag", "dns-internal")
    val bootstrap = JSONObject().put("type", "field").put("inboundTag", JSONArray(listOf("dns-internal"))).put("outboundTag", "direct")
    val rules = if (wireGuard) JSONArray() else root.getJSONObject("routing").getJSONArray("rules")
    root.put("routing", JSONObject().put("domainStrategy", "AsIs")
        .put("rules", JSONArray(listOf(bootstrap) + (0 until rules.length()).map(rules::get))))
    // Xray's WireGuard outbound ignores autoOutboundsInterface, so its UDP would loop back into the
    // tunnel and the leak filter drops it. Pin it to the physical adapter, which the elevated
    // supervisor fills in when it starts Xray.
    if (wireGuard) root.getJSONArray("outbounds").getJSONObject(0)
        .put("streamSettings", JSONObject().put("sockopt", JSONObject().put("interface", PHYSICAL_INTERFACE)))
    root.put("log", JSONObject().put("loglevel", "warning"))
    return root.toString()
}

/** Placeholder the Windows supervisor replaces with the adapter that carries the default route. */
internal const val PHYSICAL_INTERFACE = "@whitegame-physical-interface@"

/**
 * Points the outbound at [address] instead of its server name, which stays the TLS name and the
 * transport's Host header so the server still sees the name it expects.
 */
internal fun withServerAddress(profile: XrayConfig.Parsed, address: String): XrayConfig.Parsed {
    val host = profile.host
    if (address == host) return profile
    val outbound = JSONObject(profile.outbound.toString())
    val settings = outbound.optJSONObject("settings") ?: return profile
    // Links use the flat form; full JSON configs may still use vnext or servers.
    val servers = listOf(settings) + listOf("vnext", "servers").mapNotNull { settings.optJSONArray(it)?.optJSONObject(0) }
    servers.filter { it.optString("address") == host }.forEach { it.put("address", address) }
    val stream = outbound.optJSONObject("streamSettings") ?: JSONObject().also { outbound.put("streamSettings", it) }
    val security = stream.optString("security").lowercase()
    val serverName = when (security) {
        "tls" -> stream.optJSONObject("tlsSettings")?.optString("serverName").orEmpty()
        "reality" -> stream.optJSONObject("realitySettings")?.optString("serverName").orEmpty()
        else -> ""
    }
    if (security == "tls" && serverName.isBlank()) {
        val tls = stream.optJSONObject("tlsSettings") ?: JSONObject().also { stream.put("tlsSettings", it) }
        tls.put("serverName", host)
    }
    val network = stream.optString("method").ifBlank { stream.optString("network", profile.network) }.lowercase()
    val hostKey = when (network) {
        "ws", "websocket" -> "wsSettings"
        "httpupgrade" -> "httpupgradeSettings"
        "xhttp", "splithttp" -> if (stream.has("xhttpSettings") || !stream.has("splithttpSettings")) "xhttpSettings" else "splithttpSettings"
        else -> null
    }
    if (hostKey != null && serverName.isBlank()) {
        val transport = stream.optJSONObject(hostKey)
        val headers = transport?.optJSONObject("headers")
        val legacyWsHost = hostKey == "wsSettings" && headers?.keySet()?.any {
            it.equals("host", ignoreCase = true) && headers.optString(it).isNotBlank()
        } == true
        if (transport?.optString("host").isNullOrBlank() && !legacyWsHost) {
            (transport ?: JSONObject().also { stream.put(hostKey, it) }).put("host", host)
        }
    }
    return profile.copy(outbound = outbound)
}

/** Resolves the host before the tunnel owns DNS, preserving the original endpoint on failure. */
internal fun resolvedEndpoint(endpoint: String): String = runCatching {
    val (host, port) = AwgConfig.splitHostPort(endpoint)
    val addresses = InetAddress.getAllByName(host)
    val ip = addresses.firstOrNull { it is java.net.Inet4Address } ?: addresses.first()
    if (ip is Inet6Address) "[${ip.hostAddress}]:$port" else "${ip.hostAddress}:$port"
}.getOrDefault(endpoint)

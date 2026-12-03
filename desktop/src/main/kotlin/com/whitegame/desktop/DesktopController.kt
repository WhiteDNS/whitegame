package com.whitegame.desktop

import com.whitegame.app.connection.AwgConfig
import com.whitegame.app.i18n.Language
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.tr
import com.whitegame.app.connection.ConfigException
import com.whitegame.app.connection.Failover
import com.whitegame.app.connection.PingTarget
import com.whitegame.app.connection.PingWindow
import com.whitegame.app.connection.RelayPath
import com.whitegame.app.log.EventLog
import com.whitegame.app.network.ConsoleProxy
import com.whitegame.app.network.DnsInterception
import com.whitegame.app.network.PublicIp
import com.whitegame.app.connection.ShareInfo
import com.whitegame.app.connection.EnrollmentKey
import com.whitegame.app.connection.HostedProvisioning
import com.whitegame.app.connection.Keys
import com.whitegame.app.connection.WarpProvisioning
import com.whitegame.app.connection.WireGuardProbe
import com.whitegame.app.data.DnsData
import com.whitegame.app.data.SubscriptionSource
import com.whitegame.app.model.DnsItem
import com.whitegame.app.model.SubNode
import com.whitegame.app.network.NetworkProber
import com.whitegame.app.network.RouteProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files

internal class DesktopController(
    private val store: DesktopStore,
    private val releaseInstance: () -> Unit
) : DesktopActions {
    init {
        // Before any window text is built.
        Tr.language = Language.fromTag(store.string("language")) ?: Language.system()
    }

    private val scope = CoroutineScope(SupervisorJob() + SwingDispatcher)
    private val tunnels = DesktopPlatform.network(store.directory.resolve("network"))
    private val window = DesktopUi(this)
    private var operation: Job? = null
    private var applyingNetwork = false
    private var closing = false
    private var subscriptions = emptyList<SubNode>()
    private var endpointProfile: DesktopProfile? = null
    private var catalog = emptyList<WindowsGame>()
    private var customGames = store.customGames
    /** The user's own games first, so one named like a catalog game replaces it. */
    private val allGames get() = (customGames + catalog).distinctBy(WindowsGame::id)
    private var installed: List<InstalledDesktopGame>? = null
    private val bundledResolvers = desktopDnsCatalog(WindowsCatalog.resolvers())
    private var state = DesktopState(
        dark = store.flag("dark", true),
        profiles = store.profiles,
        autoReconnect = store.flag("autoReconnect", true),
        killSwitch = store.flag("killSwitch", false),
        failover = store.flag("failover", true),
        competitive = store.flag("competitive", false),
        tlsFragment = store.flag("tlsFragment", true),
        connectionMode = WindowsConnectionMode.entries.firstOrNull { it.name == store.string("connectionMode") }
            ?: WindowsConnectionMode.TUN,
        shareAdapter = store.string("shareAdapter").ifBlank { null },
        lanProxy = store.flag("lanProxy", false),
        preferredDns = store.string("preferredDns").ifBlank { null },
        resolvers = bundledResolvers + store.dnsResolvers,
        subscriptionUrl = store.string("subscriptionUrl"),
        catalogUrl = store.string("catalogUrl")
    )
    private var lastAnswerAt = 0L
    private var proxy: ConsoleProxy? = null
    private val pingWindow = PingWindow()
    private var latencySavedAt = 0L

    fun show() {
        update { copy(selectedId = profiles.firstOrNull { it.id == store.string("selectedId") }?.id ?: profiles.firstOrNull()?.id) }
        window.isVisible = true
        scope.launch { EventLog.entries.collect { entries -> update { copy(log = entries) } } }
        update { copy(relays = readRelays(profiles)) }
        scope.launch { loadShareAdapters() }
        run("Reading device information…") {
            refreshSession()
            inspect()
            discoverGames()
        }
        scope.launch {
            while (true) {
                delay(4_000)
                if (!applyingNetwork && (state.phase.isLive || state.systemDnsSession ||
                        (!DesktopPlatform.linux && state.preferredDns != null))) refreshSession(samplePing = true)
            }
        }
        // A second launch leaves this file instead of starting another copy; bring the window back for it.
        scope.launch {
            val request = store.directory.resolve(SHOW_REQUEST)
            while (true) {
                delay(1_000)
                if (withContext(Dispatchers.IO) { Files.deleteIfExists(request) }) window.bringToFront()
            }
        }
    }

    override fun dispatch(action: DesktopAction) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { dispatch(action) }
            return
        }
        if (closing) {
            if (action is DesktopAction.SaveProfile) action.complete?.invoke("WhiteGame is closing.")
            return
        }
        when (action) {
            DesktopAction.Stop -> {
                if (applyingNetwork) notice("Waiting for the system to finish the network change.")
                else operation?.cancel()
                return
            }
            DesktopAction.Close -> {
                close()
                return
            }
            else -> Unit
        }
        if (operation?.isActive == true && action !is DesktopAction.Theme && action !is DesktopAction.SetLanguage) {
            if (action is DesktopAction.SaveProfile) action.complete?.invoke("Wait for the current operation to finish.")
            return
        }
        try {
            when (action) {
                is DesktopAction.Theme -> preference("dark", action.dark) { copy(dark = action.dark) }
                is DesktopAction.SetLanguage -> {
                    store.put("language" to action.language.tag)
                    Tr.language = action.language
                    update { copy(language = action.language) }
                }
                is DesktopAction.SelectProfile -> {
                    if (state.profiles.any { it.id == action.id }) {
                        store.put("selectedId" to action.id)
                        update { copy(selectedId = action.id, endpointTests = emptyList()) }
                        endpointProfile = null
                    }
                }
                is DesktopAction.SaveProfile -> {
                    if (action.id != null) {
                        require(state.profiles.any { it.id == action.id }) { "This saved profile no longer exists." }
                        require(action.id != state.activeId || !state.phase.isLive) { "Disconnect this profile before editing it." }
                    }
                    saveProfile(action.config, action.name, action.id)
                    action.complete?.invoke(null)
                }
                is DesktopAction.ImportProfiles -> importProfiles(desktopConfigInputs(action.config), action.name)
                is DesktopAction.DeleteProfile -> deleteProfile(action.id)
                DesktopAction.Connect -> {
                    val profile = selected() ?: return notice("Choose a saved tunnel.")
                    run("Connecting tunnel…", networkChange = true) { connect(profile) }
                }
                DesktopAction.Disconnect -> run("Disconnecting tunnel…", networkChange = true) {
                    update { copy(phase = DesktopPhase.DISCONNECTING, connectionMessage = "Disconnecting…") }
                    try {
                        withContext(Dispatchers.IO) { tunnels.disconnect() }
                        EventLog.info(tr("Disconnected"))
                    } finally {
                        refreshSession()
                    }
                }
                is DesktopAction.AutoReconnect -> preference("autoReconnect", action.enabled) { copy(autoReconnect = action.enabled) }
                is DesktopAction.KillSwitch -> {
                    preference("killSwitch", action.enabled) { copy(killSwitch = action.enabled) }
                    if (state.phase.isLive) notice("Kill switch setting applies on the next connection.")
                }
                is DesktopAction.Failover -> preference("failover", action.enabled) { copy(failover = action.enabled) }
                is DesktopAction.TlsFragment -> {
                    preference("tlsFragment", action.enabled) { copy(tlsFragment = action.enabled) }
                    if (state.phase.isLive) notice("TLS fragment applies on the next connection.")
                }
                is DesktopAction.ConnectionMode -> preference("connectionMode", action.mode.name) {
                    copy(connectionMode = action.mode)
                }
                is DesktopAction.Competitive -> {
                    preference("competitive", action.enabled) { copy(competitive = action.enabled) }
                    if (state.phase.isLive) notice("Competitive mode applies on the next connection.")
                }
                DesktopAction.ClearLog -> EventLog.clear()
                is DesktopAction.FollowGame -> {
                    store.put("pingTargetGame" to action.id)
                    pingWindow.clear()
                    update { copy(pingTarget = pingTarget().name, pingProbe = null, pingStats = null, latencyHistory = emptyList()) }
                }
                is DesktopAction.SetRelay -> setRelay(action.id, action.address)
                is DesktopAction.ShareThrough -> {
                    preference("shareAdapter", action.adapter) { copy(shareAdapter = action.adapter) }
                    if (state.phase.isLive) notice("Console sharing changes apply on the next connection.")
                }
                DesktopAction.RefreshShareAdapters -> scope.launch { loadShareAdapters() }
                is DesktopAction.LanProxy -> {
                    preference("lanProxy", action.enabled) { copy(lanProxy = action.enabled) }
                    syncProxy()
                }
                DesktopAction.CheckPublicIp -> run("Checking your public IP…") {
                    val proxy = if (state.activeConnectionMode.usesTun) Proxy.NO_PROXY
                        else state.proxyPort?.let(::httpProxy) ?: Proxy.NO_PROXY
                    val ip = withContext(Dispatchers.IO) { PublicIp.exit(proxy = proxy).ip }
                    update { copy(publicIp = ip) }
                }
                is DesktopAction.TestPaths -> run("Testing direct and relay paths…") { testPaths(action.id) }
                DesktopAction.AnalyzeNetwork -> run("Analyzing the network…") { analyzeNetwork() }
                is DesktopAction.TestDns -> run("Measuring DNS…") { testDns(action) }
                is DesktopAction.SaveDnsResolver -> saveDnsResolver(action)
                is DesktopAction.DeleteDnsResolver -> deleteDnsResolver(action.id)
                is DesktopAction.ApplyDns -> run("Applying system DNS…", networkChange = true) { applyDns(action.address) }
                DesktopAction.DiscoverGames -> run("Scanning this PC for games…") { discoverGames() }
                is DesktopAction.TestGame -> run("Measuring game HTTPS…") { testGame(action.id, false) }
                is DesktopAction.CompareGame -> run("Measuring game routes…") { testGame(action.id, true) }
                is DesktopAction.FindGameRoute -> run("Finding a game route…") { findGameRoute(action.id) }
                is DesktopAction.AddGame -> run("Adding game…") {
                    val game = WindowsCatalog.customGame(action.name, action.address)
                    customGames = listOf(game) + customGames.filterNot { it.id == game.id }
                    store.saveCustomGames(customGames)
                    loadCatalog()
                    presentGames()
                    notice(tr("Added %s.", game.title))
                }
                is DesktopAction.RemoveGame -> {
                    customGames = customGames.filterNot { it.id == action.id }
                    store.saveCustomGames(customGames)
                    presentGames()
                }
                DesktopAction.RemoveNetworkService -> run("Removing the network service…", networkChange = true) {
                    withContext(Dispatchers.IO) { WindowsServiceSetup.remove() }
                    refreshSession()
                    inspect()
                    notice("The WhiteGame network service was removed.")
                }
                is DesktopAction.UpdateCatalog -> run("Updating game catalog…") {
                    catalog = withContext(Dispatchers.IO) { WindowsCatalog.refresh(store.directory, action.url) }
                    preference("catalogUrl", action.url.trim()) { copy(catalogUrl = action.url.trim()) }
                    presentGames()
                    notice(tr("Loaded %s games.", catalog.size))
                }
                is DesktopAction.CreateWarp -> run("Registering a WARP profile…") { createWarp(action.testEndpoints) }
                is DesktopAction.ScanEndpoints -> run("Testing WireGuard endpoints…") {
                    scanEndpoints(selected() ?: throw ConfigException("Select a WireGuard profile first."), action.endpoints)
                }
                is DesktopAction.UseEndpoint -> useEndpoint(action.endpoint)
                is DesktopAction.Enroll -> run("Enrolling a WireGuard profile…") { enroll(action) }
                is DesktopAction.LoadSubscription -> run("Loading subscription…") {
                    val url = action.url.trim()
                    subscriptions = withContext(Dispatchers.IO) { SubscriptionSource.download(url) }
                    preference("subscriptionUrl", url) { copy(subscriptionUrl = url) }
                    presentSubscriptions()
                    notice(tr("Loaded %s subscription entries.", subscriptions.size))
                }
                DesktopAction.RankSubscription -> run("Ranking subscription…") {
                    disconnectedForTest()
                    subscriptions = DesktopProbes.rankSubscription(subscriptions) { tested, total ->
                        progress(tr("Testing subscription · %s/%s", tested, total))
                    }
                    presentSubscriptions()
                }
                is DesktopAction.AddSubscriptionProfile -> {
                    val entry = subscriptions.firstOrNull { it.id == action.id } ?: return
                    saveProfile(entry.conf, entry.name)
                }
                DesktopAction.AddAllSubscriptionProfiles -> {
                    val entries = subscriptions.filter { it.conf.isNotBlank() }
                    importProfiles(entries.map { it.conf }, "", entries.map { it.name })
                }
                DesktopAction.Stop, DesktopAction.Close -> Unit
            }
        } catch (e: Exception) {
            val message = e.message ?: "The action could not be completed."
            if (action is DesktopAction.SaveProfile && action.complete != null) action.complete.invoke(message)
            else notice(message)
        }
    }

    private fun run(label: String, networkChange: Boolean = false, body: suspend () -> Unit) {
        operation = scope.launch {
            applyingNetwork = networkChange
            update { copy(busy = label, notice = "") }
            try {
                body()
            } catch (e: CancellationException) {
                notice("Stopped.")
                throw e
            } catch (e: Exception) {
                notice(e.message ?: "The operation could not be completed.")
            } finally {
                applyingNetwork = false
                update { copy(busy = null) }
            }
        }
    }

    private fun close() {
        closing = true
        proxy?.close()
        proxy = null
        scope.launch {
            val pending = operation
            if (!applyingNetwork) pending?.cancel()
            pending?.join()
            progress("Restoring network settings…")
            try {
                withContext(NonCancellable + Dispatchers.IO) { tunnels.close() }
                window.dispose()
                releaseInstance()
                scope.cancel()
            } catch (e: Exception) {
                closing = false
                // Quit may come from the tray with the window hidden; the problem must be seen.
                javax.swing.SwingUtilities.invokeLater { window.isVisible = true }
                update { copy(busy = null, notice = e.message ?: "Could not restore network settings.") }
            }
        }
    }

    /** Connects [first]; when it fails and failover is on, tries each other saved tunnel once, fastest first. */
    /**
     * Connects [first]; when it fails and failover is on, a relayed tunnel first gets its other
     * path, then each other saved tunnel is tried once, fastest first.
     */
    private suspend fun connect(
        first: DesktopProfile,
        alreadyTried: Set<String> = emptySet(),
        triedPaths: MutableSet<String> = mutableSetOf(),
        preferredDns: String? = state.preferredDns
    ) {
        val tried = alreadyTried.toMutableSet()
        var profile = first
        var path = untriedPath(profile, triedPaths)
        while (true) {
            tried += profile.id
            path?.let { triedPaths += profile.id + "|" + it }
            try {
                connectOnce(profile, path, preferredDns)
                EventLog.info(tr("Tunnel started · %s", profile.name))
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val canSwitch = state.failover && state.phase == DesktopPhase.FAILED && !state.recoveryRequired
                val otherPath = untriedPath(profile, triedPaths)?.takeIf { canSwitch }
                if (otherPath != null) {
                    EventLog.warn(tr("%s · switching to %s", e.message ?: profile.name, pathName(otherPath)))
                    progress(tr("Switching to %s…", pathName(otherPath)))
                    path = otherPath
                    continue
                }
                val next = nextProfile(tried).takeIf { canSwitch }
                if (next == null) {
                    EventLog.error(e.message ?: tr("Could not start tunnel."))
                    throw e
                }
                EventLog.warn(tr("%s · switching to %s", e.message ?: profile.name, next.name))
                progress(tr("Switching to %s…", next.name))
                update { copy(selectedId = next.id) }
                profile = next
                path = untriedPath(profile, triedPaths)
            }
        }
    }

    private fun pathName(path: String) = tr(if (path == RelayPath.RELAY) "relay path" else "direct path")

    /** The relayed tunnel's preferred path, else its other one, skipping paths already tried. */
    private fun untriedPath(profile: DesktopProfile, tried: Set<String>): String? {
        val relay = state.relays[profile.id] ?: return null
        return listOf(relay.preferred, RelayPath.other(relay.preferred)).firstOrNull { profile.id + "|" + it !in tried }
    }

    private fun readRelays(profiles: List<DesktopProfile>): Map<String, DesktopRelay> = profiles.mapNotNull { profile ->
        val address = store.string(RELAY_KEY + profile.id).ifBlank { null } ?: return@mapNotNull null
        fun ms(path: String) = store.string(PATH_MS_KEY + profile.id + "|" + path).toLongOrNull()
        profile.id to DesktopRelay(address, ms(RelayPath.DIRECT), ms(RelayPath.RELAY))
    }.toMap()

    private fun setRelay(id: String, address: String) {
        val profile = state.profiles.firstOrNull { it.id == id } ?: return
        if (address.isNotBlank()) {
            require(profile.kind != "Xray") { "Xray links cannot use a relay" }
            RelayPath.apply(AwgConfig.parse(profile.config), address)
        }
        store.put(
            RELAY_KEY + id to RelayPath.takeIf { address.isNotBlank() }?.normalize(address),
            PATH_MS_KEY + id + "|" + RelayPath.DIRECT to null,
            PATH_MS_KEY + id + "|" + RelayPath.RELAY to null
        )
        update { copy(relays = readRelays(profiles)) }
        notice(if (address.isBlank()) tr("Relay removed from %s.", profile.name) else tr("Relay saved for %s.", profile.name))
    }

    /** Handshake plus HTTPS over each path, so the next connection starts on the faster one. */
    private suspend fun testPaths(id: String) {
        disconnectedForTest()
        val profile = state.profiles.firstOrNull { it.id == id } ?: return
        val relay = state.relays[id] ?: throw ConfigException("Set a relay first")
        val direct = AwgConfig.parse(profile.config).peers.singleOrNull()?.endpoint
            ?: throw ConfigException("A relay needs a config with exactly one peer")
        val results = DesktopProbes.endpoints(profile.config, direct + "\n" + relay.address) { index, total, _ ->
            progress(tr("Testing path %s/%s…", index, total))
        }
        fun ms(endpoint: String) = results.firstOrNull { it.endpoint == endpoint }?.ms
        store.put(
            PATH_MS_KEY + id + "|" + RelayPath.DIRECT to ms(direct),
            PATH_MS_KEY + id + "|" + RelayPath.RELAY to ms(relay.address)
        )
        update { copy(relays = readRelays(profiles)) }
        fun shown(value: Long?) = value?.let { tr("%s ms", it) } ?: tr("no answer")
        notice(tr("Direct %s · relay %s", shown(ms(direct)), shown(ms(relay.address))))
    }

    /** The LAN proxy runs exactly while it is on and a tunnel is connected, so it never leaks outside one. */
    private fun syncProxy() {
        val wanted = state.lanProxy && state.phase == DesktopPhase.CONNECTED
        val running = proxy
        if (!wanted) {
            if (running != null) {
                running.close()
                proxy = null
                EventLog.info(tr("Console sharing stopped"))
            }
            if (state.lanProxyInfo != null) update { copy(lanProxyInfo = null) }
            return
        }
        if (running == null) {
            val started = ConsoleProxy()
            val port = try {
                started.start()
            } catch (e: Exception) {
                started.close()
                return update { copy(lanProxyInfo = ShareInfo(error = tr("Could not open port %s: %s", ConsoleProxy.DEFAULT_PORT, e.message ?: e.javaClass.simpleName))) }
            }
            proxy = started
            EventLog.info(tr("Console sharing on port %s", port))
        }
        val active = proxy ?: return
        val info = ShareInfo(lanAddresses(), ConsoleProxy.DEFAULT_PORT, active.activeClients)
        if (info != state.lanProxyInfo) update { copy(lanProxyInfo = info) }
    }

    /** Private IPv4 addresses of this PC's real adapters, which a console or PC on the LAN can reach. */
    private fun lanAddresses(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { nic ->
                nic.isUp && !nic.isLoopback && !nic.name.startsWith("wg") &&
                    listOf("WireGuard", "Wintun", "AmneziaWG").none { nic.displayName.orEmpty().contains(it, ignoreCase = true) }
            }
            .flatMap { nic -> nic.inetAddresses.toList().filter { it is java.net.Inet4Address && it.isSiteLocalAddress }.map { it.hostAddress.orEmpty() } }
            .distinct()
    }.getOrDefault(emptyList())

    private suspend fun loadShareAdapters() {
        val adapters = withContext(Dispatchers.IO) { runCatching { tunnels.shareAdapters() }.getOrDefault(emptyList()) }
        update { copy(shareAdapters = adapters) }
    }

    /** The catalog hosts for the live connection probe, with Cloudflare as the default. */
    private fun pingTarget(): PingTarget {
        val game = allGames.firstOrNull { it.id == store.string("pingTargetGame") && it.hosts.isNotEmpty() }
        return game?.let { PingTarget(it.title, it.hosts) } ?: PingTarget.DEFAULT
    }

    private fun nextProfile(tried: Set<String>): DesktopProfile? {
        val id = Failover.next(state.profiles.map(DesktopProfile::id), tried) { store.string(LATENCY_KEY + it).toLongOrNull() }
        return state.profiles.firstOrNull { it.id == id }
    }

    /** Competitive mode: a 15 s keepalive keeps NAT mappings warm, so drops show up sooner. */
    private fun tunedConfig(profile: DesktopProfile): String {
        if (!state.competitive || profile.kind == "Xray") return profile.config
        return runCatching {
            val config = AwgConfig.parse(profile.config)
            config.copy(peers = config.peers.map {
                it.copy(persistentKeepalive = Failover.COMPETITIVE_KEEPALIVE.toString())
            }).toConfText()
        }.getOrDefault(profile.config)
    }

    private suspend fun connectOnce(profile: DesktopProfile, path: String?, preferredDns: String?) {
        val previousId = state.activeId
        exitLookup?.cancel()
        update { copy(phase = DesktopPhase.CONNECTING, activeId = profile.id, connectionMessage = "Waiting for the system…") }
        try {
            val mode = state.modeFor(profile)
            // Only the resolvers the user picked: the fastest ones from a DNS test were measured outside
            // the tunnel, and LAN-only ones (such as 10.202.10.10) cannot answer through it.
            val chosen = dnsAddressList(preferredDns).orEmpty().takeIf { mode.usesTun }.orEmpty()
            val dns = chosen.filter(::reachableThroughTunnel)
            if (dns.size < chosen.size) {
                EventLog.warn(tr("Local DNS unavailable through the tunnel · %s", (chosen - dns.toSet()).joinToString(", ")))
            }
            val killSwitch = state.killSwitch && mode.usesTun
            val reconnect = state.autoReconnect
            val relay = state.relays[profile.id]?.address?.takeIf { path == RelayPath.RELAY }
            val config = tunedConfig(profile).let { text ->
                if (relay == null) text else RelayPath.apply(AwgConfig.parse(text), relay).toConfText()
            }
            pingWindow.clear()
            exitCheckedAt = 0
            update { copy(activePath = path, pingProbe = null, pingStats = null, exit = null, proxyExit = null) }
            val share = state.shareAdapter.takeIf { mode.usesTun }
            val fragment = state.tlsFragment
            withContext(Dispatchers.IO) { tunnels.connect(profile.name, config, killSwitch, reconnect, dns, share, fragment, mode) }
            lastAnswerAt = System.currentTimeMillis()
            update { copy(connectionSince = System.currentTimeMillis(), latencyHistory = emptyList()) }
            refreshSession()
        } catch (e: Exception) {
            val remaining = withContext(Dispatchers.IO) { runCatching { tunnels.status() }.getOrNull() }
            if (remaining?.connected == true) {
                update { copy(phase = DesktopPhase.CONNECTED, activeId = previousId, connectionMessage = remaining.detail) }
            } else {
                update {
                    copy(phase = DesktopPhase.FAILED, activeId = null, connectionSince = null,
                        recoveryRequired = remaining?.phase == "recovery",
                        connectionMessage = e.message ?: "Could not start tunnel.")
                }
            }
            throw e
        }
    }

    private suspend fun refreshSession(samplePing: Boolean = false) {
        val activeId = state.activeId
        val profiles = state.profiles
        val target = pingTarget()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val status = tunnels.status()
                val liveId = activeId ?: profiles.firstOrNull { status.connected && it.name == status.name }?.id
                val profile = profiles.firstOrNull { it.id == liveId } ?: return@runCatching Triple(status, null, null)
                val socksPort = status.proxyPort.takeUnless { status.mode.usesTun }
                val host = if (socksPort == null) profile.probeHost(target) else target.hosts.firstOrNull()
                if (!status.connected || host == null) return@runCatching Triple(status, null, null)
                if (host == "1.1.1.1" && socksPort == null && status.cloudflareIpv4OnTunnel == false) {
                    return@runCatching Triple(status, null, null)
                }
                val method = if (status.engine == "xray") "TLS" else "TCP"
                // A TCP handshake is one round trip, like a ping. Xray's TUN stack answers TCP handshakes itself,
                // though, so through Xray only a TLS handshake shows the far end answered.
                val ping = if (samplePing && socksPort != null) {
                    RouteProbe.probe(host, socksPort = socksPort).ms
                } else if (samplePing) {
                    val addresses = runCatching { InetAddress.getAllByName(host).filter(profile::routesProbeAddress) }.getOrDefault(emptyList())
                    if (method == "TLS") RouteProbe.probe(host, ips = addresses.map { it.hostAddress }).ms
                    else addresses.firstOrNull()?.let { RouteProbe.connectMs(it.hostAddress) }
                } else null
                val authority = if (':' in host) "[$host]" else host
                val transport = if (socksPort == null) method else "SOCKS5 / TLS"
                Triple(status, ping?.toDouble(), "$transport · $authority:443")
            }.getOrNull()
        } ?: return
        if (samplePing && (state.activeId != activeId || applyingNetwork)) return
        val (status, ping, probe) = result
        if (status.phase == "unavailable") return
        if (samplePing && target != pingTarget()) return
        val sample = samplePing && probe != null
        // The service keeps a tunnel up across an app restart; adopt it so ping and uptime resume.
        val liveId = activeId ?: state.profiles.firstOrNull { status.connected && it.name == status.name }?.id
        if (samplePing && activeId != null) watchPath(activeId, status, ping, sample)
        if (status.share != state.shareStatus) {
            when {
                status.share == "on" -> EventLog.info(tr("Sharing with consoles through %s", state.shareAdapter.orEmpty()))
                status.share != null -> EventLog.warn(tr(status.share))
            }
            update { copy(shareStatus = status.share) }
        }
        val nextPhase = when (status.phase) {
            "starting" -> DesktopPhase.RECONNECTING
            "failed", "recovery" -> DesktopPhase.FAILED
            else -> when {
                status.connected -> DesktopPhase.CONNECTED
                status.awaitingHandshake -> DesktopPhase.CONNECTING
                else -> DesktopPhase.DISCONNECTED
            }
        }
        if (nextPhase != DesktopPhase.CONNECTED || probe == null) pingWindow.clear()
        else if (sample) pingWindow.add(ping?.toLong())
        val overdue = handshakeOverdueSeconds(status)
        update {
            copy(
                exit = exit.takeIf { nextPhase == DesktopPhase.CONNECTED && liveId == this.activeId &&
                    showsObservedIp && status.cloudflareIpv4OnTunnel != false },
                proxyExit = proxyExit.takeIf { nextPhase == DesktopPhase.CONNECTED && liveId == this.activeId &&
                    status.proxyPort != null && status.proxyPort == proxyPort },
                activeId = liveId.takeIf { nextPhase.isLive },
                selectedId = if (liveId != activeId && liveId != null) liveId else selectedId,
                phase = nextPhase,
                recoveryRequired = status.phase == "recovery",
                effectiveDns = status.dnsServers,
                activeConnectionMode = status.mode,
                proxyPort = status.proxyPort.takeIf { nextPhase.isLive },
                systemProxyApplied = status.systemProxyApplied,
                cloudflareIpv4OnTunnel = status.cloudflareIpv4OnTunnel,
                systemDnsSession = status.systemDnsSession,
                pingProbe = probe,
                pingTarget = target.name,
                pingStats = pingWindow.stats(),
                connectionMessage = overdue?.let {
                    tr("The server has not answered for %s s. It or its port may be blocked; try another tunnel or endpoint.", it)
                } ?: status.detail,
                connectionSince = (connectionSince ?: System.currentTimeMillis().takeIf { liveId != activeId }).takeIf { nextPhase.isLive },
                latencyHistory = when {
                    nextPhase != DesktopPhase.CONNECTED || probe == null -> emptyList()
                    sample -> (latencyHistory + ping).takeLast(40)
                    else -> latencyHistory
                },
                session = listOf(
                    DesktopField("Handshake", status.lastHandshakeSeconds?.let { tr("%s s ago", it) } ?: "—"),
                    DesktopField("Downloaded", status.rxBytes?.let(::formatBytes) ?: "—"),
                    DesktopField("Uploaded", status.txBytes?.let(::formatBytes) ?: "—")
                )
            )
        }
        syncProxy()
        if (!state.showsObservedIp && !state.showsProxyIp) {
            exitLookup?.cancel()
            exitCheckedAt = 0
        } else if (exitLookup?.isActive != true && System.currentTimeMillis() - exitCheckedAt >= 30_000) {
            lookUpExits(liveId)
        }
    }

    private var exitLookup: Job? = null
    private var exitCheckedAt = 0L

    private fun lookUpExits(activeId: String?) {
        val checkTunnel = state.showsObservedIp
        val port = state.proxyPort.takeIf { state.showsProxyIp }
        exitCheckedAt = System.currentTimeMillis()
        exitLookup = scope.launch {
            val tunnel = if (checkTunnel) async(Dispatchers.IO) {
                runCatching { PublicIp.exit(proxy = Proxy.NO_PROXY) }.getOrNull()
            } else null
            val proxy = port?.let {
                async(Dispatchers.IO) { runCatching { PublicIp.exit(proxy = httpProxy(it)) }.getOrNull() }
            }
            val tunnelResult = tunnel?.await()
            val proxyResult = proxy?.await()
            if (state.activeId != activeId) return@launch
            update {
                copy(exit = tunnelResult.takeIf { showsObservedIp },
                    proxyExit = proxyResult.takeIf { showsProxyIp && port == proxyPort })
            }
        }
    }

    private fun httpProxy(port: Int): Proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))

    /** Seconds since connecting while the server has still not answered, once that exceeds the connect timeout. */
    private fun handshakeOverdueSeconds(status: WindowsTunnelStatus): Long? {
        val since = state.connectionSince ?: return null
        val waited = System.currentTimeMillis() - since
        return (waited / 1000).takeIf { status.awaitingHandshake && waited > Failover.connectTimeoutMs(state.competitive, xray = false) }
    }

    /** Records route latency for failover order and switches tunnels when the active one stops answering. */
    private fun watchPath(activeId: String, status: WindowsTunnelStatus, ping: Double?, sampled: Boolean) {
        val now = System.currentTimeMillis()
        if (ping != null) {
            lastAnswerAt = now
            if (now - latencySavedAt > 60_000) {
                latencySavedAt = now
                store.put(LATENCY_KEY + activeId to ping.toLong())
            }
        }
        val overdue = handshakeOverdueSeconds(status)
        if (state.phase != DesktopPhase.CONNECTED && overdue == null) return
        val silentMs = now - lastAnswerAt
        val handshake = status.lastHandshakeSeconds ?: 0L
        val reason = when {
            status.phase == "failed" -> tr("The tunnel stopped")
            overdue != null -> tr("No handshake from the server for %s s", overdue)
            sampled && status.connected && silentMs > Failover.deadPathMs(state.competitive) -> tr("No answer for %s s", silentMs / 1000)
            // Only with the forced keepalive: an idle WireGuard tunnel without one stops handshaking legitimately.
            state.competitive && handshake > STALE_HANDSHAKE_SECONDS -> tr("Handshake stale for %s s", handshake)
            else -> return
        }
        if (!state.failover || operation?.isActive == true) return
        val dead = state.profiles.firstOrNull { it.id == activeId }
        val current = state.activePath
        if (dead != null && current != null) {
            // A relayed tunnel switches path before giving up on the tunnel itself.
            val other = RelayPath.other(current)
            EventLog.warn(tr("%s · switching to %s", reason, pathName(other)))
            lastAnswerAt = now
            run(tr("Switching to %s…", pathName(other)), networkChange = true) {
                withContext(Dispatchers.IO) { tunnels.disconnect() }
                connect(dead, triedPaths = mutableSetOf(activeId + "|" + current))
            }
            return
        }
        val next = nextProfile(setOf(activeId)) ?: return EventLog.error(reason)
        EventLog.warn(tr("%s · switching to %s", reason, next.name))
        lastAnswerAt = now
        run(tr("Switching to %s…", next.name), networkChange = true) {
            withContext(Dispatchers.IO) { tunnels.disconnect() }
            update { copy(selectedId = next.id) }
            connect(next, alreadyTried = setOf(activeId))
        }
    }

    private suspend fun testDns(action: DesktopAction.TestDns) {
        val extra = action.extraResolvers.split(Regex("[,\\s]+")).filter(String::isNotBlank).mapIndexed { index, ip ->
            require(normalizedDnsAddress(ip) != null) { "Enter numeric IPv4 or IPv6 resolver addresses separated by spaces or commas." }
            DesktopDnsResolver("extra-$index", "Extra resolver", ip)
        }
        val selected = if (action.resolverId == null) state.resolvers + extra else listOfNotNull(
            state.resolvers.firstOrNull { it.id == action.resolverId }
                ?: state.dns.firstNotNullOfOrNull { it.savedDnsResolver()?.takeIf { row -> row.id == action.resolverId } }
        )
        require(selected.isNotEmpty()) { "Choose a DNS resolver to test." }
        updateDns(measureResolvers(selected.dnsTargets()), merge = action.resolverId != null)
    }

    private suspend fun analyzeNetwork() {
        update { copy(optimizer = null, suggestedDns = null) }
        val route = samplePath()
        update { copy(optimizer = route) }
        updateDns(measureResolvers(DnsData.scanCandidates(state.resolvers.dnsTargets())), merge = true)
    }

    private suspend fun measureResolvers(resolvers: List<DnsItem>): List<DnsItem> =
        DesktopProbes.dns(resolvers) { tested, total -> progress(tr("Measuring resolvers · %s/%s", tested, total)) }

    private fun updateDns(results: List<DnsItem>, merge: Boolean) {
        val rows = results.map { resolver ->
            DesktopMeasurement(resolver.ip, resolver.provider, resolver.ip, "DNS",
                resolver.pingMs?.toDouble(), resolver.jitterMs?.toDouble(), resolver.lossPct?.toDouble(),
                detail = resolver.notes, status = resolver.status)
        }
        update {
            val current = if (merge) {
                val changed = rows.map(DesktopMeasurement::id).toSet()
                (rows + dns.filterNot { (normalizedDnsAddress(it.endpoint) ?: it.id) in changed })
                    .sortedBy { DnsData.distanceScore(it.latencyMs?.toLong(), it.lossPercent?.toInt(), it.jitterMs?.toLong()) }
            } else rows
            copy(dns = current, suggestedDns = rows.firstOrNull { it.latencyMs != null })
        }
    }

    private fun saveDnsResolver(action: DesktopAction.SaveDnsResolver) {
        val previous = state.resolvers.filter(DesktopDnsResolver::custom)
        if (action.id != null) require(previous.any { it.id == action.id }) { "Choose a custom resolver to edit." }
        val resolver = if (action.id == null) customDnsResolver(action.name, action.address)
            else customDnsResolver(action.name, action.address, action.id)
        require(previous.none { it.id != resolver.id && it.addressKey == resolver.addressKey }) {
            "A custom resolver with this address already exists."
        }
        val next = if (action.id == null) previous + resolver
            else previous.map { if (it.id == resolver.id) resolver else it }
        setCustomResolvers(next)
        notice(tr("Saved %s.", resolver.name))
    }

    private fun deleteDnsResolver(id: String) {
        setCustomResolvers(state.resolvers.filter { it.custom && it.id != id })
        notice("Custom resolver removed.")
    }

    private fun setCustomResolvers(custom: List<DesktopDnsResolver>) {
        store.saveDnsResolvers(custom)
        val next = bundledResolvers + custom
        val addresses = next.map(DesktopDnsResolver::addressKey).toSet()
        update {
            val retained = dns.filter { (normalizedDnsAddress(it.endpoint) ?: it.id) in addresses }
            copy(resolvers = next, dns = retained, suggestedDns = suggestedDns?.takeIf { it in retained })
        }
    }

    private suspend fun samplePath(): DesktopMeasurement {
        val (samples, loss) = NetworkProber.livePingSuite()
        val average = samples.takeIf { it.isNotEmpty() }?.average()
        val jitter = samples.zipWithNext { a, b -> kotlin.math.abs(a - b) }.takeIf { it.isNotEmpty() }?.average()
        val quality = when {
            average == null -> "Unavailable"
            loss > 10 -> "Unstable"
            average < 50 -> "Excellent"
            average < 90 -> "Good"
            average < 140 -> "Fair"
            else -> "High latency"
        }
        return DesktopMeasurement("route", "Current connection", protocol = "TCP",
            latencyMs = average, jitterMs = jitter, lossPercent = loss.toDouble(),
            detail = "Connection attempts to Cloudflare, Google and Quad9.", status = quality)
    }

    /** [address] is one resolver or a primary and secondary list, e.g. "1.1.1.1, 8.8.8.8". */
    private suspend fun applyDns(address: String?) {
        val chosen = address?.let {
            requireNotNull(dnsAddressList(it)?.takeIf { l -> l.size in 1..3 }) {
                "Enter one to three resolver IPs separated by commas."
            }
        }.orEmpty()
        val resolver = chosen.takeIf { it.isNotEmpty() }?.joinToString(", ")
        val active = state.profiles.firstOrNull { it.id == state.activeId }
        val throughTunnel = active != null && state.phase.isLive && state.activeConnectionMode.usesTun
        if (active != null && throughTunnel) {
            withContext(Dispatchers.IO) { tunnels.restoreDns() }
            connect(active, preferredDns = resolver)
        } else {
            try {
                withContext(Dispatchers.IO) {
                    if (resolver == null) tunnels.restoreDns()
                    else tunnels.applyDns(chosen)
                }
            } finally {
                refreshSession()
            }
        }
        preference("preferredDns", resolver) { copy(preferredDns = resolver) }
        val skipped = if (throughTunnel) chosen.filterNot(::reachableThroughTunnel) else emptyList()
        when {
            resolver == null -> notice(if (throughTunnel) tr("Restored the tunnel's default DNS.") else "Restored the default DNS settings.")
            skipped.isNotEmpty() -> notice(tr("Local DNS unavailable through the tunnel · %s", skipped.joinToString(", ")))
            state.appliedDns == null -> notice(tr("Could not confirm the selected DNS."))
            else -> {
                EventLog.info(tr("DNS set to %s", resolver))
                notice(tr("Using DNS %s.", resolver))
            }
        }
        if (throughTunnel) return
        if (resolver == null) return update { copy(dnsInterception = null) }
        // Applied is not the same as in effect: some networks answer port 53 themselves.
        progress("Checking whether this network redirects DNS…")
        val check = withContext(Dispatchers.IO) { DnsInterception.detect() }
        update { copy(dnsInterception = check) }
        if (check?.intercepted == true) {
            EventLog.warn(tr("This network answers every DNS query itself (%s); the selected DNS cannot take effect", check.answeredBy.orEmpty()))
            notice("Your network answers every DNS query itself, so the selected DNS cannot take effect. Connect a tunnel to use your own DNS.")
        }
    }

    private suspend fun loadCatalog() {
        if (catalog.isNotEmpty()) return
        progress("Reading game catalog…")
        catalog = withContext(Dispatchers.IO) { WindowsCatalog.games(store.directory) }
    }

    private suspend fun discoverGames() {
        if (catalog.isEmpty()) {
            loadCatalog()
            presentGames()
        }
        progress("Scanning this PC for games…")
        installed = withContext(Dispatchers.IO) { WindowsCatalog.installedGames() }
        presentGames()
    }

    private fun presentGames() = update {
        copy(games = WindowsCatalog.presentGames(allGames, installed.orEmpty(), customGames.mapTo(mutableSetOf(), WindowsGame::id)),
            gamesScanned = installed != null,
            pingTarget = pingTarget().name)
    }

    private suspend fun testGame(id: String, compare: Boolean) {
        val game = allGames.firstOrNull { it.id == id } ?: return
        require(game.hosts.isNotEmpty()) { "This game has no catalog HTTPS endpoint." }
        val routes = buildList {
            add(ProbeRoute.Current)
            state.proxyPort?.let { add(ProbeRoute.LocalProxy(it)) }
            if (compare) {
                (dnsAddressList(state.preferredDns).orEmpty() + listOf("1.1.1.1", "8.8.8.8", "9.9.9.9"))
                    .distinct().take(4).forEach { add(ProbeRoute.Resolver(it)) }
                if (!state.phase.isLive) state.profiles.take(4).forEach { add(ProbeRoute.Config(it.name, it.config)) }
            }
        }
        update { copy(gameTests = emptyList(), gameRouteStatus = null) }
        val result = try {
            DesktopProbes.game(game.hosts, routes) { measured -> presentGameTests(game, measured, measuring = true) }
        } catch (e: CancellationException) {
            update { copy(gameTests = gameTests.map { it.copy(status = "Stopped") }) }
            throw e
        }
        presentGameTests(game, result)
        val message = result.recommendedRoute?.let { tr("Best measured route · %s", it) } ?: tr("No game endpoint answered.")
        notice(if (compare && state.phase.isLive) tr("%s. Disconnect the tunnel to compare saved profiles.", message) else message)
    }

    private suspend fun findGameRoute(id: String) {
        val game = allGames.firstOrNull { it.id == id } ?: return
        require(!state.phase.isLive && state.phase != DesktopPhase.DISCONNECTING && !state.recoveryRequired) {
            "Disconnect the tunnel before finding a game route."
        }
        val profiles = state.profiles.filter {
            it.ipv4Default && state.modeFor(it).usesTun && it.id !in state.relays &&
                (it.kind == "Xray" || it.kind == "WireGuard")
        }.sortedBy { it.id != state.selectedId }.take(4)
        require(profiles.isNotEmpty()) { "Add an IPv4 TUN profile to find a game route." }
        update { copy(gameTests = emptyList(), gameRouteStatus = null) }
        val target = DesktopProbes.gameUdpTarget() ?: error("Could not resolve the UDP test server.")
        val routes = profiles.map { ProbeRoute.Config(it.name, tunedConfig(it), it.id) }
        val report = DesktopProbes.game(game.hosts, routes, udpTarget = target, fragment = state.tlsFragment)
        presentGameTests(game, report)

        fun result(message: String) {
            update { copy(gameRouteStatus = message) }
            notice(message)
        }

        val best = report.gameRoutes().firstOrNull()
        if (best == null) {
            result(tr("No route passed both the publisher HTTPS and UDP tests."))
            return
        }
        if (best.profileId == null) {
            result(tr("Kept the current route · %s", game.title))
            return
        }
        val profile = profiles.first { it.id == best.profileId }
        val current = report.routes.first()
        val baseline = current.udp?.seenAddresses.orEmpty()
        val expected = best.udp?.seenAddresses.orEmpty()

        require(!state.phase.isLive && state.phase != DesktopPhase.DISCONNECTING && !state.recoveryRequired) {
            "Disconnect the tunnel before finding a game route."
        }
        applyingNetwork = true
        progress(tr("Verifying the route through %s…", profile.name))
        try {
            connectOnce(profile, null, state.preferredDns)
            val verified = DesktopProbes.verifyGameRoute(report.host, target)
            refreshSession()
            val usedBaseline = baseline.intersect(expected).isEmpty() &&
                baseline.intersect(verified?.seenAddresses.orEmpty()).isNotEmpty()
            val stillBetter = report.copy(routes = listOf(current, best.copy(udp = verified)))
                .gameRoutes().firstOrNull()?.profileId == profile.id
            check(stillBetter && !usedBaseline && state.phase == DesktopPhase.CONNECTED &&
                (DesktopPlatform.linux || state.cloudflareIpv4OnTunnel == true)) {
                "The selected tunnel failed verification after connecting."
            }
        } catch (failure: Exception) {
            withContext(NonCancellable) {
                try {
                    withContext(Dispatchers.IO) { tunnels.disconnect() }
                } finally {
                    refreshSession()
                }
            }
            result(tr(failure.message ?: "The selected tunnel failed verification after connecting."))
            if (failure is CancellationException) throw failure
            return
        }
        store.put("selectedId" to profile.id, "pingTargetGame" to game.id)
        pingWindow.clear()
        update {
            copy(selectedId = profile.id, endpointTests = emptyList(), pingTarget = pingTarget().name,
                pingProbe = null, pingStats = null, latencyHistory = emptyList())
        }
        endpointProfile = null
        result(tr("Applied and verified · %s", profile.name))
    }

    private fun presentGameTests(game: WindowsGame, result: GameTest, measuring: Boolean = false) = update {
        copy(gameTests = result.routes.mapIndexed { index, route ->
            val status = when {
                measuring -> "Measuring"
                route.stats.successful > 0 -> "Measured"
                else -> "No response"
            }
            val detail = buildString {
                append(tr("%s · %s of %s probes responded", game.title, route.stats.successful, route.stats.attempts))
                if (!measuring && route.error != null) append("\n${route.error}")
                route.udp?.let {
                    append("\n")
                    append(tr("UDP to %s · %s of %s responses · p95 %s · jitter %s", result.udpEndpoint, it.stats.successful, it.stats.attempts,
                        measurementValue(it.p95Ms?.toDouble(), "ms"), measurementValue(it.jitterMs?.toDouble(), "ms")))
                }
            }
            DesktopMeasurement("game-$index", route.label, result.host, "HTTPS", route.stats.latencyMs?.toDouble(),
                route.stats.jitterMs?.toDouble(), route.stats.lossPct?.toDouble(),
                detail = detail, status = status)
        })
    }

    private suspend fun createWarp(test: Boolean) {
        disconnectedForTest()
        val existing = state.profiles.firstOrNull { it.id == store.string("warpProfile") }
        if (existing != null) {
            store.put("selectedId" to existing.id)
            update { copy(selectedId = existing.id) }
            notice("Selected the existing WARP profile.")
            return
        }
        val key = persistentKey("warpKey")
        val created = withContext(Dispatchers.IO) { WarpProvisioning.register(key) }
        val profile = saveProfile(created.confText, "WARP")
        store.put("warpProfile" to profile.id)
        if (test) {
            scanEndpoints(profile, WireGuardProbe.setupEndpoints(created.endpoints).joinToString("\n"))
            state.endpointTests.firstOrNull { it.latencyMs != null }?.let { useEndpoint(it.endpoint) }
        }
    }

    private suspend fun scanEndpoints(profile: DesktopProfile, endpoints: String) {
        disconnectedForTest()
        val results = DesktopProbes.endpoints(profile.config, endpoints) { index, total, endpoint ->
            progress(tr("Testing WireGuard endpoint %s/%s · %s", index, total, endpoint))
        }
        endpointProfile = profile
        update { copy(endpointTests = results.map {
            DesktopMeasurement(it.endpoint, it.endpoint, it.endpoint, "WireGuard", it.ms?.toDouble(),
                detail = it.error.orEmpty(), status = if (it.ms == null) "Unavailable" else "Measured")
        }) }
        notice(if (results.any { it.ms != null }) "Endpoint tests finished." else "No endpoint reached Cloudflare through WireGuard.")
    }

    private fun useEndpoint(endpoint: String) {
        val profile = selected()
        require(profile != null && profile == endpointProfile) { "Scan endpoints for the current profile first." }
        require(state.endpointTests.any { it.endpoint == endpoint && it.latencyMs != null }) { "Select a tested endpoint." }
        val config = AwgConfig.parse(profile.config)
        val updated = config.copy(peers = listOf(config.peers.single().copy(endpoint = endpoint)))
        endpointProfile = saveProfile(updated.toConfText(), profile.name, profile.id)
        notice(tr("Saved endpoint %s.", endpoint))
    }

    private suspend fun enroll(action: DesktopAction.Enroll) {
        val url = HostedProvisioning.normalizeServer(action.url)
        require(action.token.isNotBlank()) { "Enter the enrollment token." }
        val key = persistentKey("enrollment:$url")
        val profile = withContext(Dispatchers.IO) { HostedProvisioning.register(url, action.token.trim(), key) }
        saveProfile(profile.confText, action.name.ifBlank { "Self-hosted WireGuard" })
    }

    private fun persistentKey(id: String): String = EnrollmentKey.loadOrCreate(
        read = { store.string(id).ifBlank { null } },
        write = { key -> store.put(id to key); true },
        generate = Keys::generatePrivateKey
    )

    private fun presentSubscriptions() = update {
        copy(subscription = subscriptions.map { entry ->
            val endpoint = if (':' in entry.host && !entry.host.startsWith("[")) "[${entry.host}]:${entry.port}"
                else "${entry.host}:${entry.port}"
            DesktopMeasurement(entry.id, entry.name, endpoint, entry.type,
                latencyMs = entry.pingMs?.toDouble(), lossPercent = entry.lossPct?.toDouble(),
                detail = entry.region, status = entry.status, canAdd = entry.conf.isNotBlank())
        })
    }

    private suspend fun inspect() {
        val engines = withContext(Dispatchers.IO) {
            listOf(
                "WireGuard" to DesktopEngines::wireGuard,
                "AmneziaWG" to DesktopEngines::amnezia,
                "Xray" to DesktopEngines::xray
            ).map { (name, resolve) ->
                DesktopField(name, runCatching { resolve().toString() }.getOrElse { it.message ?: "Unavailable" })
            }
        }
        val service = if (DesktopPlatform.linux) null else withContext(Dispatchers.IO) {
            when {
                WindowsService.runningProcessId() != null -> "Installed and running"
                WindowsService.installed() -> "Installed, not running"
                else -> "Installs on the first connection"
            }
        }
        update { copy(engines = engines, engineSummary = "WireGuard | AmneziaWG | Xray", networkService = service) }
    }

    private fun saveProfile(config: String, name: String, id: String? = null): DesktopProfile {
        val parsed = desktopProfile(config, name, id ?: UUID.randomUUID().toString())
        val identity = parsed.configurationIdentity()
        val profile = if (id == null) state.profiles.firstOrNull { it.configurationIdentity() == identity } ?: parsed else parsed
        val next = if (state.profiles.none { it.id == profile.id }) state.profiles + profile
            else state.profiles.map { if (it.id == profile.id) profile else it }
        store.saveProfiles(next, profile.id)
        update { copy(profiles = next, selectedId = profile.id, notice = tr("Saved %s.", profile.name)) }
        return profile
    }

    private fun importProfiles(configs: List<String>, name: String, names: List<String> = emptyList()) {
        var next = state.profiles
        var selected = state.selectedId
        var accepted = 0
        val byConfig = linkedMapOf<String, DesktopProfile>()
        next.forEach { byConfig.putIfAbsent(it.configurationIdentity(), it) }
        configs.forEachIndexed { index, text ->
            val title = names.getOrNull(index) ?: name.takeIf { configs.size == 1 }.orEmpty()
            val profile = runCatching { desktopProfile(text, title) }.getOrNull() ?: return@forEachIndexed
            val existing = byConfig.putIfAbsent(profile.configurationIdentity(), profile)
            if (existing == null) next = next + profile
            selected = existing?.id ?: profile.id
            accepted++
        }
        require(accepted > 0) { "No valid WireGuard or Xray profiles were found." }
        store.saveProfiles(next, selected)
        update { copy(profiles = next, selectedId = selected, notice = tr("Imported %s of %s profiles.", accepted, configs.size)) }
    }

    private fun deleteProfile(id: String) {
        require(id != state.activeId) { "Disconnect this profile before deleting it." }
        val next = state.profiles.filterNot { it.id == id }
        val selected = if (state.selectedId == id) next.firstOrNull()?.id else state.selectedId
        store.saveProfiles(next, selected)
        update { copy(profiles = next, selectedId = selected, notice = "Profile deleted.") }
    }

    private fun selected(): DesktopProfile? = state.profiles.firstOrNull { it.id == state.selectedId }

    private fun disconnectedForTest() {
        require(!state.phase.isLive && !state.recoveryRequired) {
            "Disconnect or restore the active WhiteGame tunnel before testing profiles."
        }
    }

    private fun formatBytes(value: Long): String = when {
        value >= 1_048_576 -> "%.1f MiB".format(value / 1_048_576.0)
        value >= 1_024 -> "%.1f KiB".format(value / 1_024.0)
        else -> "$value B"
    }

    private fun progress(text: String) = update { copy(busy = text) }
    private fun notice(text: String) = update { copy(notice = text) }
    private fun preference(key: String, value: Any?, change: DesktopState.() -> DesktopState) {
        store.put(key to value)
        update(change)
    }

    private fun update(change: DesktopState.() -> DesktopState) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { update(change) }
            return
        }
        state = state.change()
        window.render(state)
    }

    internal companion object {
        const val SHOW_REQUEST = "show.request"
        const val LATENCY_KEY = "latency:"
        const val RELAY_KEY = "relay:"
        const val PATH_MS_KEY = "pathms:"
        // WireGuard drops a session whose last handshake is older than 180 s.
        const val STALE_HANDSHAKE_SECONDS = 180L
    }
}

private object SwingDispatcher : CoroutineDispatcher() {
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = !SwingUtilities.isEventDispatchThread()
    override fun dispatch(context: CoroutineContext, block: Runnable) = SwingUtilities.invokeLater(block)
}

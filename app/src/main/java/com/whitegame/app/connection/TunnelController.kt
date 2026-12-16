package com.whitegame.app.connection

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import com.whitegame.app.model.TunnelState
import com.whitegame.app.xray.XrayBridge
import com.whitegame.app.xray.XrayConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.amnezia.awg.GoBackend
import javax.inject.Inject
import javax.inject.Singleton
import com.whitegame.app.i18n.tr
import com.whitegame.app.log.EventLog
import com.whitegame.app.network.ConsoleProxy
import com.whitegame.app.network.PublicIp
import com.whitegame.app.network.RouteProbe
import java.net.Proxy

/**
 * Owns the tunnel state machine: start/stop requests, connect timeout, auto-reconnect on a
 * dead path, and the single source of truth the UI observes.
 *
 * Two tunnel backends feed it the same [TunnelBus] events — the AmneziaWG engine in
 * [WhiteGameVpnService] and the Xray core behind [XrayBridge] — plus DNS-only mode, which
 * applies a DNS server to the whole phone while no tunnel is up.
 */
@Singleton
class TunnelController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: TunnelStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(TunnelState.DISCONNECTED)
    val state: StateFlow<TunnelState> = _state.asStateFlow()

    private val _status = MutableStateFlow("Not connected")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _error = MutableStateFlow("")
    val error: StateFlow<String> = _error.asStateFlow()

    private val _activeTunnel = MutableStateFlow<SavedTunnel?>(null)
    val activeTunnel: StateFlow<SavedTunnel?> = _activeTunnel.asStateFlow()

    private val _stats = MutableStateFlow(TunnelStats())
    val stats: StateFlow<TunnelStats> = _stats.asStateFlow()

    private val _connectedSince = MutableStateFlow<Long?>(null)
    val connectedSince: StateFlow<Long?> = _connectedSince.asStateFlow()

    /** Latest connection probe sent through the active tunnel. */
    private val _latencyMs = MutableStateFlow<Long?>(null)
    val latencyMs: StateFlow<Long?> = _latencyMs.asStateFlow()
    private val _probeHost = MutableStateFlow<String?>(null)
    val probeHost: StateFlow<String?> = _probeHost.asStateFlow()
    private val _observedExit = MutableStateFlow<PublicIp.Exit?>(null)
    val observedExit: StateFlow<PublicIp.Exit?> = _observedExit.asStateFlow()
    private val connectivity by lazy { context.getSystemService(ConnectivityManager::class.java) }

    /** The game whose servers the live ping samples, shown in the notification mid-match. */
    private val _pingTarget = MutableStateFlow(PingTarget.DEFAULT)
    val pingTarget: StateFlow<PingTarget> = _pingTarget.asStateFlow()

    private val _pingStats = MutableStateFlow<PingStats?>(null)
    val pingStats: StateFlow<PingStats?> = _pingStats.asStateFlow()
    private val pingWindow = PingWindow()

    /** Which way the active WireGuard tunnel runs: [RelayPath.DIRECT], [RelayPath.RELAY] or null (no relay set). */
    private val _activePath = MutableStateFlow<String?>(null)
    val activePath: StateFlow<String?> = _activePath.asStateFlow()

    /** Console SharePoint: serve [ConsoleProxy] on the local network while a WireGuard tunnel is up. */
    private val _share = MutableStateFlow(false)
    val share: StateFlow<Boolean> = _share.asStateFlow()

    private val _shareInfo = MutableStateFlow<ShareInfo?>(null)
    val shareInfo: StateFlow<ShareInfo?> = _shareInfo.asStateFlow()
    private var proxy: ConsoleProxy? = null
    private var shareJob: Job? = null

    private val _killSwitch = MutableStateFlow(false)
    val killSwitch: StateFlow<Boolean> = _killSwitch.asStateFlow()

    private val _autoReconnect = MutableStateFlow(true)
    val autoReconnect: StateFlow<Boolean> = _autoReconnect.asStateFlow()

    /** Switch to the next best saved tunnel the moment the current one times out or dies. */
    private val _failover = MutableStateFlow(true)
    val failover: StateFlow<Boolean> = _failover.asStateFlow()

    /** Only games go through the tunnel, with faster failure detection and a tighter keepalive. */
    private val _competitive = MutableStateFlow(false)
    val competitive: StateFlow<Boolean> = _competitive.asStateFlow()

    /** TLS fragment for Xray configs, so SNI filtering cannot read the server name. On by default. */
    private val _tlsFragment = MutableStateFlow(true)
    val tlsFragment: StateFlow<Boolean> = _tlsFragment.asStateFlow()

    /**
     * The DNS the user applied this session. It lives only as long as the app: closing the app
     * hands DNS back to Android, so it is deliberately not persisted.
     */
    private val _preferredDns = MutableStateFlow(WhiteGameVpnService.dnsStatus.dns)
    val preferredDns: StateFlow<String?> = _preferredDns.asStateFlow()

    private val _systemDns = MutableStateFlow(WhiteGameVpnService.dnsStatus)
    val systemDns: StateFlow<TunnelBus.Event.SystemDns> = _systemDns.asStateFlow()
    private val _tunnelDnsServers = MutableStateFlow<List<String>>(emptyList())
    val tunnelDnsServers: StateFlow<List<String>> = _tunnelDnsServers.asStateFlow()

    private val prefs = context.getSharedPreferences("wg_tunnel_prefs", Context.MODE_PRIVATE)
    private val _selectedApps = MutableStateFlow(prefs.getStringSet("selected_vpn_apps", null)?.toSet())
    val selectedApps: StateFlow<Set<String>?> = _selectedApps.asStateFlow()
    private var lastTunnelId: String? = null
    /** Tunnels already tried since the user pressed Connect; failover never loops back to them. */
    private val triedIds = mutableSetOf<String>()
    /** "id|path" pairs already tried; a relayed tunnel gets its other path before another tunnel. */
    private val triedPaths = mutableSetOf<String>()
    private var reconnectAttempts = 0
    private var userStopped = false
    private var watchdog: Job? = null
    private var pingJob: Job? = null
    private var restartJob: Job? = null
    private var dnsJob: Job? = null

    /** Which backend the current attempt uses; events from the other one are stale. */
    private var usingXray = false

    /** Last rx counter seen, and when it last moved — the real proof a path is alive. */
    private var lastTraffic = 0L
    private var lastTrafficAt = 0L

    val engineVersion: String get() = GoBackend.versionOrError()
    val engineAvailable: Boolean get() = GoBackend.isAvailable

    init {
        _killSwitch.value = prefs.getBoolean("kill_switch", false)
        _autoReconnect.value = prefs.getBoolean("auto_reconnect", true)
        _failover.value = prefs.getBoolean("failover", true)
        _competitive.value = prefs.getBoolean("competitive", false)
        _tlsFragment.value = prefs.getBoolean("tlsFragment", true)
        _share.value = prefs.getBoolean("share", false)
        scope.launch { _state.collect { syncShare() } }
        val targetHosts = prefs.getString("ping_target_hosts", null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
        if (targetHosts.isNotEmpty()) {
            _pingTarget.value = PingTarget(prefs.getString("ping_target_name", null).orEmpty(), targetHosts)
        }
        XrayBridge.register(context)

        scope.launch {
            TunnelBus.events.collect { ev ->
                if (ev is TunnelBus.Event.SystemDns) {
                    _systemDns.value = ev
                    return@collect
                }
                if (ev is TunnelBus.Event.Connected && ev.recovered) {
                    if (userStopped || _state.value.isLive) return@collect
                    usingXray = true
                    lastTunnelId = ev.tunnelId
                    triedIds += ev.tunnelId
                }
                if (ev is TunnelBus.Event.Disconnected && ev.stopRequested) {
                    // Disconnect in a notification or Android revoking the VPN: nothing may bring a VPN back on its own.
                    dnsJob?.cancel()
                    _preferredDns.value = null
                }
                if (ev.xray != usingXray) return@collect
                when (ev) {
                    is TunnelBus.Event.Connected -> {
                        if (userStopped) return@collect
                        resetTrafficWindow()
                        _state.value = TunnelState.CONNECTING
                        _status.value = if (usingXray) "Reaching the server…" else "Handshaking…"
                        _error.value = ""
                        _activeTunnel.value = store.find(ev.tunnelId)
                        _tunnelDnsServers.value = ev.dnsServers
                        _connectedSince.value = System.currentTimeMillis()
                    }

                    is TunnelBus.Event.Disconnected -> {
                        if (ev.stopRequested) {
                            userStopped = true
                            restartJob?.cancel()
                        }
                        EventLog.info(tr(ev.reason))
                        watchdog?.cancel()
                        stopPingLoop()
                        disconnected(ev.reason, keepFailure = ev.xray && !ev.stopRequested && _state.value == TunnelState.FAILED)
                        // No VPN starts again on its own after a Disconnect, not even DNS-only mode.
                    }

                    is TunnelBus.Event.Failed -> {
                        watchdog?.cancel()
                        stopPingLoop()
                        _activeTunnel.value = null
                        _tunnelDnsServers.value = emptyList()
                        _connectedSince.value = null
                        _stats.value = TunnelStats()
                        fail(ev.message)
                    }

                    is TunnelBus.Event.Stats -> onStats(ev.stats)
                    is TunnelBus.Event.SystemDns -> Unit
                }
            }
        }
    }

    private val backendRunning: Boolean
        get() = if (usingXray) XrayBridge.isRunning else WhiteGameVpnService.isRunning

    /**
     * A tunnel only counts as connected once a handshake lands — a TUN device that never
     * completes one looks "up" while carrying nothing. (For Xray, the "handshake" is the last
     * successful round trip through the server.)
     *
     * Past the first handshake, staleness alone is not proof of death: WireGuard only rekeys
     * when there is traffic, so an idle tunnel ages out of [TunnelStats.isHealthy] while still
     * being perfectly usable. Tearing that down is what threw people off the tunnel at random.
     * A path counts as dead only when the handshake is stale *and* no bytes have moved through
     * it for [DEAD_PATH_MS] — then, and only then, is it worth switching.
     */
    private fun onStats(s: TunnelStats) {
        if (userStopped || !_state.value.isLive || !backendRunning) return
        _stats.value = s
        val now = System.currentTimeMillis()
        // Received bytes only: the app keeps pinging through the tunnel, so tx rises even
        // into a black hole. Bytes coming back are the only proof the far end is still there.
        val moved = s.rxBytes
        if (moved != lastTraffic || lastTrafficAt == 0L) {
            lastTraffic = moved
            lastTrafficAt = now
        }
        val quietMs = now - lastTrafficAt

        when {
            !s.hasHandshake -> {
                _state.value = TunnelState.CONNECTING
                _status.value = if (usingXray) "Reaching the server…" else "Handshaking…"
            }

            !s.isPathDead(quietMs, Failover.deadPathMs(_competitive.value)) -> {
                watchdog?.cancel()
                if (_state.value != TunnelState.CONNECTED) {
                    reconnectAttempts = 0
                    startPingLoop()
                    _activeTunnel.value?.let { EventLog.info(tr("Connected · %s", it.name)) }
                }
                _state.value = TunnelState.CONNECTED
                _status.value = if (s.isHealthy) "Connected" else "Connected · idle"
            }

            else -> {
                _status.value = tr("Path dead for %ss", quietMs / 1000)
                val alreadyRetrying = _state.value == TunnelState.RECONNECTING
                if (!alreadyRetrying && switchToNext(_status.value)) return
                if (_autoReconnect.value && !userStopped && !alreadyRetrying) {
                    EventLog.warn(_status.value)
                    _state.value = TunnelState.RECONNECTING
                    restartJob?.cancel()
                    restartJob = scope.launch { reconnect() }
                }
            }
        }
    }

    /** Measure only routes the active VPN can actually carry for this app. */
    private fun startPingLoop() {
        pingJob?.cancel()
        pingWindow.clear()
        pingJob = scope.launch {
            if (!usingXray) launch {
                while (true) {
                    val network = activeVpnNetwork()
                    val exit = network?.let {
                        withContext(Dispatchers.IO) {
                            val host = routedAddress(it, listOf(PublicIp.IPV4, PublicIp.IPV6))?.hostAddress ?: return@withContext null
                            runCatching { PublicIp.exit(host = host) { url -> it.openConnection(url, Proxy.NO_PROXY) } }.getOrNull()
                        }
                    }
                    _observedExit.value = exit.takeIf { activeVpnNetwork() == network }
                    delay(if (_observedExit.value == null) 10_000 else 60_000)
                }
            }
            while (true) {
                val previousHost = _probeHost.value
                val ms = if (usingXray) {
                    _probeHost.value = XrayBridge.probeHost
                    _observedExit.value = XrayBridge.observedExit
                    XrayBridge.latencyMs
                } else {
                    val target = _pingTarget.value
                    val network = activeVpnNetwork()
                    val reading = network?.let {
                        withContext(Dispatchers.IO) {
                            val hosts = if (target == PingTarget.DEFAULT) listOf(PublicIp.IPV4, PublicIp.IPV6) else target.hosts
                            val host = routedAddress(it, hosts)?.hostAddress ?: return@withContext null
                            host to RouteProbe.connectMs(host, timeoutMs = 1500, socketFactory = it.socketFactory)
                        }
                    }
                    if (target != _pingTarget.value || network != activeVpnNetwork()) continue
                    _probeHost.value = reading?.first
                    reading?.second
                }
                if (previousHost != _probeHost.value) pingWindow.clear()
                _latencyMs.value = ms
                pingWindow.add(ms)
                val stats = pingWindow.stats()
                _pingStats.value = stats
                liveLine = stats?.let { tr("%s · %s", it.summary(), _probeHost.value.orEmpty()) }
                // Remembered per tunnel so failover can pick the fastest one next time.
                val id = _activeTunnel.value?.id
                if (ms != null && id != null) prefs.edit().putLong(LATENCY_KEY + id, ms).apply()
                delay(2000)
            }
        }
    }

    private fun activeVpnNetwork(): Network? = connectivity?.activeNetwork?.takeIf {
        connectivity?.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    private fun routedAddress(network: Network, hosts: List<String>): java.net.InetAddress? {
        val routes = connectivity?.getLinkProperties(network)?.routes.orEmpty()
        return hosts.asSequence().flatMap { host ->
            runCatching { network.getAllByName(host).asSequence() }.getOrDefault(emptySequence())
        }.firstOrNull { address -> routes.any { route -> route.matches(address) } }
    }

    /** Picks the game the live ping follows; null goes back to [PingTarget.DEFAULT]. */
    fun setPingTarget(target: PingTarget?) {
        val next = target?.takeIf { it.hosts.isNotEmpty() } ?: PingTarget.DEFAULT
        _pingTarget.value = next
        pingWindow.clear()
        _pingStats.value = null
        prefs.edit()
            .putString("ping_target_name", next.name.takeIf { target != null })
            .putString("ping_target_hosts", next.hosts.joinToString("\n").takeIf { target != null })
            .apply()
    }

    // ---- Console SharePoint ----

    fun setShare(enabled: Boolean) {
        _share.value = enabled
        prefs.edit().putBoolean("share", enabled).apply()
        syncShare()
    }

    /** Runs the proxy exactly while sharing is on and a WireGuard/AmneziaWG tunnel is connected. */
    private fun syncShare() {
        val connected = _state.value == TunnelState.CONNECTED
        val wanted = _share.value && connected && !usingXray
        if (!wanted) {
            shareJob?.cancel()
            shareJob = null
            proxy?.let {
                it.close()
                EventLog.info(tr("Console sharing stopped"))
            }
            proxy = null
            _shareInfo.value = when {
                _share.value && connected && usingXray -> ShareInfo(error = "Sharing works with WireGuard and AmneziaWG tunnels")
                else -> null
            }
            return
        }
        if (proxy != null) return
        val started = ConsoleProxy()
        val port = try {
            started.start()
        } catch (e: Exception) {
            started.close()
            _shareInfo.value = ShareInfo(error = tr("Could not open port %s: %s", ConsoleProxy.DEFAULT_PORT, e.message ?: e.javaClass.simpleName))
            return
        }
        proxy = started
        EventLog.info(tr("Console sharing on port %s", port))
        shareJob = scope.launch {
            while (true) {
                _shareInfo.value = ShareInfo(localAddresses(), port, started.activeClients)
                delay(2000)
            }
        }
    }

    /** IPv4 addresses a console on the same Wi-Fi or this phone's hotspot can reach. */
    private fun localAddresses(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }
            .flatMap { nic -> nic.inetAddresses.toList().filter { it is java.net.Inet4Address && it.isSiteLocalAddress }.map { it.hostAddress.orEmpty() } }
            .distinct()
    }.getOrDefault(emptyList())

    // ---- Host Relay Path ----

    fun relayOf(id: String): String? = prefs.getString(RELAY_KEY + id, null)?.takeIf { it.isNotBlank() }

    /** Saves or clears (blank) the relay of a WireGuard tunnel. @throws ConfigException */
    fun setRelay(id: String, address: String) {
        val tunnel = store.find(id) ?: throw ConfigException("That tunnel no longer exists")
        val edit = prefs.edit().remove(PATH_MS_KEY + id + "|" + RelayPath.DIRECT).remove(PATH_MS_KEY + id + "|" + RelayPath.RELAY)
        if (address.isBlank()) {
            edit.remove(RELAY_KEY + id).apply()
            return
        }
        if (tunnel.isXray) throw ConfigException("Xray links cannot use a relay")
        RelayPath.apply(tunnel.parse(), address)
        edit.putString(RELAY_KEY + id, RelayPath.normalize(address)).apply()
    }

    fun pathMs(id: String, path: String): Long? = prefs.getLong(PATH_MS_KEY + id + "|" + path, -1L).takeIf { it >= 0 }

    /**
     * Measures a WireGuard handshake plus an HTTPS request over each path and remembers both,
     * so the next connection starts on the faster one. Standard WireGuard only.
     */
    suspend fun testPaths(id: String): Pair<Result<Long>, Result<Long>> {
        val tunnel = store.find(id) ?: throw ConfigException("That tunnel no longer exists")
        val relay = relayOf(id) ?: throw ConfigException("Set a relay first")
        if (_state.value != TunnelState.DISCONNECTED && _state.value != TunnelState.FAILED) {
            throw ConfigException("Disconnect before testing paths")
        }
        if (!XrayBridge.isSupported) throw ConfigException(XrayBridge.UNSUPPORTED)
        val config = tunnel.parse()
        val direct = config.peers.singleOrNull()?.endpoint ?: throw ConfigException("A relay needs a config with exactly one peer")
        val results = listOf(RelayPath.DIRECT to direct, RelayPath.RELAY to relay).map { (path, endpoint) ->
            val result = XrayBridge.delay(context, WireGuardProbe.parsed(config, endpoint))
            prefs.edit().apply {
                val ms = result.getOrNull()
                if (ms != null) putLong(PATH_MS_KEY + id + "|" + path, ms) else remove(PATH_MS_KEY + id + "|" + path)
            }.apply()
            result
        }
        return results[0] to results[1]
    }

    /** The path a fresh attempt uses: the faster measured one, else the relay. */
    private fun preferredPath(id: String): String? {
        relayOf(id) ?: return null
        return RelayPath.preferred(pathMs(id, RelayPath.DIRECT), pathMs(id, RelayPath.RELAY))
    }

    internal fun wireGuardUdpProbe(tunnel: SavedTunnel): XrayConfig.Parsed {
        check(tunnel.kind == TunnelKind.WIREGUARD)
        val config = tunnel.parse()
        val relay = relayOf(tunnel.id)?.takeIf { preferredPath(tunnel.id) == RelayPath.RELAY }
        return WireGuardProbe.forUdpTest(relay?.let { RelayPath.apply(config, it) } ?: config)
    }

    /** The other path of a relayed tunnel, if it has not been tried since Connect. */
    private fun untriedPath(id: String): String? {
        val first = preferredPath(id) ?: return null
        return listOf(first, RelayPath.other(first)).firstOrNull { "$id|$it" !in triedPaths }
    }

    private fun latencyOf(id: String): Long? =
        prefs.getLong(LATENCY_KEY + id, -1L).takeIf { it >= 0 }

    /**
     * Instant replacement: on a timeout or dead path, start the next untried saved tunnel
     * (fastest last measured first) right away. False when failover is off or none is left.
     */
    private fun switchToNext(reason: String): Boolean {
        if (!_failover.value || userStopped) return false
        val current = lastTunnelId
        if (current != null && untriedPath(current) != null) {
            val path = untriedPath(current)
            EventLog.warn(tr("%s · switching to %s", tr(reason), tr(if (path == RelayPath.RELAY) "relay path" else "direct path")))
            _state.value = TunnelState.RECONNECTING
            _status.value = tr("Switching to %s…", tr(if (path == RelayPath.RELAY) "relay path" else "direct path"))
            restartJob?.cancel()
            stopPingLoop()
            restartJob = scope.launch {
                delay(300)
                if (!userStopped) startConnection(current)
            }
            return true
        }
        val next = Failover.next(store.tunnels.value.map { it.id }, triedIds, ::latencyOf) ?: return false
        val target = store.find(next) ?: return false
        EventLog.warn(tr("%s · switching to %s", tr(reason), target.name))
        _state.value = TunnelState.RECONNECTING
        _status.value = tr("Switching to %s…", target.name)
        restartJob?.cancel()
        stopPingLoop()
        restartJob = scope.launch {
            delay(300)
            if (!userStopped) {
                store.select(next)
                startConnection(next)
            }
        }
        return true
    }

    /** A connection attempt failed: fail over when allowed, otherwise surface the error. */
    private fun fail(message: String) {
        if (switchToNext(message)) return
        EventLog.error(tr(message))
        _state.value = TunnelState.FAILED
        _error.value = message
        _status.value = message
    }

    private fun resetTrafficWindow() {
        lastTraffic = 0L
        lastTrafficAt = 0L
    }

    private fun stopPingLoop() {
        pingJob?.cancel()
        pingJob = null
        _latencyMs.value = null
        _probeHost.value = null
        _observedExit.value = null
        _pingStats.value = null
        liveLine = null
    }

    fun setKillSwitch(v: Boolean) {
        _killSwitch.value = v
        prefs.edit().putBoolean("kill_switch", v).apply()
    }

    fun setAutoReconnect(v: Boolean) {
        _autoReconnect.value = v
        prefs.edit().putBoolean("auto_reconnect", v).apply()
        if (!v) restartJob?.cancel()
    }

    fun setFailover(v: Boolean) {
        _failover.value = v
        prefs.edit().putBoolean("failover", v).apply()
    }

    fun setTlsFragment(v: Boolean) {
        _tlsFragment.value = v
        prefs.edit().putBoolean("tlsFragment", v).apply()
    }

    fun setCompetitive(v: Boolean) {
        _competitive.value = v
        prefs.edit().putBoolean("competitive", v).apply()
    }

    fun setSelectedApps(apps: Set<String>?) {
        val selection = apps?.let { selectedVpnPackages(it, context.packageName, includeOwn = false) }
        prefs.edit().putStringSet("selected_vpn_apps", selection).apply()
        _selectedApps.value = selection
    }

    /** Fastest resolvers from the last DNS test; DNS-only mode falls back to them on a timeout. */
    fun rememberDnsRanking(fastest: List<String>) {
        prefs.edit().putString("dns_fallbacks", fastest.take(3).joinToString(",")).apply()
    }

    private fun dnsFallbacks(primary: String): String =
        prefs.getString("dns_fallbacks", "").orEmpty().split(",").map { it.trim() }
            .filter { it.isNotEmpty() && it !in primary.split(",").map(String::trim) }
            .joinToString(",")

    /**
     * Sets (or clears, with null/blank) the DNS choice. A live tunnel is rebuilt right away —
     * the DNS servers are baked into the TUN device at establish time. With no tunnel, DNS-only
     * mode carries the change (the caller starts it once VPN consent is in hand).
     *
     * @return an error message when [ip] is not usable, null when it was accepted.
     */
    fun setPreferredDns(ip: String?): String? {
        val clean = ip?.trim().orEmpty()
        val value = clean.ifBlank { null }
        if (value != null) {
            val bad = value.split(",").map { it.trim() }.firstOrNull { !isIpLiteral(it) }
            if (bad != null) return tr("\"%s\" is not an IP address", bad)
        }
        _systemDns.value = _systemDns.value.copy(error = "")
        if (value == _preferredDns.value) return null
        _preferredDns.value = value
        EventLog.info(if (value == null) tr("Back to Android's default DNS") else tr("DNS selected · %s", value))
        val id = _activeTunnel.value?.id ?: lastTunnelId
        if (id != null && _state.value.isLive) {
            _status.value = "Applying DNS…"
            restartJob?.cancel()
            restartJob = scope.launch {
                delay(400)
                if (!userStopped) startConnection(id, keepPath = true)
            }
        } else if (value == null) {
            stopSystemDns()
        }
        return null
    }

    /** Applies [preferredDns] to every app while no tunnel is up. Needs VPN consent already given. */
    fun startSystemDns() {
        val dns = _preferredDns.value ?: return
        if (_state.value.isLive) return
        dnsJob?.cancel()
        runCatching {
            val intent = WhiteGameVpnService.dnsStartIntent(context, dns, dnsFallbacks(dns))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }.onFailure {
            _systemDns.value = _systemDns.value.copy(error = tr("Cannot start DNS mode: %s", tr(it.message ?: it.javaClass.simpleName)))
        }
    }

    fun stopSystemDns() {
        dnsJob?.cancel()
        if (_systemDns.value.dns == null && WhiteGameVpnService.dnsStatus.dns == null) return
        runCatching { context.startService(WhiteGameVpnService.dnsStopIntent(context)) }.onFailure {
            _systemDns.value = _systemDns.value.copy(error = tr("Could not restore Android's default DNS."))
        }
    }

    /** The app is closing: DNS goes back to Android's own. A live tunnel is left alone. */
    fun onAppClosed() {
        stopSystemDns()
        _preferredDns.value = null
    }

    /** Non-null when the user still has to approve the VPN. Hand it to an activity launcher. */
    fun prepareVpnIntent(): Intent? = VpnService.prepare(context)

    fun connect(tunnelId: String) {
        if (_state.value == TunnelState.DISCONNECTING) return
        restartJob?.cancel()
        reconnectAttempts = 0
        userStopped = false
        triedIds.clear()
        triedPaths.clear()
        startConnection(tunnelId)
    }

    private fun startConnection(tunnelId: String, keepPath: Boolean = false) {
        triedIds += tunnelId
        val tunnel = store.find(tunnelId)
        if (tunnel == null) {
            fail("That tunnel no longer exists")
            return
        }
        if (!tunnel.isXray && !GoBackend.isAvailable) {
            fail(tr("Tunnel engine unavailable: %s", GoBackend.loadError.ifBlank { tr("libwg-go.so missing for this ABI") }))
            return
        }
        // Catch a bad saved config before spinning up a service that can only fail.
        tunnel.problem()?.let {
            fail(tr("Config error: %s", tr(it)))
            return
        }

        dnsJob?.cancel()
        stopPingLoop()
        // Only one VPN runs at a time: hand over explicitly instead of letting Android revoke.
        if (tunnel.isXray) {
            if (WhiteGameVpnService.isRunning || _systemDns.value.dns != null) {
                runCatching { context.startService(WhiteGameVpnService.disconnectIntent(context)) }
            }
        } else if (XrayBridge.isRunning || usingXray) {
            // Establishing the replacement VPN also revokes Xray if the stop request fails.
            runCatching { XrayBridge.disconnect(context, user = false) }
        }
        usingXray = tunnel.isXray
        // Reconnects and DNS changes reuse the last path; a fresh attempt takes the untried or preferred one.
        val path = when {
            tunnel.isXray || relayOf(tunnelId) == null -> null
            keepPath && tunnelId == lastTunnelId && _activePath.value != null -> _activePath.value
            else -> untriedPath(tunnelId) ?: preferredPath(tunnelId)
        }
        if (path != null) triedPaths += "$tunnelId|$path"
        _activePath.value = path

        userStopped = false
        resetTrafficWindow()
        lastTunnelId = tunnelId
        _state.value = TunnelState.CONNECTING
        _tunnelDnsServers.value = emptyList()
        _status.value = tr("Starting %s…", tunnel.name)
        _error.value = ""

        try {
            val apps = selectedApps.value
            if (tunnel.isXray) {
                val dns = _preferredDns.value?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
                XrayBridge.connect(context, tunnel.id, tunnel.name, tunnel.parseXray(), dns,
                    fragment = _tlsFragment.value, selectedApps = apps)
            } else {
                val intent = WhiteGameVpnService.connectIntent(
                    context, tunnelId, _killSwitch.value, _preferredDns.value, _competitive.value,
                    endpoint = if (path == RelayPath.RELAY) relayOf(tunnelId) else null, selectedApps = apps
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        } catch (e: Exception) {
            fail(tr("Cannot start VPN service: %s", tr(e.message ?: e.javaClass.simpleName)))
            return
        }

        watchdog?.cancel()
        watchdog = scope.launch {
            delay(Failover.connectTimeoutMs(_competitive.value, tunnel.isXray))
            if (_state.value == TunnelState.CONNECTING || _state.value == TunnelState.RECONNECTING) {
                val why = (if (usingXray) XrayBridge.lastError else WhiteGameVpnService.lastError).ifBlank {
                    if (usingXray) "The server did not answer — check the link and your connection"
                    else "No handshake — check the server key, endpoint and your connection"
                }
                if (switchToNext(why)) return@launch
                EventLog.error(tr(why))
                _state.value = TunnelState.FAILED
                _error.value = why
                _status.value = why
                stopBackend()
            }
        }
    }

    private fun stopBackend() {
        if (usingXray) runCatching { XrayBridge.disconnect(context, user = false) }
        else runCatching { context.startService(WhiteGameVpnService.disconnectIntent(context)) }
    }

    fun disconnect() {
        val previous = _state.value
        if (previous == TunnelState.DISCONNECTING) return
        userStopped = true
        restartJob?.cancel()
        watchdog?.cancel()
        stopPingLoop()
        dnsJob?.cancel()
        _error.value = ""
        _status.value = "Disconnecting…"
        _state.value = TunnelState.DISCONNECTING
        val sent = runCatching {
            if (usingXray) XrayBridge.disconnect(context, user = true)
            else checkNotNull(context.startService(WhiteGameVpnService.disconnectIntent(context, user = true)))
        }.isSuccess
        watchdog = scope.launch {
            if (sent) delay(15_000)
            if (_state.value == TunnelState.DISCONNECTING) {
                _state.value = previous
                _status.value = "Could not confirm VPN stopped. Try again."
                _error.value = _status.value
            }
        }
    }

    private fun disconnected(reason: String, keepFailure: Boolean = false) {
        if (!keepFailure) {
            _state.value = TunnelState.DISCONNECTED
            _status.value = reason
            _error.value = ""
        }
        _activeTunnel.value = null
        _tunnelDnsServers.value = emptyList()
        _connectedSince.value = null
        _stats.value = TunnelStats()
    }

    fun toggle(tunnelId: String) {
        if (_state.value.isLive) disconnect() else connect(tunnelId)
    }

    private suspend fun reconnect() {
        val id = lastTunnelId ?: return
        if (userStopped || reconnectAttempts >= MAX_RECONNECTS) {
            if (reconnectAttempts >= MAX_RECONNECTS) {
                _state.value = TunnelState.FAILED
                _error.value = tr("Reconnect failed after %s tries", MAX_RECONNECTS)
                _status.value = _error.value
                stopBackend()
            }
            return
        }
        reconnectAttempts++
        _status.value = tr("Reconnecting (%s/%s)…", reconnectAttempts, MAX_RECONNECTS)
        // Back off: a handover that has not settled yet fails every attempt made too early.
        delay(600L * reconnectAttempts)
        if (!userStopped && _autoReconnect.value) startConnection(id, keepPath = true)
    }

    companion object {
        private const val MAX_RECONNECTS = 3
        private const val LATENCY_KEY = "latency:"
        private const val RELAY_KEY = "relay:"
        private const val PATH_MS_KEY = "pathms:"

        /** Live ping for the tunnel notification; read by the service in this process. */
        @Volatile
        var liveLine: String? = null
            private set

        /**
         * VpnService.Builder takes IP literals only, and resolving a hostname to check would
         * block the caller, so this is a pure syntax check.
         */
        fun isIpLiteral(v: String): Boolean {
            if (v.isBlank()) return false
            if (v.contains(':')) return v.matches(Regex("[0-9A-Fa-f:]{2,45}")) && !v.contains(":::")
            val parts = v.split('.')
            return parts.size == 4 && parts.all { p ->
                p.length in 1..3 && p.all { it.isDigit() } && (p.toIntOrNull() ?: -1) in 0..255
            }
        }
    }
}

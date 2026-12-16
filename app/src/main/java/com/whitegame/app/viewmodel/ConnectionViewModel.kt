package com.whitegame.app.viewmodel

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whitegame.app.connection.AwgConfig
import com.whitegame.app.connection.ConfigException
import com.whitegame.app.connection.Keys
import com.whitegame.app.connection.SavedTunnel
import com.whitegame.app.connection.PingStats
import com.whitegame.app.model.GameInfo
import com.whitegame.app.connection.PingTarget
import com.whitegame.app.connection.ShareInfo
import com.whitegame.app.connection.TunnelController
import com.whitegame.app.connection.TunnelKind
import com.whitegame.app.connection.TunnelStats
import com.whitegame.app.connection.TunnelStore
import com.whitegame.app.data.AssetLoader
import com.whitegame.app.data.SubscriptionScan
import com.whitegame.app.data.ConfigSubscription
import com.whitegame.app.data.DnsData
import com.whitegame.app.model.IspScanResult
import com.whitegame.app.model.RecommendedDns
import com.whitegame.app.model.SubNode
import com.whitegame.app.model.TunnelState
import com.whitegame.app.network.NetworkProber
import com.whitegame.app.network.PublicIp
import com.whitegame.app.network.UdpRouteProbe
import com.whitegame.app.network.UdpRouteRanking
import com.whitegame.app.network.UdpRouteResult
import com.whitegame.app.xray.XrayBridge
import com.whitegame.app.xray.XrayConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import com.whitegame.app.i18n.tr
import java.io.IOException
import java.net.InetSocketAddress

@HiltViewModel
class ConnectionViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val assetLoader: AssetLoader,
    private val tunnel: TunnelController,
    private val store: TunnelStore,
    private val subscription: ConfigSubscription
) : ViewModel() {

    // ---- tunnel state, mirrored from the controller ----
    var tunnels by mutableStateOf<List<SavedTunnel>>(emptyList())
        private set
    var selectedId by mutableStateOf<String?>(null)
        private set
    var state by mutableStateOf(TunnelState.DISCONNECTED)
        private set
    var statusLine by mutableStateOf("Not connected")
        private set
    var errorText by mutableStateOf("")
        private set
    var activeTunnel by mutableStateOf<SavedTunnel?>(null)
        private set
    var stats by mutableStateOf(TunnelStats())
        private set
    var latencyMs by mutableStateOf<Long?>(null)
        private set
    var probeHost by mutableStateOf<String?>(null)
        private set
    var observedExit by mutableStateOf<PublicIp.Exit?>(null)
        private set
    var connectedSince by mutableStateOf<Long?>(null)
        private set
    var killSwitch by mutableStateOf(false)
        private set
    var autoReconnect by mutableStateOf(true)
        private set
    var failover by mutableStateOf(true)
        private set
    var competitive by mutableStateOf(false)
        private set
    var tlsFragment by mutableStateOf(true)
        private set
    var pingTarget by mutableStateOf(PingTarget.DEFAULT)
        private set
    var share by mutableStateOf(false)
        private set
    var publicIp by mutableStateOf<String?>(null)
        private set
    var checkingIp by mutableStateOf(false)
        private set
    var shareInfo by mutableStateOf<ShareInfo?>(null)
        private set
    var pingStats by mutableStateOf<PingStats?>(null)
        private set
    var activePath by mutableStateOf<String?>(null)
        private set
    var pathMessage by mutableStateOf("")
        private set
    var testingPaths by mutableStateOf(false)
        private set

    data class UdpComparison(
        val profileId: String,
        val target: InetSocketAddress,
        val direct: UdpRouteProbe.Result,
        val tunneled: UdpRouteProbe.Result? = null
    )

    var udpComparison by mutableStateOf<UdpComparison?>(null)
        private set
    var testingUdpComparison by mutableStateOf(false)
        private set
    var udpComparisonError by mutableStateOf<String?>(null)
        private set
    internal var routeRanking by mutableStateOf<UdpRouteRanking?>(null)
        private set
    var rankingRoutes by mutableStateOf(false)
        private set
    var routeRankingError by mutableStateOf<String?>(null)
        private set
    private var routeRankingJob: Job? = null
    val canRankRoutes: Boolean get() = XrayBridge.isSupported

    // ---- editor / import ----
    var editorMessage by mutableStateOf("")
        private set
    var editorError by mutableStateOf("")
        private set

    // ---- scans ----
    var busyScan by mutableStateOf(false)
        private set
    var busySub by mutableStateOf(false)
        private set
    var isp by mutableStateOf<IspScanResult?>(null)
        private set
    var bestDns by mutableStateOf<List<RecommendedDns>>(emptyList())
        private set
    var subNodes by mutableStateOf<List<SubNode>>(emptyList())
        private set
    var subMessage by mutableStateOf("")
        private set
    var subUrl by mutableStateOf("")
        private set
    var preferredDns by mutableStateOf<String?>(null)
        private set
    var dnsMessage by mutableStateOf("")
        private set
    var systemDns by mutableStateOf(tunnel.systemDns.value)
        private set
    var tunnelDnsServers by mutableStateOf<List<String>>(emptyList())
        private set

    val engineVersion: String get() = tunnel.engineVersion
    val engineAvailable: Boolean get() = tunnel.engineAvailable

    val isConnected: Boolean get() = state == TunnelState.CONNECTED
    val isBusy: Boolean get() = state.isBusy
    val selected: SavedTunnel? get() = tunnels.firstOrNull { it.id == selectedId }

    fun isDnsInUse(ip: String): Boolean = systemDns.responding == ip ||
        (isConnected && preferredDns == ip && ip in tunnelDnsServers)

    /** Xray tunnels run on their own core, so a missing WireGuard engine does not block them. */
    val canConnectSelected: Boolean
        get() = selected?.let { it.isXray || tunnel.engineAvailable } == true

    init {
        viewModelScope.launch { store.tunnels.collectLatest { tunnels = it } }
        viewModelScope.launch { store.selectedId.collectLatest { selectedId = it } }
        viewModelScope.launch {
            tunnel.state.collectLatest {
                state = it
                if (it.isLive && rankingRoutes) {
                    routeRankingError = "The route changed during the test. Try again."
                    cancelRouteRanking()
                }
            }
        }
        viewModelScope.launch { tunnel.status.collectLatest { statusLine = it } }
        viewModelScope.launch { tunnel.error.collectLatest { errorText = it } }
        viewModelScope.launch { tunnel.activeTunnel.collectLatest { activeTunnel = it } }
        viewModelScope.launch { tunnel.stats.collectLatest { stats = it } }
        viewModelScope.launch { tunnel.latencyMs.collectLatest { latencyMs = it } }
        viewModelScope.launch { tunnel.probeHost.collectLatest { probeHost = it } }
        viewModelScope.launch { tunnel.observedExit.collectLatest { observedExit = it } }
        viewModelScope.launch { tunnel.connectedSince.collectLatest { connectedSince = it } }
        viewModelScope.launch { tunnel.killSwitch.collectLatest { killSwitch = it } }
        viewModelScope.launch { tunnel.autoReconnect.collectLatest { autoReconnect = it } }
        viewModelScope.launch { tunnel.failover.collectLatest { failover = it } }
        viewModelScope.launch { tunnel.competitive.collectLatest { competitive = it } }
        viewModelScope.launch { tunnel.tlsFragment.collectLatest { tlsFragment = it } }
        viewModelScope.launch { tunnel.pingTarget.collectLatest { pingTarget = it } }
        viewModelScope.launch { tunnel.share.collectLatest { share = it } }
        viewModelScope.launch { tunnel.shareInfo.collectLatest { shareInfo = it } }
        viewModelScope.launch { tunnel.pingStats.collectLatest { pingStats = it } }
        viewModelScope.launch { tunnel.activePath.collectLatest { activePath = it } }
        viewModelScope.launch { tunnel.preferredDns.collectLatest { preferredDns = it } }
        viewModelScope.launch { tunnel.tunnelDnsServers.collectLatest { tunnelDnsServers = it } }
        viewModelScope.launch {
            tunnel.systemDns.collectLatest {
                val wasActive = systemDns.dns != null
                systemDns = it
                dnsMessage = when {
                    it.error.isNotBlank() -> it.error
                    it.responding != null -> tr("Last DNS reply from %s", it.responding)
                    it.dns != null -> "Waiting for a DNS reply"
                    wasActive && !state.isLive -> "Back to Android's default DNS"
                    else -> dnsMessage
                }
            }
        }
        subUrl = subscription.url
    }

    // ---------- tunnel actions ----------

    fun select(id: String) = store.select(id)

    fun measureUdpComparison(target: InetSocketAddress) {
        val currentState = tunnel.state.value
        val throughTunnel = currentState == TunnelState.CONNECTED
        if (testingUdpComparison || rankingRoutes || (currentState.isLive && !throughTunnel)) return
        val profile = (if (throughTunnel) tunnel.activeTunnel.value else store.find(store.selectedId.value))
            ?.takeIf { it.kind == TunnelKind.WIREGUARD || it.isXray } ?: return
        val throughXray = throughTunnel && profile.isXray
        val baseline = udpComparison?.takeIf { it.profileId == profile.id && it.target == target }
        if (throughTunnel && baseline == null) return
        udpComparison = if (throughTunnel) baseline?.copy(tunneled = null) else null
        udpComparisonError = null
        testingUdpComparison = true
        viewModelScope.launch {
            try {
                val session = tunnel.connectedSince.value
                val result = if (throughXray) {
                    XrayBridge.measureUdp(target) ?: run {
                        udpComparisonError = "The Xray UDP probe is unavailable. Reconnect and try again."
                        return@launch
                    }
                } else {
                    val network = udpTestNetwork(target, throughTunnel)
                    if (network == null) {
                        udpComparisonError = if (throughTunnel) "The active tunnel cannot carry this UDP test."
                            else "A direct network is required. Disconnect any VPN and try again."
                        return@launch
                    }
                    val measurement = UdpRouteProbe.measure(target, bindSocket = { network.bindSocket(it) })
                    if (udpTestNetwork(target, throughTunnel) != network) {
                        udpComparisonError = "The route changed during the test. Try again."
                        return@launch
                    }
                    measurement
                }
                if (tunnel.connectedSince.value != session || tunnel.state.value != currentState ||
                    (throughTunnel && tunnel.activeTunnel.value?.id != profile.id)
                ) {
                    udpComparisonError = "The route changed during the test. Try again."
                    return@launch
                }
                // shortcut: ask the user to keep the access network unchanged, until we can verify it across VPN startup.
                udpComparison = if (throughTunnel) baseline?.copy(tunneled = result)
                    else UdpComparison(profile.id, target, direct = result)
            } catch (_: IOException) {
                udpComparisonError = "Could not start the UDP test."
            } catch (_: SecurityException) {
                udpComparisonError = "Could not start the UDP test."
            } finally {
                testingUdpComparison = false
            }
        }
    }

    private fun udpTestNetwork(target: InetSocketAddress, throughTunnel: Boolean): Network? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = manager.activeNetwork ?: return null
        val capabilities = manager.getNetworkCapabilities(network) ?: return null
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != throughTunnel) return null
        return network.takeIf { manager.getLinkProperties(it)?.routes?.any { route ->
            route.matches(target.address)
        } == true }
    }

    fun rankUdpRoutes(target: InetSocketAddress, profileIds: List<String>) {
        if (!canRankRoutes || rankingRoutes || testingUdpComparison || tunnel.state.value.isLive ||
            pendingConnectId != null || pendingSystemDns || profileIds.size !in 1..2
        ) return
        val profiles = profileIds.distinct().mapNotNull { store.find(it) }
        if (profiles.size != profileIds.size || profiles.any { it.kind != TunnelKind.WIREGUARD && !it.isXray }) return
        rankingRoutes = true
        routeRanking = null
        routeRankingError = null
        routeRankingJob = viewModelScope.launch {
            try {
                val network = udpTestNetwork(target, throughTunnel = false)
                if (network == null) {
                    routeRankingError = "A direct network is required. Disconnect any VPN and try again."
                    return@launch
                }
                fun sameNetwork() = !tunnel.state.value.isLive && udpTestNetwork(target, throughTunnel = false) == network
                val direct = List(UdpRouteRanking.ROUNDS) {
                    UdpRouteProbe.measure(target, bindSocket = { network.bindSocket(it) })
                }
                val routes = mutableListOf(UdpRouteResult("Direct route", direct))
                val fragment = tunnel.tlsFragment.value
                for (profile in profiles) {
                    if (!sameNetwork()) break
                    val rounds = try {
                        val outbound = if (profile.isXray) profile.parseXray() else tunnel.wireGuardUdpProbe(profile)
                        XrayBridge.compareUdp(context, outbound, target, fragment)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                    routes += UdpRouteResult(profile.name, rounds)
                }
                if (routes.size != profiles.size + 1 || !sameNetwork()) {
                    routeRankingError = "The route changed during the test. Try again."
                } else {
                    routeRanking = UdpRouteRanking(target, routes)
                }
            } catch (_: IOException) {
                routeRankingError = "Could not start the UDP test."
            } catch (_: SecurityException) {
                routeRankingError = "Could not start the UDP test."
            } finally {
                rankingRoutes = false
            }
        }
    }

    fun cancelRouteRanking() {
        routeRankingJob?.cancel()
    }

    fun updateKillSwitch(v: Boolean) = tunnel.setKillSwitch(v)
    fun updateAutoReconnect(v: Boolean) = tunnel.setAutoReconnect(v)
    fun updateFailover(v: Boolean) = tunnel.setFailover(v)
    fun updateCompetitive(v: Boolean) = tunnel.setCompetitive(v)
    val selectedApps = tunnel.selectedApps
    fun updateSelectedApps(apps: Set<String>?) = tunnel.setSelectedApps(apps)
    fun updateTlsFragment(v: Boolean) = tunnel.setTlsFragment(v)

    fun trackGame(game: GameInfo) = tunnel.setPingTarget(PingTarget(game.name, game.hosts))
    fun resetPingTarget() = tunnel.setPingTarget(null)
    fun updateShare(v: Boolean) = tunnel.setShare(v)

    fun checkPublicIp() {
        if (checkingIp) return
        checkingIp = true
        viewModelScope.launch {
            try {
                publicIp = withContext(Dispatchers.IO) { PublicIp.lookup() }
            } catch (e: Exception) {
                dnsMessage = tr("Could not check your public IP: %s", tr(e.message ?: e.javaClass.simpleName))
            } finally {
                checkingIp = false
            }
        }
    }

    fun relayOf(id: String): String = tunnel.relayOf(id).orEmpty()
    fun pathMs(id: String, path: String): Long? = tunnel.pathMs(id, path)

    /** Saves the relay; returns an error message for the field, or null when saved. */
    fun saveRelay(id: String, address: String): String? = try {
        tunnel.setRelay(id, address)
        pathMessage = ""
        null
    } catch (e: Exception) {
        tr(e.message ?: "Invalid relay")
    }

    fun testPaths(id: String) {
        if (testingPaths) return
        testingPaths = true
        pathMessage = tr("Testing direct and relay paths…")
        viewModelScope.launch {
            pathMessage = try {
                val (direct, relay) = tunnel.testPaths(id)
                fun shown(r: Result<Long>) = r.getOrNull()?.let { tr("%s ms", it) } ?: tr("no answer")
                tr("Direct %s · relay %s", shown(direct), shown(relay))
            } catch (e: Exception) {
                tr(e.message ?: "Path test failed")
            } finally {
                testingPaths = false
            }
        }
    }

    /**
     * Connect the selected tunnel, asking for VPN consent first if needed.
     * [launcher] receives the system consent dialog; [onVpnPermissionResult] resumes afterwards.
     */
    fun connect(launcher: ActivityResultLauncher<Intent>?) {
        val id = selectedId
        if (id == null) {
            errorText = "Add a tunnel first"
            return
        }
        connectId(id, launcher)
    }

    private fun connectId(id: String, launcher: ActivityResultLauncher<Intent>?) {
        pendingSystemDns = false
        val prepare = tunnel.prepareVpnIntent()
        if (prepare != null) {
            pendingConnectId = id
            if (launcher == null) {
                errorText = "VPN permission required"
                return
            }
            launcher.launch(prepare)
            return
        }
        tunnel.connect(id)
    }

    private var pendingConnectId: String? = null
    private var pendingSystemDns = false

    fun onVpnPermissionResult(resultCode: Int) {
        val id = pendingConnectId
        val dns = pendingSystemDns
        pendingConnectId = null
        pendingSystemDns = false
        if (resultCode != Activity.RESULT_OK) {
            if (dns) dnsMessage = "DNS not applied — Android needs the VPN permission to change DNS for every app"
            else errorText = "VPN permission denied"
            return
        }
        if (id != null) tunnel.connect(id)
        if (dns) tunnel.startSystemDns()
    }

    fun disconnect() {
        pendingConnectId = null
        pendingSystemDns = false
        tunnel.disconnect()
    }

    fun toggle(launcher: ActivityResultLauncher<Intent>?) {
        if (state.isLive) disconnect() else connect(launcher)
    }

    fun connectTo(id: String, launcher: ActivityResultLauncher<Intent>?) {
        if (state == TunnelState.DISCONNECTING) return
        store.select(id)
        connectId(id, launcher)
    }

    // ---------- editor ----------

    fun templateFor(kind: TunnelKind): String = TunnelStore.template(kind)

    fun newPrivateKey(): String = Keys.generatePrivateKey()

    /** Derives the public key for a pasted private key, for the "send this to your server" line. */
    fun publicKeyFor(privateKey: String): String? =
        runCatching { Keys.publicKeyOf(privateKey) }.getOrNull()

    /** Validates without saving, so the editor can show problems as the user types. */
    fun validate(confText: String): String? = try {
        if (XrayConfig.looksLikeXray(confText)) XrayConfig.parse(confText) else AwgConfig.parse(confText)
        null
    } catch (e: ConfigException) {
        e.message ?: "Invalid config"
    } catch (e: Exception) {
        e.message ?: "Invalid config"
    }

    fun saveTunnel(name: String, confText: String, id: String? = null): Boolean {
        return try {
            val saved = store.save(name, confText, id)
            editorError = ""
            editorMessage = tr("Saved %s · %s", saved.name, saved.kind.label)
            true
        } catch (e: Exception) {
            editorError = e.message ?: "Could not save this config"
            editorMessage = ""
            false
        }
    }

    fun importText(text: String, nameHint: String = ""): Boolean {
        return try {
            val saved = store.importMany(text, nameHint)
            editorError = ""
            editorMessage = if (saved.size == 1) tr("Imported 1 tunnel") else tr("Imported %s tunnels", saved.size)
            true
        } catch (e: Exception) {
            editorError = e.message ?: "Could not read that config"
            editorMessage = ""
            false
        }
    }

    fun deleteTunnel(id: String) {
        if (activeTunnel?.id == id) tunnel.disconnect()
        store.delete(id)
        editorMessage = "Tunnel deleted"
    }

    fun renameTunnel(id: String, name: String) = store.rename(id, name)

    fun clearEditorMessages() {
        editorMessage = ""
        editorError = ""
    }

    fun parsed(t: SavedTunnel): AwgConfig? = if (t.isXray) null else runCatching { t.parse() }.getOrNull()

    fun parsedXray(t: SavedTunnel): XrayConfig.Parsed? = if (!t.isXray) null else runCatching { t.parseXray() }.getOrNull()

    /**
     * Whether a saved tunnel still reads back. [parsed] returns null for every Xray tunnel by
     * design -- an Xray link has no AwgConfig -- so the row cannot use it to judge validity
     * without calling all of them broken.
     */
    fun isValid(t: SavedTunnel): Boolean =
        if (t.isXray) parsedXray(t) != null else parsed(t) != null

    /** Keys the AmneziaWG engine will not use, so the editor can say so instead of dropping them silently. */
    fun ignoredKeys(confText: String): List<String> =
        if (XrayConfig.looksLikeXray(confText)) emptyList()
        else runCatching { AwgConfig.parse(confText).ignoredKeys }.getOrDefault(emptyList())

    // ---------- scans ----------

    /** The list is whatever the user points at — nothing is fetched from a built-in link. */
    fun updateSubUrl(value: String) {
        if (subUrl.trim() != value.trim()) {
            subNodes = emptyList()
            subMessage = ""
        }
        subUrl = value
        subscription.url = value
    }

    fun refreshSubscription() {
        if (busySub || busyScan) return
        val requestedUrl = subUrl
        busySub = true
        subMessage = "Loading configs…"
        viewModelScope.launch {
            try {
                val nodes = withContext(Dispatchers.IO) { subscription.fetch(requestedUrl) }
                if (subUrl != requestedUrl) {
                    subMessage = "URL changed - load the new list"
                    return@launch
                }
                subNodes = nodes
                val usable = nodes.count { it.conf.isNotBlank() }
                subMessage = (if (nodes.size == 1) tr("Loaded 1 server") else tr("Loaded %s servers", nodes.size)) +
                    if (usable > 0) tr(" · %s can be added as tunnels", usable)
                    else tr(" · ping only: this list carries no keys")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                subMessage = tr("Subscription error: %s", tr(e.message ?: "failed"))
            } finally {
                busySub = false
            }
        }
    }

    /** Saves one subscription server as a real tunnel and selects it, ready to connect. */
    /**
     * Real round trip through the node's own proxy.
     *
     * A bare TCP connect only proves that something on the path completed a handshake:
     * transparent proxies and DPI middleboxes answer one in a few milliseconds for a server
     * on another continent, which is why every node used to rank at 3-8ms. Fetching a real
     * 204 through the outbound cannot be answered by anything but the server itself.
     */
    private suspend fun measureThroughProxy(n: SubNode): SubNode {
        val parsed = runCatching { XrayConfig.parse(n.conf) }.getOrNull()
            ?: return n.copy(pingMs = null, lossPct = 100, score = 0, status = "Bad config")
        // The native call owns its timeout. Cancelling the caller after nine seconds
        // does not stop the Go worker; it queues every later probe behind a still-running
        // one and makes healthy nodes appear dead.
        val result = XrayBridge.delay(context, parsed)
        return SubscriptionScan.proxyResult(n, result.getOrNull(), result.exceptionOrNull()?.message)
    }

    private suspend fun measureThroughWireGuard(n: SubNode): SubNode {
        val parsed = runCatching { SubscriptionScan.wireGuardParsed(n) }.getOrElse {
            return n.copy(pingMs = null, lossPct = null, score = 0, status = it.message ?: "Connect to test UDP tunnel")
        }
        val result = XrayBridge.delay(context, parsed)
        return SubscriptionScan.proxyResult(n, result.getOrNull(), result.exceptionOrNull()?.message, "WireGuard HTTPS")
    }

    fun importNode(node: SubNode) {
        if (node.conf.isBlank()) {
            subMessage = "That entry has no key material — it can only be pinged"
            return
        }
        try {
            val saved = store.save(node.name.take(40), node.conf)
            store.select(saved.id)
            subMessage = tr("Added %s · selected, hit Connect", saved.name)
        } catch (e: Exception) {
            subMessage = tr("Could not add: %s", tr(e.message ?: "invalid config"))
        }
    }

    fun importAllNodes() {
        val usable = subNodes.filter { it.conf.isNotBlank() }
        if (usable.isEmpty()) {
            subMessage = "Nothing to add — this list carries no keys"
            return
        }
        var added = 0
        usable.forEach { n ->
            runCatching { store.save(n.name.take(40), n.conf) }.onSuccess { added++ }
        }
        subMessage = tr("Added %s of %s servers", added, usable.size)
    }

    fun scanSubscriptionNodes() {
        if (busyScan || busySub) return
        if (state.isLive && activeTunnel?.isXray != true) {
            subMessage = "Disconnect the active WireGuard tunnel before ranking endpoints"
            return
        }
        if (subNodes.isEmpty()) {
            subMessage = "Load the subscription first"
            return
        }
        val nodes = subNodes.toList()
        val requestedUrl = subUrl
        busyScan = true
        subMessage = tr("Scanning %s nodes…", subNodes.size)
        viewModelScope.launch {
            try {
                val scanned = withContext(Dispatchers.IO) {
                    val gate = kotlinx.coroutines.sync.Semaphore(4)
                    // The test core handles one request at a time, so proxy measurements
                    // queue rather than run four deep.
                    val proxyGate = kotlinx.coroutines.sync.Semaphore(1)
                    var completed = 0
                    nodes.map { n ->
                        async {
                            val measured = when (SubscriptionScan.probeFor(n)) {
                                SubscriptionScan.Probe.PROXY -> proxyGate.withPermit { measureThroughProxy(n) }
                                SubscriptionScan.Probe.WIREGUARD -> proxyGate.withPermit { measureThroughWireGuard(n) }
                                SubscriptionScan.Probe.TUNNEL -> n.copy(
                                    pingMs = null, lossPct = null, score = 0,
                                    status = SubscriptionScan.tunnelStatus(n)
                                )
                                SubscriptionScan.Probe.TCP -> gate.withPermit {
                                    val r = NetworkProber.probeTcp(n.host, n.port, 3, 2500)
                                    n.copy(
                                        pingMs = r.avgMs,
                                        lossPct = r.lossPct,
                                        score = DnsData.scoreDns(r.avgMs, r.lossPct, r.jitterMs).first,
                                        status = if (r.avgMs != null) "TCP only" else "No TCP response"
                                    )
                                }
                            }
                            withContext(Dispatchers.Main) {
                                completed++
                                if (subUrl == requestedUrl) {
                                    subNodes = subNodes.map { if (it.id == measured.id) measured else it }
                                    subMessage = tr("Scanned %s of %s nodes", completed, nodes.size)
                                }
                            }
                            measured
                        }
                    }.awaitAll()
                }
                if (subUrl != requestedUrl) {
                    subMessage = "URL changed - load the new list"
                    return@launch
                }
                if (state.isLive && activeTunnel?.isXray != true) {
                    subNodes = nodes.map { it.copy(pingMs = null, lossPct = null, score = 0, status = "Route changed - scan again") }
                    subMessage = "Tunnel started during ranking. Disconnect it and scan again."
                    return@launch
                }
                subNodes = SubscriptionScan.rank(scanned)
                val best = subNodes.firstOrNull { it.pingMs != null }
                val skipped = subNodes.count { SubscriptionScan.probeFor(it) == SubscriptionScan.Probe.TUNNEL }
                subMessage = (if (best != null)
                    tr("Best: %s / %sms (%s)", best.name.take(24), best.pingMs, tr(best.status))
                else tr("No measured nodes responded")) +
                    if (skipped > 0) tr(" / %s UDP tunnel(s): connect to test", skipped) else ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                subMessage = tr("Scan failed: %s", tr(e.message ?: "error"))
            } finally {
                busyScan = false
            }
        }
    }

    fun scanIspAndDns() {
        if (busyScan) return
        busyScan = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val (samples, loss) = NetworkProber.livePingSuite(8)
                    val avg = if (samples.isNotEmpty()) samples.sum() / samples.size else null
                    IspScanResult(
                        networkType = "Active",
                        ispHint = "App network path (Xray excludes app probes)",
                        livePingMs = samples.lastOrNull(),
                        avgPingMs = avg,
                        minPingMs = samples.minOrNull(),
                        maxPingMs = samples.maxOrNull(),
                        lossPct = loss,
                        quality = when {
                            avg == null -> "Unknown"
                            avg < 50 -> "Excellent"
                            avg < 90 -> "Good"
                            avg < 140 -> "Fair"
                            else -> "Poor"
                        },
                        advice = when {
                            avg == null -> "No probe answered. Check connectivity, then compare another network or tunnel."
                            loss > 5 -> "Some connection attempts failed. Compare Wi-Fi and mobile data before changing DNS."
                            samples.maxOrNull()!! - samples.minOrNull()!! > 50 -> "Latency varies. Pause background transfers and compare a stronger Wi-Fi signal."
                            avg > 140 -> "High round-trip time. Compare a closer game region or a saved tunnel in Games."
                            else -> "Connection looks steady. Use Games to compare routes to your specific game."
                        },
                        samples = samples
                    )
                }
                val dns = withContext(Dispatchers.IO) {
                    val gate = kotlinx.coroutines.sync.Semaphore(4)
                    DnsData.scanCandidates(assetLoader.loadDns()).map { d -> async { gate.withPermit {
                        val (avg, loss, jitter) = NetworkProber.probeDns(d.ip, 3)
                        if (avg == null) return@withPermit null
                        val (score, _) = DnsData.scoreDns(avg, loss, jitter)
                        RecommendedDns(d.ip, d.provider, avg, jitter, loss, score, d.notes)
                    } } }.awaitAll().filterNotNull().sortedByDescending { it.score }.take(8)
                }
                isp = result
                bestDns = dns
            } catch (e: Exception) {
                errorText = e.message ?: "Scan failed"
            } finally {
                busyScan = false
            }
        }
    }

    /**
     * Applies a DNS server. With a tunnel up it goes into the tunnel; otherwise DNS-only mode
     * applies it to every app until the app is closed. Blank goes back to Android's own DNS.
     * [launcher] shows the one-time VPN consent DNS-only mode needs.
     */
    fun usePreferredDns(ip: String?, launcher: ActivityResultLauncher<Intent>?) {
        pendingSystemDns = false
        pendingConnectId = null
        val error = tunnel.setPreferredDns(ip)
        if (error != null) {
            dnsMessage = error
            return
        }
        if (ip.isNullOrBlank()) {
            dnsMessage = if (state.isLive) "" else "Back to Android's default DNS"
            return
        }
        if (state.isLive) {
            dnsMessage = ""
            return
        }
        val consent = tunnel.prepareVpnIntent()
        if (consent != null) {
            if (launcher == null) {
                dnsMessage = "VPN permission required to change DNS"
                return
            }
            pendingSystemDns = true
            launcher.launch(consent)
            return
        }
        dnsMessage = tr("Applying %s to every app…", ip.trim())
        tunnel.startSystemDns()
    }

    fun toggleDns(ip: String, launcher: ActivityResultLauncher<Intent>?) =
        usePreferredDns(if (isDnsInUse(ip)) null else ip, launcher)

    fun onAppClosed() = tunnel.onAppClosed()
}

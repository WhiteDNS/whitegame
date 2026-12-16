package com.whitegame.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import com.whitegame.app.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.whitegame.app.connection.RelayPath
import com.whitegame.app.connection.SavedTunnel
import com.whitegame.app.connection.TunnelKind
import com.whitegame.app.connection.WhiteGameVpnService
import com.whitegame.app.model.TunnelState
import com.whitegame.app.network.UdpRouteProbe
import com.whitegame.app.ui.components.DataRow
import com.whitegame.app.ui.components.EmptyState
import com.whitegame.app.ui.components.Field
import com.whitegame.app.ui.components.Hairline
import com.whitegame.app.ui.components.Instrument
import com.whitegame.app.ui.components.LatencyTrace
import com.whitegame.app.ui.components.Legend
import com.whitegame.app.ui.components.Notice
import com.whitegame.app.ui.components.PrimaryButton
import com.whitegame.app.ui.components.Quality
import com.whitegame.app.ui.components.RowGroup
import com.whitegame.app.ui.components.SecondaryButton
import com.whitegame.app.ui.components.SectionHeader
import com.whitegame.app.ui.components.StatusPill
import com.whitegame.app.ui.components.ToggleRow
import com.whitegame.app.ui.components.TraceMode
import com.whitegame.app.ui.components.VSpace
import com.whitegame.app.ui.components.rememberTraceHistory
import com.whitegame.app.ui.theme.Accent
import com.whitegame.app.ui.theme.AccentSoft
import com.whitegame.app.ui.theme.Inset
import com.whitegame.app.ui.theme.Line
import com.whitegame.app.ui.theme.LocalAnimationsEnabled
import com.whitegame.app.ui.theme.Shapes
import com.whitegame.app.ui.theme.Space
import com.whitegame.app.ui.theme.Trace
import com.whitegame.app.ui.theme.Trace2
import com.whitegame.app.ui.theme.Trace3
import com.whitegame.app.ui.theme.Type
import com.whitegame.app.viewmodel.ConnectionViewModel
import kotlinx.coroutines.delay
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.tr
import java.util.Locale
import java.net.InetSocketAddress

@Composable
fun ConnectScreen(
    onOpenTunnels: () -> Unit = {},
    vm: ConnectionViewModel = hiltViewModel()
) {
    val history = rememberTraceHistory()
    val vpnLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result -> vm.onVpnPermissionResult(result.resultCode) }

    val connected = vm.isConnected
    var pickerOpen by remember { mutableStateOf(false) }

    // Feed the trace at a steady rate so its horizontal axis stays a real time axis.
    LaunchedEffect(connected) {
        if (!connected) {
            history.clear()
            return@LaunchedEffect
        }
        while (true) {
            history.push(vm.latencyMs)
            delay(2000)
        }
    }

    // Uptime has to tick on its own; nothing else changes once a tunnel settles.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(vm.connectedSince) {
        while (vm.connectedSince != null) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.edge)
    ) {
        VSpace(Space.sm)
        ScreenHeader(
            title = "White²",
            subtitle = "WireGuard | AmneziaWG | Xray",
            trailing = { EngineBadge(vm.engineAvailable, vm.engineVersion) }
        )
        VSpace(Space.lg)

        StateInstrument(vm, history, now)
        VSpace(Space.md)

        if (vm.tunnels.isEmpty() && !vm.state.isLive) {
            RowGroup {
                EmptyState(
                    legend = "No tunnels yet",
                    message = "Add a WireGuard, AmneziaWG or Xray config to connect. You can paste one, or import a .conf file.",
                    action = {
                        PrimaryButton(
                            "Add a tunnel",
                            onClick = onOpenTunnels,
                            icon = Icons.Outlined.Add,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.lg)
                        )
                    }
                )
            }
        } else {
            ConnectControl(vm, vpnLauncher = { vm.toggle(vpnLauncher) })
            if (connected && vm.errorText.isNotBlank()) Notice(vm.errorText, emphasis = true)
            VSpace(Space.md)
            TunnelSelector(
                selected = vm.selected,
                count = vm.tunnels.size,
                onClick = { if (!vm.rankingRoutes) pickerOpen = !pickerOpen }
            )
            AnimatedVisibility(
                visible = pickerOpen,
                enter = fadeIn(tween(140)) + expandVertically(tween(180)),
                exit = fadeOut(tween(100)) + shrinkVertically(tween(140))
            ) {
                Column {
                    VSpace(Space.sm)
                    RowGroup {
                        vm.tunnels.forEachIndexed { i, t ->
                            if (i > 0) Hairline()
                            TunnelPickRow(
                                tunnel = t,
                                selected = t.id == vm.selectedId,
                                onClick = {
                                    vm.select(t.id)
                                    pickerOpen = false
                                }
                            )
                        }
                    }
                }
            }
        }

        if (!vm.engineAvailable && vm.selected?.isXray != true) {
            VSpace(Space.md)
            Notice(
                tr(
                    "The tunnel engine did not load on this device (%s), so connecting is unavailable. Reinstalling the app usually restores it.",
                    android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: tr("unknown ABI")
                ),
                emphasis = true
            )
        }

        UdpRouteComparison(vm)
        VSpace(Space.xl)
        SectionHeader("Network optimizer", "Measure first, then choose a route")
        VSpace(Space.sm)
        SecondaryButton(if (vm.busyScan) "Measuring network..." else "Analyze network", onClick = { vm.scanIspAndDns() },
            loading = vm.busyScan, enabled = !vm.busyScan, modifier = Modifier.fillMaxWidth())
        vm.isp?.let { report ->
            VSpace(Space.sm)
            RowGroup {
                DataRow("Average connection", (report.avgPingMs?.toString() ?: "?") + " ms")
                DataRow("Failed attempts", "${report.lossPct}%")
                Column(Modifier.padding(Space.md)) { Notice(report.advice) }
            }
        }
        vm.bestDns.firstOrNull()?.let { dns ->
            VSpace(Space.sm)
            SecondaryButton(tr("Apply recommended DNS | %s", dns.ip),
                onClick = { vm.usePreferredDns(dns.ip, vpnLauncher) }, modifier = Modifier.fillMaxWidth())
        }
        if (vm.dnsMessage.isNotBlank()) Notice(vm.dnsMessage)
        VSpace(Space.xl)
        SectionHeader("Session", if (connected) "Live counters from the tunnel engine" else "Starts when a tunnel comes up")
        VSpace(Space.sm)
        SessionRows(vm)

        VSpace(LocalNavClearance.current)
    }
}

@Composable
private fun UdpRouteComparison(vm: ConnectionViewModel) {
    var input by rememberSaveable { mutableStateOf("") }
    val profile = if (vm.state.isLive) vm.activeTunnel ?: vm.selected else vm.selected
    if (profile == null || (profile.kind != TunnelKind.WIREGUARD && !profile.isXray)) return
    val target = remember(input) {
        UdpRouteProbe.endpoint(input)?.takeUnless { it.address.isLoopbackAddress || it.address.isLinkLocalAddress }
    }
    val comparison = vm.udpComparison?.takeIf { it.profileId == profile.id && it.target == target }
    val busy = vm.testingUdpComparison || vm.rankingRoutes
    val connected = vm.isConnected

    VSpace(Space.xl)
    RowGroup {
        Column(Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            SectionHeader(
                if (profile.isXray) "Compare Xray routes" else "Compare WireGuard routes",
                "Test the same STUN destination before and after connecting. Keep the same Wi-Fi or mobile connection."
            )
            Field("STUN IP and port", input, { input = it }, placeholder = "192.0.2.1:3478", mono = true, enabled = !busy)
            Text("Use a STUN server you trust. The server can see the IP used by this route.", style = Type.small, color = Trace3)
            SecondaryButton(
                if (connected) "Measure tunnel route" else "Measure direct route",
                onClick = { target?.let(vm::measureUdpComparison) },
                enabled = !busy && target != null && (if (connected) comparison != null else !vm.state.isLive),
                loading = vm.testingUdpComparison,
                modifier = Modifier.fillMaxWidth()
            )
            if (!busy && connected && comparison == null) {
                Notice("Disconnect and measure the direct route first.")
            } else if (!busy && !vm.state.isLive && comparison != null && comparison.tunneled == null) {
                Notice(if (profile.isXray) "Connect this Xray profile, then measure the tunnel route."
                    else "Connect this WireGuard profile, then measure the tunnel route.")
            }
            vm.udpComparisonError?.let { Notice(it, emphasis = true) }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                UdpComparisonColumn("Direct route", comparison?.direct, Modifier.weight(1f))
                UdpComparisonColumn("Tunnel route", comparison?.tunneled, Modifier.weight(1f))
            }
            Text("UDP measurements to the test destination. In-game ping may differ.", style = Type.small, color = Trace3)
            if (vm.canRankRoutes) UdpRouteRankingControls(vm, target)
        }
    }
}

@Composable
private fun UdpRouteRankingControls(vm: ConnectionViewModel, target: InetSocketAddress?) {
    var picks by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val profiles = vm.tunnels.filter { it.kind == TunnelKind.WIREGUARD || it.isXray }
    val chosen = profiles.filter { it.id in picks }
    val idle = !vm.state.isLive && !vm.testingUdpComparison && !vm.rankingRoutes

    Hairline(inset = 0.dp)
    SectionHeader("Compare saved routes", "Two UDP rounds per route. Disconnect before starting.")
    Text("The comparison tests profiles temporarily and leaves your VPN disconnected.", color = Trace3, style = Type.small)
    SecondaryButton("Choose up to two profiles", { choosing = true }, enabled = idle, modifier = Modifier.fillMaxWidth())
    if (chosen.isNotEmpty()) Text(chosen.joinToString(" · ") { it.name }, color = Trace2, style = Type.small)
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Choose up to two profiles") },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(profiles, key = { it.id }) { profile ->
                        val checked = chosen.any { it.id == profile.id }
                        ToggleRow(profile.name, profile.kind.label, checked, {
                            picks = ArrayList(if (checked) chosen.map { it.id } - profile.id
                                else chosen.map { it.id } + profile.id)
                        }, enabled = checked || chosen.size < 2)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("Done") } }
        )
    }
    if (vm.rankingRoutes) {
        Text("Measuring routes…", color = Trace2, style = Type.small)
        SecondaryButton("Cancel comparison", vm::cancelRouteRanking, modifier = Modifier.fillMaxWidth())
    } else {
        SecondaryButton("Compare routes", {
            target?.let { vm.rankUdpRoutes(it, chosen.map { profile -> profile.id }) }
        }, enabled = idle && target != null && chosen.isNotEmpty(), modifier = Modifier.fillMaxWidth())
    }
    vm.routeRankingError?.let { Notice(it, emphasis = true) }
    vm.routeRanking?.takeIf { it.target == target }?.let { ranking ->
        val recommended = ranking.recommended
        if (recommended == null) Notice("No route had enough UDP replies to recommend.")
        else {
            Row(
                Modifier.fillMaxWidth()
                    .clip(Shapes.inset)
                    .background(AccentSoft)
                    .border(1.dp, Accent, Shapes.inset)
                    .padding(Space.lg),
                horizontalArrangement = Arrangement.spacedBy(Space.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = Accent)
                Column(Modifier.weight(1f)) {
                    Text("Recommended route", color = Trace2, style = Type.subtitle, modifier = Modifier.semantics { heading() })
                    Text(recommended.name, color = Trace, style = Type.title)
                }
            }
            Text("Sorted by reply loss, then median latency and jitter.", color = Trace3, style = Type.small)
        }
        ranking.ranked.forEach { route ->
            Hairline(inset = 0.dp)
            Text(route.name, color = Trace, style = Type.body)
            if (route.attempts == 0) {
                Text("Could not test this profile.", color = Trace2, style = Type.small)
            } else {
                val median = route.median?.let { tr("%s ms", it) } ?: "—"
                val jitter = route.jitter?.let { tr("%s ms", it) } ?: "—"
                Text(tr("UDP median: %s", median) + " · " + tr("Jitter: %s", jitter), color = Trace2, style = Type.small)
                Text(tr("UDP reply loss: %s", "${route.loss}%") + " · " + tr("%s of %s", route.successful, route.attempts),
                    color = Trace2, style = Type.small)
                if (!route.canRecommend) Text("Not enough data", color = Trace3, style = Type.small)
            }
        }
    }
}

@Composable
private fun UdpComparisonColumn(label: String, result: UdpRouteProbe.Result?, modifier: Modifier) {
    fun ms(value: Long?) = value?.let { tr("%s ms", it) } ?: "—"

    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(label, color = Trace, style = Type.body)
        Text(tr("UDP ping: %s", ms(result?.stats?.latencyMs)), color = Trace2, style = Type.small)
        Text(tr("Jitter: %s", ms(result?.stats?.jitterMs)), color = Trace2, style = Type.small)
        Text(tr("UDP reply loss: %s", result?.let { "${it.lossPercent}%" } ?: "—"), color = Trace2, style = Type.small)
    }
}

/** Engine build, so a user reporting a problem can say which one they have. */
@Composable
private fun EngineBadge(available: Boolean, version: String) {
    Column(horizontalAlignment = Alignment.End) {
        StatusPill(
            if (available) "Engine ready" else "Engine down",
            if (available) Quality.Good else Quality.Bad
        )
        Spacer(Modifier.height(4.dp))
        Text(version, color = Trace3, style = Type.monoSm, maxLines = 1)
    }
}

/**
 * The instrument: state word, the measured number, and the trace. This is the one place the
 * app raises its voice.
 */
@Composable
private fun StateInstrument(
    vm: ConnectionViewModel,
    history: com.whitegame.app.ui.components.TraceHistory,
    now: Long
) {
    val state = vm.state
    val mode = when {
        state == TunnelState.CONNECTED -> TraceMode.Live
        state.isBusy -> TraceMode.Sweeping
        else -> TraceMode.Idle
    }

    Instrument(Modifier.fillMaxWidth(), padding = Space.lg) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StateDot(state)
            Spacer(Modifier.width(Space.sm))
            Legend(
                when (state) {
                    TunnelState.CONNECTED -> "Connected"
                    TunnelState.CONNECTING -> "Connecting"
                    TunnelState.RECONNECTING -> "Reconnecting"
                    TunnelState.DISCONNECTING -> "Disconnecting…"
                    TunnelState.FAILED -> "Failed"
                    else -> "Not connected"
                },
                color = if (state == TunnelState.CONNECTED) Trace else Trace2
            )
            Spacer(Modifier.weight(1f))
            vm.activeTunnel?.let {
                Text(
                    it.kind.label, color = Trace3, style = Type.monoSm,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }

        VSpace(Space.md)

        Row(verticalAlignment = Alignment.Bottom) {
            if (state == TunnelState.CONNECTED) {
                val latency = vm.latencyMs
                if (latency != null) {
                    Text(latency.toString(), color = Trace, style = Type.readout)
                    Spacer(Modifier.width(6.dp))
                    Text("ms", color = Trace3, style = Type.mono, modifier = Modifier.padding(bottom = 8.dp))
                } else Text("Route probe unavailable", color = Trace3, style = Type.small)
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Legend("Uptime")
                    Spacer(Modifier.height(2.dp))
                    Text(uptimeText(vm.connectedSince, now), color = Trace, style = Type.mono)
                }
            } else {
                // The legend above already names the state, so this slot carries what is
                // useful instead: which tunnel is armed, and what the engine last said.
                Column {
                    Text(
                        vm.selected?.name ?: "No tunnel selected",
                        color = Trace, style = Type.title,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        vm.statusLine, color = Trace2, style = Type.small,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (state == TunnelState.CONNECTED) {
            VSpace(4.dp)
            Text(
                listOfNotNull(
                    vm.probeHost?.let { tr("Route probe · %s", it) },
                    vm.pingStats?.let { tr("±%s ms · %s%% loss", it.jitterMs, it.lossPct) },
                    vm.activePath?.let { tr(if (it == RelayPath.RELAY) "via relay" else "direct path") }
                ).joinToString(" · "),
                color = Trace2, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            VSpace(Space.sm)
            val code = vm.observedExit?.country?.takeIf { it in Locale.getISOCountries() }
            val country = code?.let {
                val flag = String(it.map { letter -> 0x1F1E6 + (letter - 'A') }.toIntArray(), 0, 2)
                val name = Locale("", it).getDisplayCountry(Locale.forLanguageTag(Tr.language.tag))
                "$flag $name"
            }
            Text(tr("Exit country · %s", country ?: tr("Unavailable")), color = Trace2, style = Type.small)
        }

        VSpace(Space.md)
        LatencyTrace(history, mode)
        VSpace(Space.sm)

        Row(verticalAlignment = Alignment.CenterVertically) {
            Legend(if (mode == TraceMode.Live) "Last 96 s" else "Latency", color = Trace3)
            Spacer(Modifier.weight(1f))
            if (mode == TraceMode.Live) {
                Legend(tr("min %s  avg %s  max %s", history.best ?: "--", history.average ?: "--", history.worst ?: "--"))
            }
        }
    }
}

@Composable
private fun StateDot(state: TunnelState) {
    val animate = LocalAnimationsEnabled.current
    val busy = state.isBusy
    val color = when (state) {
        TunnelState.CONNECTED -> com.whitegame.app.ui.theme.Accent
        TunnelState.FAILED -> com.whitegame.app.ui.theme.Bad
        else -> if (busy) com.whitegame.app.ui.theme.Warn else Trace2
    }
    if (busy && animate) {
        val a by rememberInfiniteTransition(label = "dot").animateFloat(
            0.25f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dotAlpha"
        )
        Box(Modifier.size(7.dp).alpha(a).clip(CircleShape).background(color))
    } else {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
    }
}

/** One control that always says exactly what it will do. */
@Composable
private fun ConnectControl(vm: ConnectionViewModel, vpnLauncher: () -> Unit) {
    val stopping = vm.state == TunnelState.DISCONNECTING
    if (vm.state.isLive) {
        SecondaryButton(
            text = when {
                stopping -> "Disconnecting…"
                vm.isConnected -> "Disconnect"
                else -> "Cancel"
            },
            onClick = vpnLauncher,
            icon = Icons.Outlined.PowerSettingsNew,
            loading = stopping,
            modifier = Modifier.fillMaxWidth(),
            height = 56.dp
        )
    } else {
        PrimaryButton(
            text = "Connect",
            onClick = vpnLauncher,
            icon = Icons.Outlined.Bolt,
            enabled = vm.selectedId != null && vm.engineAvailable && !vm.rankingRoutes,
            modifier = Modifier.fillMaxWidth(),
            height = 56.dp
        )
    }
}

@Composable
private fun TunnelSelector(selected: SavedTunnel?, count: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Shapes.inset)
            .background(Inset)
            .border(1.dp, Line, Shapes.inset)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Legend("Tunnel")
            Spacer(Modifier.height(3.dp))
            Text(
                selected?.name ?: "None selected",
                color = Trace, style = Type.subtitle,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (selected != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    selected.kind.label + " · " + selected.endpoint.ifBlank { tr("no endpoint") },
                    color = Trace3, style = Type.monoSm,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text("$count", color = Trace3, style = Type.mono)
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Outlined.ExpandMore, "Choose a tunnel", Modifier.size(20.dp), tint = Trace2)
    }
}

@Composable
private fun TunnelPickRow(tunnel: SavedTunnel, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = Space.lg, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(16.dp).clip(CircleShape)
                .background(if (selected) Trace else Color.Transparent)
                .border(1.dp, if (selected) Trace else Line, CircleShape)
        )
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f)) {
            Text(tunnel.name, color = Trace, style = Type.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                tunnel.kind.label + " · " + (if (tunnel.isFullTunnel) tr("all traffic") else tr("split")),
                color = Trace3, style = Type.monoSm
            )
        }
    }
}

@Composable
private fun SessionRows(vm: ConnectionViewModel) {
    val s = vm.stats
    RowGroup {
        DataRow(
            "Handshake",
            when {
                !s.hasHandshake -> "none yet"
                else -> tr("%ss ago", s.handshakeAgeSec ?: 0)
            },
            valueColor = if (s.isHealthy) Trace else Trace2
        )
        Hairline()
        DataRow("Downloaded", WhiteGameVpnService.formatBytes(s.rxBytes))
        Hairline()
        DataRow("Uploaded", WhiteGameVpnService.formatBytes(s.txBytes))
        Hairline()
        DataRow(
            "Throughput",
            tr(
                "%s/s down · %s/s up",
                WhiteGameVpnService.formatBytes(s.rxBps), WhiteGameVpnService.formatBytes(s.txBps)
            )
        )
        Hairline()
        DataRow("Endpoint", vm.activeTunnel?.endpoint?.ifBlank { "—" } ?: "—")
        Hairline()
        DataRow("Routing", if (vm.activeTunnel?.isFullTunnel == true) "All traffic" else "Split by AllowedIPs")
        Hairline()
        DataRow("Tunnel DNS", vm.tunnelDnsServers.joinToString(", ").ifEmpty { "Android default" })
    }
}

private fun uptimeText(since: Long?, now: Long): String {
    if (since == null) return "--:--"
    val total = ((now - since) / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, sec)
    else String.format("%02d:%02d", m, sec)
}

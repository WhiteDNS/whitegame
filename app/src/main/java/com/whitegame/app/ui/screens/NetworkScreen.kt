package com.whitegame.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import com.whitegame.app.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whitegame.app.model.DnsItem
import com.whitegame.app.model.GameInfo
import com.whitegame.app.model.ProxyNode
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.whitegame.app.ui.components.Chip
import com.whitegame.app.ui.components.DataRow
import com.whitegame.app.ui.components.EmptyState
import com.whitegame.app.ui.components.Field
import com.whitegame.app.ui.components.Hairline
import com.whitegame.app.ui.components.IconAction
import com.whitegame.app.ui.components.Legend
import com.whitegame.app.ui.components.Notice
import com.whitegame.app.ui.components.PrimaryButton
import com.whitegame.app.ui.components.ProgressStrip
import com.whitegame.app.ui.components.Quality
import com.whitegame.app.ui.components.RowGroup
import com.whitegame.app.ui.components.SecondaryButton
import com.whitegame.app.ui.components.SectionHeader
import com.whitegame.app.ui.components.Segmented
import com.whitegame.app.ui.components.StatusPill
import com.whitegame.app.ui.components.VSpace
import com.whitegame.app.ui.theme.Inset
import com.whitegame.app.ui.theme.Line
import com.whitegame.app.ui.theme.Panel
import com.whitegame.app.ui.theme.Shapes
import com.whitegame.app.ui.theme.Space
import com.whitegame.app.ui.theme.Trace
import com.whitegame.app.ui.theme.Trace2
import com.whitegame.app.ui.theme.Trace3
import com.whitegame.app.ui.theme.Type
import com.whitegame.app.viewmodel.ConnectionViewModel
import com.whitegame.app.viewmodel.DnsViewModel
import com.whitegame.app.viewmodel.GamesViewModel
import com.whitegame.app.i18n.tr
import com.whitegame.app.network.UdpRouteProbe
import java.io.IOException
import java.net.InetSocketAddress

private val SECTIONS = listOf("DNS", "Games")

@Composable
fun NetworkScreen() {
    var section by rememberSaveable { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = Space.edge)) {
            VSpace(Space.sm)
            ScreenHeader(
                title = "Network",
                subtitle = "Measure the path your games actually take"
            )
            VSpace(Space.lg)
            Segmented(SECTIONS, section, onSelect = { section = it })
            VSpace(Space.md)
        }
        AnimatedContent(
            targetState = section,
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(90)) },
            label = "networkSection"
        ) { s ->
            when (s) {
                0 -> DnsSection()
                else -> GamesSection()
            }
        }
    }
}

// ---------------------------------------------------------------- DNS

@Composable
private fun DnsSection(
    vm: DnsViewModel = hiltViewModel(),
    connectionVm: ConnectionViewModel = hiltViewModel()
) {
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { connectionVm.onVpnPermissionResult(it.resultCode) }
    val rows = remember(vm.rows, vm.scanning) {
        vm.rows.sortedWith(compareByDescending<DnsItem> { it.score }.thenBy { it.pingMs ?: Long.MAX_VALUE })
    }
    LazyColumn(
        Modifier.fillMaxSize().imePadding(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = Space.edge, end = Space.edge, bottom = LocalNavClearance.current
        ),
        verticalArrangement = Arrangement.spacedBy(Space.sm)
    ) {
        item { DnsOverridePanel(connectionVm, launcher) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                if (vm.scanning) {
                    SecondaryButton(
                        "Stop", onClick = { vm.stopScan() },
                        icon = Icons.Outlined.Stop, modifier = Modifier.weight(1f), height = 48.dp
                    )
                } else {
                    PrimaryButton(
                        "Test all", onClick = { vm.startScan() },
                        icon = Icons.Outlined.NetworkCheck, modifier = Modifier.weight(1f), height = 48.dp
                    )
                }
                SecondaryButton(
                    if (vm.updating) "Updating" else "Update list",
                    onClick = { vm.updateDnsList() },
                    loading = vm.updating,
                    modifier = Modifier.weight(1f), height = 48.dp
                )
            }
        }
        item { ProgressStrip(vm.scanning, vm.progress.ifBlank { vm.updateMessage }) }

        if (vm.nearest.isNotEmpty()) {
            item {
                VSpace(Space.sm)
                SectionHeader("Best for logins", "Lowest latency once jitter and loss are counted")
            }
            item {
                RowGroup {
                    vm.nearest.take(5).forEachIndexed { i, d ->
                        if (i > 0) Hairline()
                        BestDnsRow(
                            item = d,
                            active = connectionVm.isDnsInUse(d.ip),
                            onUse = { connectionVm.toggleDns(d.ip, launcher) }
                        )
                    }
                }
            }
        }

        item {
            VSpace(Space.sm)
            SectionHeader("All servers", tr("%s in the list", vm.rows.size))
        }
        if (rows.isEmpty()) {
            item { RowGroup { EmptyState("Empty", "No DNS servers loaded. Tap Update list to fetch the catalog.") } }
        } else {
            itemsIndexed(rows, key = { _, d -> d.ip }) { _, d ->
                DnsCard(
                    d = d,
                    active = connectionVm.isDnsInUse(d.ip),
                    onUse = { connectionVm.toggleDns(d.ip, launcher) }
                )
            }
        }
    }
}

@Composable
private fun BestDnsRow(item: DnsItem, active: Boolean, onUse: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.provider, color = Trace, style = Type.subtitle, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            Text(item.ip, color = Trace3, style = Type.monoSm)
        }
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(end = Space.md)) {
            Text((item.pingMs ?: 0).toString() + "ms", color = Trace, style = Type.mono)
            Legend("±" + (item.jitterMs ?: 0) + " · " + (item.lossPct ?: 0) + "%")
        }
        SecondaryButton(
            if (active) "In use" else "Use",
            onClick = onUse,
            height = 38.dp,
            modifier = Modifier.width(78.dp)
        )
    }
}

/** The DNS the tunnel will use, settable from a list entry or typed by hand. */
@Composable
private fun DnsOverridePanel(vm: ConnectionViewModel, launcher: androidx.activity.result.ActivityResultLauncher<android.content.Intent>) {
    var custom by remember { mutableStateOf("") }
    val unconfigured = if (vm.isConnected) vm.preferredDns.orEmpty().split(',').map(String::trim)
        .filter { it.isNotEmpty() && it !in vm.tunnelDnsServers } else emptyList()
    RowGroup {
        if (vm.isConnected) {
            DataRow("Tunnel DNS", vm.tunnelDnsServers.joinToString(", ").ifEmpty { "Android default" })
        } else {
            DataRow("DNS status", vm.systemDns.label)
        }
        Hairline()
        Column(Modifier.padding(Space.lg)) {
            Field(
                legend = "Primary and secondary DNS",
                value = custom,
                onValueChange = { custom = it },
                placeholder = "1.1.1.1 or 178.22.122.100, 185.51.200.2",
                mono = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(Space.sm))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                PrimaryButton(
                    "Apply",
                    onClick = {
                        vm.usePreferredDns(custom, launcher)
                        custom = ""
                    },
                    enabled = custom.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    height = 44.dp
                )
                SecondaryButton(
                    if (vm.isConnected) "Tunnel DNS" else "Android default",
                    onClick = { vm.usePreferredDns(null, launcher) },
                    enabled = vm.preferredDns != null,
                    modifier = Modifier.weight(1f),
                    height = 44.dp
                )
            }
            val message = if (unconfigured.isNotEmpty()) tr("DNS addresses skipped by the tunnel: %s", unconfigured.joinToString(", "))
                else vm.dnsMessage
            if (message.isNotBlank()) {
                Spacer(Modifier.height(Space.sm))
                Notice(message)
            }
        }
        Hairline()
        PublicIpRow(vm)
    }
}

/** For DNS services that only answer registered ("access") IPs. */
@Composable
private fun PublicIpRow(vm: ConnectionViewModel) {
    val context = LocalContext.current
    DataRow("Public IP", vm.publicIp ?: "—")
    Column(Modifier.padding(start = Space.lg, end = Space.lg, bottom = Space.lg)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            SecondaryButton(
                "Check public IP", onClick = vm::checkPublicIp, loading = vm.checkingIp,
                modifier = Modifier.weight(1f), height = 44.dp
            )
            SecondaryButton(
                "Copy IP", onClick = { vm.publicIp?.let { copyToClipboard(context, "Public IP", it) } },
                enabled = vm.publicIp != null, modifier = Modifier.weight(1f), height = 44.dp
            )
        }
        Spacer(Modifier.height(Space.sm))
        Text(
            "Some DNS services only answer registered IPs. This check shows the IP Cloudflare sees for WhiteGame's request.",
            color = Trace3, style = Type.small
        )
    }
}

@Composable
private fun DnsCard(d: DnsItem, active: Boolean, onUse: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Shapes.panel)
            .background(com.whitegame.app.ui.theme.Panel)
            .border(1.dp, Line, Shapes.panel)
            .padding(Space.lg)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(d.provider, color = Trace, style = Type.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(d.ip, color = Trace3, style = Type.monoSm)
            }
            if (d.pingMs != null) {
                StatusPill(
                    d.status,
                    when {
                        d.score >= 75 -> Quality.Good
                        d.score >= 45 -> Quality.Caution
                        else -> Quality.Bad
                    }
                )
                Spacer(Modifier.width(Space.md))
                Text(d.pingMs.toString() + "ms", color = Trace, style = Type.mono.copy(fontSize = 16.sp))
            } else {
                Legend("Not tested")
            }
            Spacer(Modifier.width(Space.md))
            SecondaryButton(
                if (active) "In use" else "Use",
                onClick = onUse,
                height = 36.dp,
                modifier = Modifier.width(74.dp)
            )
        }
        if (d.pingMs != null && d.gameAdvice.isNotBlank()) {
            Spacer(Modifier.height(Space.sm))
            Text(
                tr("jitter ±%sms · loss %s%% · %s", d.jitterMs ?: 0, d.lossPct ?: 0, tr(d.gameAdvice)),
                color = Trace3, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Full-width names and evenly sized metric columns also fit compact phones. */
@Composable
private fun ProbeMetrics(latency: Long?, jitter: Long?, loss: Int?, latencyLabel: String = "TLS delay") {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        listOf(latencyLabel to (latency?.let { "$it ms" } ?: "--"),
            "Jitter" to (jitter?.let { "$it ms" } ?: "--"),
            "Probe loss" to (loss?.let { "$it%" } ?: "--")).forEach { (label, value) ->
            Column(Modifier.weight(1f).clip(Shapes.inset).background(Inset).padding(10.dp)) {
                Text(label, color = Trace3, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text(value, color = Trace, style = Type.mono.copy(fontSize = 16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ComparisonRouteCard(row: GamesViewModel.RouteRow) {
    val stats = row.stats
    RowGroup {
        Column(Modifier.fillMaxWidth().padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Text(row.label, modifier = Modifier.fillMaxWidth(), color = Trace, style = Type.subtitle,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (row.error != null) Text(row.error, color = Trace3, style = Type.small)
            else {
                ProbeMetrics(stats.latencyMs, stats.jitterMs, stats.lossPct)
                Text(when {
                    stats.attempts == 0 -> "Waiting for first response"
                    stats.successful == 0 -> tr("%s | %s probes", tr(row.lastFailure ?: "No response from this endpoint"), stats.attempts)
                    else -> tr("%s of %s probes answered", stats.successful, stats.attempts)
                }, color = Trace3, style = Type.small)
            }
        }
    }
}

// ---------------------------------------------------------------- games

@Composable
private fun GamesSection(
    vm: GamesViewModel = hiltViewModel(),
    connectionVm: ConnectionViewModel = hiltViewModel()
) {
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) vm.rescan(quiet = true)
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) vm.stopComparison()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); vm.stopComparison() }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    androidx.compose.runtime.LaunchedEffect(vm.comparisonGame) {
        if (vm.comparisonGame != null) listState.animateScrollToItem(4)
    }
    var query by rememberSaveable { mutableStateOf("") }
    var catalogUrl by rememberSaveable { mutableStateOf(vm.catalogUrl) }
    var showCatalogSettings by rememberSaveable { mutableStateOf(false) }
    val base = if (vm.showInstalledOnly) vm.games.filter { it.id in vm.installedIds } else vm.games
    val filtered = base.filter {
        query.isBlank() || it.name.contains(query, true) || it.category.contains(query, true)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = Space.edge, end = Space.edge, bottom = LocalNavClearance.current
        ),
        verticalArrangement = Arrangement.spacedBy(Space.sm)
    ) {
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Shapes.inset)
                    .background(Inset)
                    .border(1.dp, Line, Shapes.inset)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Search, null, Modifier.size(18.dp), tint = Trace3)
                Spacer(Modifier.width(Space.sm))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Search games", color = Trace3, style = Type.body)
                    androidx.compose.foundation.text.BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = Type.body.copy(color = Trace),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(Trace),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    Chip("All titles", !vm.showInstalledOnly, onClick = { if (vm.showInstalledOnly) vm.toggleInstalledOnly() })
                    Chip(tr("My games (%s)", vm.deviceGames.size), vm.showInstalledOnly, onClick = { if (!vm.showInstalledOnly) vm.toggleInstalledOnly() })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    PrimaryButton(
                        "Scan device", onClick = { vm.rescan() }, enabled = !vm.updating && vm.lookupPackage == null,
                        loading = vm.scanning, height = 44.dp, modifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        "Update catalog", onClick = { vm.updateGamesList() }, enabled = !vm.scanning && vm.lookupPackage == null,
                        loading = vm.updating, height = 44.dp, modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        item { ProgressStrip(vm.scanning || vm.updating, vm.updateMessage) }
        item { Text("Compare game publisher/service HTTPS endpoints across DNS and saved configs. TLS delay estimates connection setup, not gameplay ping. Probe loss counts failed tests, not UDP packets.", style = Type.small, color = Trace3) }
        if (vm.comparisonGame != null) {
            item {
                RowGroup {
                    Column(Modifier.fillMaxWidth().padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(vm.comparisonGame.orEmpty(), modifier = Modifier.weight(1f), style = Type.subtitle, color = Trace,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(Space.sm))
                            StatusPill(if (vm.comparing) "Live" else "Stopped", if (vm.comparing) Quality.Good else Quality.Caution)
                        }
                        Text(vm.recommendedRoute, style = Type.body, color = Trace)
                        Text(vm.comparisonMessage, style = Type.small, color = Trace3)
                        SecondaryButton(if (vm.comparing) "Stop comparison" else "Dismiss results",
                            onClick = { if (vm.comparing) vm.stopComparison() else vm.dismissComparison() },
                            modifier = Modifier.fillMaxWidth(), height = 44.dp)
                    }
                }
            }
            itemsIndexed(vm.comparisons, key = { i, _ -> "route:$i" }) { _, row ->
                ComparisonRouteCard(row)
            }
        }
        item {
            key(connectionVm.state, connectionVm.connectedSince, connectionVm.activePath) { AndroidUdpRouteCard() }
        }

        item {
            SecondaryButton(if (showCatalogSettings) "Hide catalog settings" else "Catalog settings", onClick = { showCatalogSettings = !showCatalogSettings }, modifier = Modifier.fillMaxWidth())
            if (showCatalogSettings) Column {
                Field(legend = "Optional games catalog API", value = catalogUrl, onValueChange = { catalogUrl = it },
                    placeholder = "https://your-server/games.json", modifier = Modifier.fillMaxWidth())
                SecondaryButton("Save URL", onClick = { vm.updateCatalogUrl(catalogUrl) }, enabled = !vm.updating, modifier = Modifier.fillMaxWidth())
                Text("Leave blank for Google Play lookups and the built-in catalog. A custom URL must return WhiteGame games JSON.", style = Type.small, color = Trace3)
            }
        }
        val unknown = if (vm.showInstalledOnly) vm.deviceGames.filter {
            it.catalogId == null && (query.isBlank() || it.label.contains(query, true))
        } else emptyList()

        if (filtered.isEmpty() && unknown.isEmpty()) {
            item {
                RowGroup {
                    EmptyState(
                        "No matches",
                        if (vm.showInstalledOnly) "Try Scan device after installing a game, or choose All titles."
                        else tr("No game matches \"%s\".", query)
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { g ->
                GameCard(
                    game = g,
                    installed = g.id in vm.installedIds,
                    busy = vm.busyId == g.id,
                    enabled = !vm.comparing,
                    result = vm.results[g.id],
                    onTest = { vm.compareGame(g) },
                    tracked = connectionVm.pingTarget.name == g.name && connectionVm.pingTarget.hosts == g.hosts,
                    onTrack = { connectionVm.trackGame(g) }
                )
            }
            if (unknown.isNotEmpty()) {
                item {
                    VSpace(Space.sm)
                    SectionHeader("Also on this device", "Not in the catalog yet, so there are no servers to test")
                }
                item {
                    RowGroup {
                        unknown.forEachIndexed { i, d ->
                            if (i > 0) Hairline()
                            Column(Modifier.padding(Space.md)) {
                                Text(d.label, style = Type.subtitle, color = Trace)
                                Text(d.source.label + " | " + d.packageName, style = Type.small, color = Trace3)
                                SecondaryButton("Check Google Play", onClick = { vm.lookUp(d.packageName) },
                                    loading = vm.lookupPackage == d.packageName, enabled = vm.lookupPackage == null)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AndroidUdpRouteCard() {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    val address = remember(text) { UdpRouteProbe.endpoint(text) }
    var request by remember(text) { mutableStateOf<InetSocketAddress?>(null) }
    var result by remember(text) { mutableStateOf<UdpRouteProbe.Result?>(null) }
    var failed by remember(text) { mutableStateOf(false) }
    LaunchedEffect(request) {
        val target = request ?: return@LaunchedEffect
        result = try { UdpRouteProbe.measure(target) } catch (_: IOException) { null }
        failed = result == null
        request = null
    }
    RowGroup {
        Column(Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            SectionHeader("UDP route test", "Uses WhiteGame’s current Android route. App-specific VPN rules can give a game a different route.")
            Text("Use a STUN server you trust. The server can see the IP used by this route.", style = Type.small, color = Trace3)
            Field("STUN IP and port", text, { text = it }, placeholder = "192.0.2.1:3478", mono = true, enabled = request == null)
            SecondaryButton("Test device route", onClick = { request = address }, enabled = address != null && request == null,
                loading = request != null)
            if (failed) Notice("Could not start the UDP test.")
        }
        result?.let {
            fun display(ms: Long?) = ms?.let { value -> tr("%s ms", value) } ?: "—"
            DataRow("UDP replies", tr("%s of %s", it.stats.successful, it.stats.attempts))
            DataRow("First UDP packet", display(it.firstMs))
            DataRow("Steady UDP median", display(it.medianMs))
            DataRow("Steady UDP p95", display(it.p95Ms))
            DataRow("UDP jitter", display(it.jitterMs))
            DataRow("UDP probe loss", "${it.lossPercent}%")
            DataRow("IP seen by STUN", it.seenAddresses.joinToString().ifEmpty { "—" })
            if (address != null) SecondaryButton("Copy UDP report", onClick = {
                copyToClipboard(context, tr("UDP route test"), it.report("Android", "whitegame-app", address))
            }, modifier = Modifier.padding(Space.lg))
        }
    }
}

@Composable
private fun GameCard(
    game: GameInfo,
    installed: Boolean,
    busy: Boolean,
    enabled: Boolean,
    result: Pair<String, String>?,
    onTest: () -> Unit,
    tracked: Boolean,
    onTrack: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Shapes.panel)
            .background(com.whitegame.app.ui.theme.Panel)
            .border(1.dp, Line, Shapes.panel)
            .padding(Space.lg)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        game.name, color = Trace, style = Type.subtitle,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (installed) {
                        Spacer(Modifier.width(Space.sm))
                        StatusPill("Installed", Quality.Good)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    if (game.regions.isEmpty()) tr("%s · needs %s", tr(game.category), game.pingNeed)
                    else tr("%s · %s · needs %s", tr(game.category), game.regions.joinToString("/"), game.pingNeed),
                    color = Trace3, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(Space.md))
            SecondaryButton(
                "Live", onClick = onTest, loading = busy, enabled = enabled,
                height = 40.dp, modifier = Modifier.width(84.dp)
            )
        }
        if (game.hosts.isNotEmpty()) {
            Spacer(Modifier.height(Space.sm))
            SecondaryButton(
                if (tracked) "Live ping follows this game" else "Follow in match",
                onClick = onTrack, enabled = !tracked,
                modifier = Modifier.fillMaxWidth(), height = 40.dp
            )
        }
        if (result != null) {
            Spacer(Modifier.height(Space.md))
            Hairline(inset = 0.dp)
            Spacer(Modifier.height(Space.md))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(
                    result.first,
                    when (result.first) {
                        "Excellent", "Good" -> Quality.Good
                        "Playable" -> Quality.Caution
                        else -> Quality.Bad
                    }
                )
                Spacer(Modifier.width(Space.sm))
                Text(
                    result.second, color = Trace3, style = Type.small,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

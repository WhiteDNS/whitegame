package com.whitegame.desktop

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.whitegame.app.connection.RelayPath
import com.whitegame.app.i18n.tr
import com.whitegame.app.log.EventLog
import com.whitegame.app.log.LogLevel
import com.whitegame.app.network.UdpRouteProbe
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.delay

/** What every page needs: the state, the way to act on it, dialogs and the remembered drafts. */
internal class PageContext(
    val state: DesktopState,
    val dispatch: (DesktopAction) -> Unit,
    val dialogs: DialogHost,
    val drafts: DesktopDrafts,
    val navigate: (DesktopPage, DesktopNetworkTab) -> Unit,
) {
    val idle get() = state.busy == null
    val selected get() = state.profiles.firstOrNull { it.id == state.selectedId }
    val canTestProfiles get() = idle && !state.phase.isLive && state.phase != DesktopPhase.DISCONNECTING
}

private fun metric(value: Double?, unit: String) = measurementValue(value, unit)

// ---------------------------------------------------------------- status

@Composable
internal fun StatusPage(page: PageContext) {
    val state = page.state
    val active = state.profiles.firstOrNull { it.id == state.activeId } ?: page.selected
    val samples = state.latencyHistory
    val measured = samples.filterNotNull()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.connectionSince) {
        // Ticks once a second, and only when a frame is drawn, so an idle window does no work.
        while (state.connectionSince != null) { delay(1000); withFrameMillis { now = System.currentTimeMillis() } }
    }
    PageHeader("Status", "What the tunnel is doing right now.")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tiles: List<@Composable RowScope.() -> Unit> = listOf(
            { StatTile("State", state.connectionLabel, Modifier.weight(1f), phaseColor(state.phase)) },
            { StatTile("Tunnel", active?.name ?: "—", Modifier.weight(1f), data = true) },
            { StatTile("Probe latency", if (state.phase == DesktopPhase.CONNECTED) metric(samples.lastOrNull(), "ms") else "—", Modifier.weight(1f), data = true) },
            { StatTile("Uptime", if (state.connectionSince == null) "—" else uptime(state.connectionSince, now), Modifier.weight(1f), data = true) },
        )
        // Four across needs about 160 dp a tile; below that two rows of two keep the values whole.
        val perRow = if (maxWidth < 680.dp) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tiles.chunked(perRow).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { row.forEach { it() } }
            }
        }
    }
    Card {
        CardHeader("Live route probe", if (state.phase != DesktopPhase.CONNECTED) "No events yet. Connect to populate this." else
            listOfNotNull(
                state.pingProbe ?: tr(state.pingTarget),
                state.routeCheck?.let { tr(it) },
                state.pingStats?.let { tr("±%s ms · %s%% loss", it.jitterMs, it.lossPct) },
                state.activePath?.let { tr(if (it == RelayPath.RELAY) "via relay" else "direct path") }
            ).joinToString(" · "))
        Sparkline(samples, Modifier.fillMaxWidth().height(110.dp))
        UiText(
            if (measured.isEmpty()) tr("Probe latency") else tr("MIN %s · AVG %s · MAX %s",
                metric(measured.minOrNull(), "ms"), metric(measured.average(), "ms"), metric(measured.maxOrNull(), "ms")),
            UiType.caption, ui.mutedForeground, translate = false
        )
    }
    Card {
        CardHeader("Session", "Starts when a tunnel comes up")
        if (state.phase.isLive && (!DesktopPlatform.linux || state.proxyPort != null)) {
            KeyValues(listOfNotNull(
                DesktopField("Connection mode", tr(state.activeConnectionMode.label)),
                state.proxyPort?.let { DesktopField("HTTP / SOCKS5", "127.0.0.1:$it") },
                state.systemProxyApplied?.let {
                    DesktopField("System proxy", tr(if (it) "Applied" else "Changed outside WhiteGame"))
                },
                state.proxyExit?.takeIf { state.activeConnectionMode.usesTun && state.showsProxyIp }?.let { observed ->
                    DesktopField("Public IP via the local proxy", listOfNotNull(observed.country, observed.ip).joinToString(" · "))
                }
            ))
        }
        KeyValues(state.session.ifEmpty {
            listOf(
                DesktopField("Handshake", "None yet"),
                DesktopField("Downloaded", "0 B"),
                DesktopField("Uploaded", "0 B"),
                DesktopField("Endpoint", active?.endpoint?.ifBlank { null } ?: "—"),
                DesktopField("DNS override", state.effectiveDns.joinToString(", ").ifEmpty { "System DNS" })
            )
        })
    }
    Card {
        CardHeader("Network optimizer", "Measure first, then choose a route") {
            UiButton("Analyze network", { page.dispatch(DesktopAction.AnalyzeNetwork) }, enabled = page.idle, size = ButtonSize.Small, icon = Glyph.Activity)
        }
        state.optimizer?.let { MeasurementBody(it, latencyLabel = "Average connection") }
        state.suggestedDns?.let { dns ->
            Divider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Legend("Recommended DNS")
                    UiText(dns.name, UiType.bodyStrong, translate = false)
                    UiText("${dns.endpoint} · ${metric(dns.latencyMs, "ms")}", UiType.mono, ui.mutedForeground, translate = false, monospace = true)
                }
                UiButton("Use DNS", { page.dispatch(DesktopAction.ApplyDns(dns.endpoint)) }, enabled = page.idle && state.appliedDns != normalizedDnsAddress(dns.endpoint), size = ButtonSize.Small)
            }
        }
    }
}

@Composable
internal fun phaseColor(phase: DesktopPhase): Color = when (phase) {
    DesktopPhase.CONNECTED -> ui.primary
    DesktopPhase.FAILED -> ui.destructive
    DesktopPhase.CONNECTING, DesktopPhase.RECONNECTING, DesktopPhase.DISCONNECTING -> ui.warning
    DesktopPhase.DISCONNECTED -> ui.foreground
}

// ---------------------------------------------------------------- tunnels

@Composable
internal fun TunnelsPage(page: PageContext) {
    val state = page.state
    PageHeader("Tunnels", "WireGuard, AmneziaWG and Xray profiles") {
        UiButton("Import file", { page.dialogs.openConfig { name, text -> page.dispatch(DesktopAction.ImportProfiles(text, name)) } },
            enabled = page.idle, icon = Glyph.Upload)
        UiButton("New tunnel", { page.dialogs.show(DialogSpec.EditProfile(null)) }, kind = ButtonKind.Primary, enabled = page.idle, icon = Glyph.Plus)
    }
    Legend(if (state.profiles.size == 1) tr("1 profile") else tr("%s profiles", state.profiles.size))
    if (state.profiles.isEmpty()) Notice("Saved tunnel profiles will appear here.")
    state.profiles.forEach { ProfileCard(it, page) }

    Card {
        CardHeader("Provisioning", "Create a profile from your own server or Cloudflare WARP")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton("Self-hosted setup", { page.dialogs.show(DialogSpec.Enroll) }, enabled = page.idle, icon = Glyph.Shield)
            UiButton("WARP setup", { page.dialogs.show(DialogSpec.Warp) }, enabled = page.idle, icon = Glyph.Globe)
        }
    }
    Card {
        CardHeader("WireGuard endpoint scan", "Enter an endpoint per line. IPv6 endpoints use [address]:port.")
        var endpoints by remember { mutableStateOf(page.drafts.endpoints) }
        UiField(endpoints, { endpoints = it; page.drafts.endpoints = it }, singleLine = false, minHeight = 84.dp,
            label = "Test endpoints", enabled = page.idle, placeholder = "engage.cloudflareclient.com:2408")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton("Scan endpoints", { page.dispatch(DesktopAction.ScanEndpoints(endpoints)) },
                enabled = page.canTestProfiles && page.selected != null, size = ButtonSize.Small)
            UiButton("Use best", {
                state.endpointTests.filter { it.latencyMs != null }.minByOrNull { it.latencyMs!! }?.let {
                    page.dispatch(DesktopAction.UseEndpoint(it.endpoint.ifBlank { it.name }))
                }
            }, enabled = page.canTestProfiles && state.endpointTests.any { it.latencyMs != null }, size = ButtonSize.Small)
        }
        state.endpointTests.forEach { MeasurementCard(it, page, latencyLabel = "HTTPS delay") }
    }
    Card {
        CardHeader("Subscription", "Your own server list")
        var url by remember { mutableStateOf(page.drafts.subscription ?: state.subscriptionUrl) }
        UiField(url, { url = it; page.drafts.subscription = it }, label = "Subscription URL", enabled = page.idle, placeholder = "https://")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton("Load list", { page.dispatch(DesktopAction.LoadSubscription(url.trim())) }, enabled = page.idle, size = ButtonSize.Small)
            UiButton("Rank by ping", { page.dispatch(DesktopAction.RankSubscription) },
                enabled = page.canTestProfiles && state.subscription.isNotEmpty(), size = ButtonSize.Small)
            if (state.subscription.any(DesktopMeasurement::canAdd)) UiButton("Add all profiles",
                { page.dispatch(DesktopAction.AddAllSubscriptionProfiles) }, enabled = page.idle, size = ButtonSize.Small)
        }
        state.subscription.forEach { item ->
            MeasurementCard(item, page) {
                if (item.canAdd) UiButton("Add profile", { page.dispatch(DesktopAction.AddSubscriptionProfile(item.id)) }, enabled = page.idle, size = ButtonSize.Small)
            }
        }
    }
}

@Composable
private fun ProfileCard(profile: DesktopProfile, page: PageContext) {
    val state = page.state
    val current = profile.id == state.selectedId
    val active = profile.id == state.activeId && state.phase.isLive
    val xray = profile.kind.equals("Xray", ignoreCase = true)
    val relay = state.relays[profile.id]
    Card(spacing = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiText(profile.name, UiType.cardTitle, translate = false, modifier = Modifier.weight(1f, fill = false), maxLines = 1)
            if (active) Badge(state.connectionLabel, ui.primary) else if (current) Badge("Selected")
            Spacer(Modifier.weight(1f))
            Badge(profile.kind, translate = false)
        }
        UiText(profile.endpoint.ifBlank { tr("No endpoint") }, UiType.mono, ui.mutedForeground, monospace = true, translate = false)
        val mode = if (active) state.activeConnectionMode else state.modeFor(profile)
        UiText(if (mode == WindowsConnectionMode.TUN) profile.routeLabel else mode.label, UiType.caption, ui.mutedForeground)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton(if (current) "Selected" else "Select", { page.dispatch(DesktopAction.SelectProfile(profile.id)) },
                enabled = page.idle && !active && !current, size = ButtonSize.Small, kind = if (current) ButtonKind.Secondary else ButtonKind.Outline)
            UiButton("Edit", { page.dialogs.show(DialogSpec.EditProfile(profile)) }, enabled = page.idle && !active, size = ButtonSize.Small)
            UiButton(if (xray) "Copy config" else "Export config", {
                if (xray) page.dialogs.copy(profile.config) else page.dialogs.show(DialogSpec.Export(profile))
            }, size = ButtonSize.Small)
            Spacer(Modifier.weight(1f))
            UiButton("Delete", {
                page.dialogs.confirm(tr("Delete %s from this PC? Its saved private key will be removed.", profile.name), "Delete tunnel") {
                    page.dispatch(DesktopAction.DeleteProfile(profile.id))
                }
            }, enabled = page.idle && !active, size = ButtonSize.Small, kind = ButtonKind.Ghost, icon = Glyph.Trash)
        }
        if (!xray) {
            Divider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiText(relay?.let { tr("Relay %s · next connection: %s", it.address, tr(it.preferred)) } ?: tr("No relay · connects directly"),
                    UiType.caption, ui.mutedForeground, Modifier.weight(1f), translate = false)
                UiButton(if (relay == null) "Add relay" else "Edit relay", {
                    page.dialogs.show(DialogSpec.EditRelay(profile, relay?.address.orEmpty()))
                }, enabled = page.idle && !active, size = ButtonSize.Small)
                if (relay != null) UiButton("Test direct vs relay", { page.dispatch(DesktopAction.TestPaths(profile.id)) },
                    enabled = page.canTestProfiles, size = ButtonSize.Small)
            }
        }
    }
}

// ---------------------------------------------------------------- measurements

@Composable
internal fun MeasurementCard(
    result: DesktopMeasurement, page: PageContext, latencyLabel: String = "HTTPS ping",
    extra: (@Composable () -> Unit)? = null
) {
    Column(Modifier.fillMaxWidth().surface(ui, raised = false).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MeasurementBody(result, latencyLabel)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton("Copy report", { page.dialogs.copy(asText(result)) }, size = ButtonSize.Small, icon = Glyph.Copy)
            extra?.invoke()
        }
    }
}

@Composable
internal fun MeasurementBody(result: DesktopMeasurement, latencyLabel: String) {
    val missing = if (result.status == "Measuring") "Pending" else "Unavailable"
    val fields = buildList {
        add(DesktopField(latencyLabel, measurementValue(result.latencyMs, "ms", tr(missing))))
        if (result.downloadMbps != null || result.uploadMbps != null) {
            add(DesktopField("Download", measurementValue(result.downloadMbps, "Mbps", tr(missing))))
            add(DesktopField("Upload", measurementValue(result.uploadMbps, "Mbps", tr(missing))))
        }
        if (result.jitterMs != null) add(DesktopField("Jitter", measurementValue(result.jitterMs, "ms", tr(missing))))
        if (result.lossPercent != null) add(DesktopField("Failed probes", measurementValue(result.lossPercent, "%")))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        UiText(result.name, UiType.bodyStrong, translate = false, modifier = Modifier.weight(1f))
        if (result.status.isNotBlank()) Badge(result.status, if (result.latencyMs != null) ui.primary else ui.mutedForeground)
    }
    val subtitle = listOf(result.protocol, result.endpoint.takeUnless { it == result.name }.orEmpty()).filter(String::isNotBlank).joinToString(" · ")
    if (subtitle.isNotBlank()) UiText(subtitle, UiType.mono, ui.mutedForeground, monospace = true, translate = false)
    KeyValues(fields)
    if (result.detail.isNotBlank()) UiText(result.detail, UiType.small, ui.mutedForeground)
}

private fun asText(result: DesktopMeasurement): String = buildList {
    add(result.name)
    if (result.status.isNotBlank()) add(tr("Status: %s", tr(result.status)))
    if (result.protocol.isNotBlank()) add(tr("Protocol: %s", result.protocol))
    if (result.endpoint.isNotBlank()) add(tr("Endpoint: %s", result.endpoint))
    result.latencyMs?.let { add(tr("Latency: %s", metric(it, "ms"))) }
    result.jitterMs?.let { add(tr("Jitter: %s", metric(it, "ms"))) }
    result.lossPercent?.let { add(tr("Failed attempts: %s", metric(it, "%"))) }
    result.downloadMbps?.let { add(tr("Download: %s", metric(it, "Mbps"))) }
    result.uploadMbps?.let { add(tr("Upload: %s", metric(it, "Mbps"))) }
    if (result.detail.isNotBlank()) add(result.detail)
}.joinToString("\n")

// ---------------------------------------------------------------- dns

@Composable
internal fun DnsPage(page: PageContext) {
    val state = page.state
    val drafts = page.drafts
    val appliedIp = state.appliedDns
    val reports = state.dns.associateBy { normalizedDnsAddress(it.endpoint) ?: it.id }
    val catalogIps = state.resolvers.map(DesktopDnsResolver::addressKey).toSet()
    val historical = state.dns.mapNotNull(DesktopMeasurement::savedDnsResolver)
        .filterNot { it.addressKey in catalogIps }.distinctBy(DesktopDnsResolver::addressKey)
    val ranks = reports.keys.withIndex().associate { (index, ip) -> ip to index }
    val resolvers = (state.resolvers + historical).sortedWith(
        compareBy<DesktopDnsResolver> { ranks[it.addressKey] ?: Int.MAX_VALUE }.thenBy { it.name.lowercase() }
    )
    var search by remember { mutableStateOf(drafts.dnsSearch) }
    var extraIps by remember { mutableStateOf(drafts.extraResolverIps) }
    var manualDns by remember { mutableStateOf(drafts.manualDns.ifEmpty { state.preferredDns.orEmpty() }) }
    var resultsOnly by remember { mutableStateOf(drafts.dnsResultsOnly) }
    var selectedId by remember { mutableStateOf(drafts.dnsResolverId) }
    val keyword = search.trim()
    val ip = normalizedDnsAddress(keyword)
    val entries = resolvers.filter {
        (!resultsOnly || reports.containsKey(it.addressKey)) && (keyword.isEmpty() ||
            it.name.contains(keyword, ignoreCase = true) || it.address.contains(keyword, ignoreCase = true) ||
            it.notes.contains(keyword, ignoreCase = true) || (ip != null && it.addressKey == ip))
    }
    val entry = entries.firstOrNull { it.id == selectedId } ?: entries.firstOrNull()
    val skipped = if (state.phase.isLive) dnsAddressList(state.preferredDns).orEmpty().filterNot(::reachableThroughTunnel) else emptyList()
    val summary = state.effectiveDns.joinToString(", ").ifEmpty {
        if (state.phase.isLive || state.systemDnsSession) "DNS could not be confirmed" else "System DNS"
    }
    val responded = reports.values.count { it.latencyMs != null }

    PageHeader("DNS", "Measure IPv4 and IPv6 resolver response times")
    Card {
        CardHeader("DNS override", "Applies to this PC, or to the tunnel while one is connected")
        KeyValues(buildList {
            add(DesktopField(if (state.phase.isLive) "Tunnel DNS" else "DNS override", summary))
            if (skipped.isNotEmpty()) add(DesktopField("Local DNS unavailable through the tunnel", skipped.joinToString(", ")))
            state.dnsInterception?.takeIf { it.intercepted && !state.phase.isLive }?.answeredBy?.let { add(DesktopField("Answered by your network", it)) }
        })
        if (state.dnsInterception?.intercepted == true && !state.phase.isLive) {
            Notice("Your network answers every DNS query itself, so the selected DNS cannot take effect. Connect a tunnel to use your own DNS.")
        }
        UiField(manualDns, { manualDns = it; drafts.manualDns = it }, label = "Primary and secondary DNS",
            placeholder = "1.1.1.1, 8.8.8.8", enabled = page.idle)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton("Apply DNS", { page.dispatch(DesktopAction.ApplyDns(manualDns)) }, kind = ButtonKind.Primary, enabled = page.idle)
            UiButton(if (state.phase.isLive) "Restore tunnel DNS" else "Restore system DNS",
                { page.dispatch(DesktopAction.ApplyDns(null)) }, enabled = page.idle && (state.preferredDns != null || state.systemDnsSession))
        }
    }
    Card {
        CardHeader("Public IP", "Some DNS services only answer IPs you register with them. While a tunnel is connected this is the tunnel's exit IP.") {
            UiButton("Check public IP", { page.dispatch(DesktopAction.CheckPublicIp) }, enabled = page.idle, size = ButtonSize.Small, icon = Glyph.Refresh)
            UiButton("Copy IP", { state.publicIp?.let(page.dialogs::copy) }, enabled = state.publicIp != null, size = ButtonSize.Small, icon = Glyph.Copy)
        }
        KeyValues(listOf(DesktopField("Public IP", state.publicIp ?: "—")))
    }
    Card {
        CardHeader("DNS resolvers",
            if (reports.isEmpty()) tr("No DNS tests yet") else tr("%s tested · %s responded · %s no response", reports.size, responded, reports.size - responded)) {
            UiButton("Add resolver", { page.dialogs.show(DialogSpec.EditDnsResolver(null, false)) }, enabled = page.idle, size = ButtonSize.Small, icon = Glyph.Plus)
            UiButton("Test all resolvers", { page.dispatch(DesktopAction.TestDns(extraResolvers = extraIps)) },
                kind = ButtonKind.Primary, enabled = page.idle && state.resolvers.isNotEmpty(), size = ButtonSize.Small)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            UiField(search, { search = it; drafts.dnsSearch = it }, Modifier.weight(1f), label = "Find provider or IP", placeholder = "Shecan, 1.1.1.1…", monospace = false)
            UiField(extraIps, { extraIps = it; drafts.extraResolverIps = it }, Modifier.weight(1f), label = "Extra resolver IPs for this scan", enabled = page.idle)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            UiSwitch(resultsOnly, { resultsOnly = it; drafts.dnsResultsOnly = it }, reports.isNotEmpty() || resultsOnly, "Show tested resolvers only")
            UiText("Show tested resolvers only", UiType.small, ui.mutedForeground, Modifier.weight(1f))
            UiText(tr("Showing %s of %s resolvers", entries.size, resolvers.size), UiType.caption, ui.mutedForeground, translate = false)
        }
        val listState = rememberLazyListState()
        val shape = RoundedCornerShape(UiShape.md)
        LazyColumn(Modifier.fillMaxWidth().height(300.dp).clip(shape).border(1.dp, ui.border, shape), listState) {
            items(entries, key = { it.id }) { resolver ->
                val report = reports[resolver.addressKey]
                val interaction = remember { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                val outcome = when {
                    report == null -> tr("Untested")
                    report.latencyMs == null -> tr("No response")
                    else -> measurementValue(report.latencyMs, "ms")
                }
                Row(
                    Modifier.fillMaxWidth().hoverRow(ui, resolver.id == entry?.id, interaction, hovered)
                        .clickable(interaction, null) { selectedId = resolver.id; drafts.dnsResolverId = resolver.id }
                        .semantics { contentDescription = "${resolver.name}, ${resolver.address}, $outcome" }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        UiText(resolver.name, UiType.body, translate = false, maxLines = 1)
                        UiText(resolver.address, UiType.mono, ui.mutedForeground, monospace = true, translate = false)
                    }
                    UiText(outcome, UiType.mono, if (report == null) ui.mutedForeground else latencyColor(report.latencyMs),
                        monospace = true, translate = false)
                }
            }
        }
    }
    if (entry == null) Notice("No DNS resolvers match the current filters.") else ResolverDetails(entry, reports[entry.addressKey], entry.addressKey == appliedIp, page)
}

@Composable
private fun ResolverDetails(entry: DesktopDnsResolver, report: DesktopMeasurement?, installed: Boolean, page: PageContext) {
    Card {
        CardHeader(entry.name, entry.notes.ifBlank { null }) { Legend("Selected resolver") }
        KeyValues(buildList {
            add(DesktopField("Address", entry.address))
            if (installed) add(DesktopField("DNS override", "Applied"))
            add(DesktopField("Test result", when {
                report == null -> "Untested"
                report.latencyMs == null -> "No response"
                else -> report.status.ifBlank { "Responded" }
            }))
            if (report != null) {
                add(DesktopField("DNS latency", measurementValue(report.latencyMs, "ms", tr("Unavailable"))))
                add(DesktopField("Jitter", measurementValue(report.jitterMs, "ms", tr("Unavailable"))))
                add(DesktopField("Failed queries", measurementValue(report.lossPercent, "%", tr("Unavailable"))))
            }
        })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton("Test resolver", { page.dispatch(DesktopAction.TestDns(resolverId = entry.id)) }, enabled = page.idle, size = ButtonSize.Small)
            UiButton(if (installed) "Applied" else "Use DNS", { page.dispatch(DesktopAction.ApplyDns(entry.address)) },
                kind = ButtonKind.Primary, enabled = page.idle && !installed, size = ButtonSize.Small)
            Spacer(Modifier.weight(1f))
            if (entry.custom) {
                UiButton("Edit resolver", { page.dialogs.show(DialogSpec.EditDnsResolver(entry, false)) }, enabled = page.idle, size = ButtonSize.Small)
                UiButton("Remove", {
                    page.dialogs.confirm(tr("Remove %s from the DNS catalog?", entry.name), "Remove resolver", "Remove") {
                        page.dispatch(DesktopAction.DeleteDnsResolver(entry.id))
                    }
                }, enabled = page.idle, size = ButtonSize.Small, kind = ButtonKind.Ghost)
            } else UiButton("Copy to custom", { page.dialogs.show(DialogSpec.EditDnsResolver(entry, true)) }, enabled = page.idle, size = ButtonSize.Small)
        }
    }
}

@Composable
private fun latencyColor(ms: Double?): Color = when {
    ms == null -> ui.destructive
    ms < 50 -> ui.primary
    ms < 120 -> ui.warning
    else -> ui.destructive
}

// ---------------------------------------------------------------- games

@Composable
internal fun GamesPage(page: PageContext) {
    val state = page.state
    val drafts = page.drafts
    var search by remember { mutableStateOf(drafts.gameSearch) }
    var installedOnly by remember { mutableStateOf(drafts.installedOnly) }
    var catalog by remember { mutableStateOf(drafts.catalog ?: state.catalogUrl) }
    val installedCount = state.games.count(DesktopGame::installed)
    val keyword = search.trim()
    val matching = state.games.filter { game ->
        (!installedOnly || game.installed) &&
            (keyword.isEmpty() || game.title.contains(keyword, ignoreCase = true) || game.detail.contains(keyword, ignoreCase = true))
    }
    PageHeader("Games", "Discover installed titles and compare server latency") {
        UiButton("Scan for games", {
            installedOnly = true
            drafts.installedOnly = true
            page.dispatch(DesktopAction.DiscoverGames)
        }, kind = ButtonKind.Primary, enabled = page.idle, icon = Glyph.Search)
    }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            UiField(search, { search = it; drafts.gameSearch = it }, Modifier.weight(1f), placeholder = tr("Search games"), monospace = false)
            UiSwitch(installedOnly, { installedOnly = it; drafts.installedOnly = it }, label = "Installed only")
            UiText(if (state.gamesScanned) tr("Installed only (%s)", installedCount) else tr("Installed only"), UiType.small, ui.mutedForeground, translate = false)
        }
        UiText(if (state.gamesScanned) tr("%s installed games · %s titles", installedCount, state.games.size)
            else tr("Installed games have not been scanned yet"), UiType.caption, ui.mutedForeground, translate = false)
        val shape = RoundedCornerShape(UiShape.md)
        if (matching.isEmpty()) Notice(when {
            installedOnly && !state.gamesScanned -> "Scan this PC to find installed games."
            installedOnly && installedCount == 0 -> "No installed games were found on this PC."
            state.games.isEmpty() -> "Scan this PC or update the game catalog."
            else -> "No games match your search."
        }) else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp).clip(shape).border(1.dp, ui.border, shape)) {
            items(matching, key = { it.id }) { game -> GameRow(game, page) }
        }
    }
    Card {
        var gameName by remember { mutableStateOf("") }
        var gameServer by remember { mutableStateOf("") }
        CardHeader("Add your own game", "For a game that is not in the catalog: its name and a server domain or IP that answers on port 443")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
            UiField(gameName, { gameName = it }, Modifier.weight(1f), label = "Game name", enabled = page.idle, monospace = false)
            UiField(gameServer, { gameServer = it }, Modifier.weight(1f), label = "Server", enabled = page.idle,
                placeholder = "login.example-game.com")
            UiButton("Add game", {
                page.dispatch(DesktopAction.AddGame(gameName, gameServer))
                gameName = ""
                gameServer = ""
            }, enabled = page.idle && gameName.isNotBlank() && gameServer.isNotBlank(), icon = Glyph.Plus)
        }
    }
    Card {
        CardHeader("Game results", "HTTPS connection time to publisher endpoints")
        if (state.gameTests.isEmpty()) Notice("Choose Test HTTPS or Compare routes on a game to see its results.")
        state.gameRouteStatus?.let { Notice(it, translate = false) }
        state.gameTests.forEach { MeasurementCard(it, page, latencyLabel = "HTTPS delay") }
    }
    key(state.activeId, state.phase, state.connectionSince, state.activePath, state.proxyPort) {
        val mode = state.activeConnectionMode.takeIf { state.phase == DesktopPhase.CONNECTED }
        UdpRouteCard(state.proxyPort.takeIf { mode != null }, mode, page.dialogs)
    }
    Card {
        CardHeader("Catalog settings", "Leave blank for the built-in catalog")
        UiField(catalog, { catalog = it; drafts.catalog = it }, label = "Catalog URL", enabled = page.idle, placeholder = "https://")
        Row { UiButton("Update catalog", { page.dispatch(DesktopAction.UpdateCatalog(catalog.trim())) }, enabled = page.idle, size = ButtonSize.Small) }
    }
}

@Composable
private fun UdpRouteCard(proxyPort: Int?, mode: WindowsConnectionMode?, dialogs: DialogHost) {
    var text by remember { mutableStateOf("") }
    val address = remember(text) { UdpRouteProbe.endpoint(text) }
    var request by remember(text) { mutableStateOf<Pair<InetSocketAddress, Int?>?>(null) }
    var results by remember(text) { mutableStateOf<Map<Int?, UdpRouteProbe.Result?>>(emptyMap()) }
    LaunchedEffect(request) {
        val (target, port) = request ?: return@LaunchedEffect
        val result = try { UdpRouteProbe.measure(target, port) } catch (_: IOException) { null }
        results = results + (port to result)
        request = null
    }
    Card {
        CardHeader("UDP route test", "Use a STUN server you trust. The server can see the IP used by this route.")
        UiField(text, { text = it }, label = "STUN IP and port", enabled = request == null, placeholder = "192.0.2.1:3478")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton("Test device route", { address?.let { request = it to null } }, enabled = address != null && request == null)
            if (proxyPort != null) UiButton("Test local proxy", { address?.let { request = it to proxyPort } },
                enabled = address != null && request == null)
        }
        if (request != null) Notice("Measuring UDP…")
        results.forEach { (port, result) ->
            UiText(if (port == null) "Device route" else "Local proxy", UiType.bodyStrong)
            if (result == null) Notice("Could not start the UDP test.")
            else {
                KeyValues(listOf(
                DesktopField("UDP replies", tr("%s of %s", result.stats.successful, result.stats.attempts)),
                DesktopField("First UDP packet", metric(result.firstMs?.toDouble(), "ms")),
                DesktopField("Steady UDP median", metric(result.medianMs?.toDouble(), "ms")),
                DesktopField("Steady UDP p95", metric(result.p95Ms?.toDouble(), "ms")),
                DesktopField("UDP jitter", metric(result.jitterMs?.toDouble(), "ms")),
                DesktopField("UDP probe loss", "${result.lossPercent}%"),
                DesktopField("IP seen by STUN", result.seenAddresses.joinToString().ifEmpty { "—" })
                ))
                if (address != null) UiButton("Copy UDP report", {
                    val platform = if (DesktopPlatform.linux) "Linux" else "Windows"
                    val route = when {
                        port != null -> "socks5"
                        mode != null -> "device-${mode.name}"
                        else -> "device"
                    }
                    dialogs.copy(result.report(platform, route, address))
                }, size = ButtonSize.Small)
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun GameRow(game: DesktopGame, page: PageContext) {
    val title: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiText(game.title, UiType.bodyStrong, modifier = Modifier.weight(1f, fill = false), translate = false, maxLines = 1)
                if (game.installed) Badge("Installed", ui.primary)
            }
            if (game.detail.isNotBlank()) UiText(game.detail, UiType.caption, ui.mutedForeground, maxLines = 1)
        }
    }
    val actions: @Composable () -> Unit = {
        if (game.canTest) {
            UiButton("Find and apply route", { page.dispatch(DesktopAction.FindGameRoute(game.id)) },
                enabled = page.canTestProfiles && !page.state.recoveryRequired, size = ButtonSize.Small)
            val following = page.state.pingTarget == game.title
            UiButton(if (following) "Probe target" else "Use for probe", { page.dispatch(DesktopAction.FollowGame(game.id)) },
                enabled = !following, size = ButtonSize.Small, kind = if (following) ButtonKind.Secondary else ButtonKind.Ghost)
            UiButton("Test HTTPS", { page.dispatch(DesktopAction.TestGame(game.id)) }, enabled = page.idle, size = ButtonSize.Small)
            UiButton("Compare routes", { page.dispatch(DesktopAction.CompareGame(game.id)) }, enabled = page.idle, size = ButtonSize.Small)
            if (game.custom) UiButton("Remove", { page.dispatch(DesktopAction.RemoveGame(game.id)) }, size = ButtonSize.Small, kind = ButtonKind.Ghost)
        } else UiText("Not in the catalog · add it under Add your own game", UiType.caption, ui.mutedForeground)
    }
    // The controls wrap below the game title when there is not enough space beside it.
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        if (maxWidth < 800.dp) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title(Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { actions() }
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            title(Modifier.weight(1f))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { actions() }
        }
    }
    Divider()
}

// ---------------------------------------------------------------- settings

@Composable
internal fun SettingsPage(page: PageContext) {
    val state = page.state
    val isLive = state.phase.isLive
    PageHeader("Settings", "Connection behaviour, engines and the event log")
    Card {
        CardHeader("Connection", "Applies to the next connection")
        if (!DesktopPlatform.linux) {
            Legend("Xray connection mode")
            for (modes in WindowsConnectionMode.entries.chunked(2)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    modes.forEach { mode ->
                        UiButton(mode.label, { page.dispatch(DesktopAction.ConnectionMode(mode)) },
                            enabled = page.idle && !isLive && !state.recoveryRequired, size = ButtonSize.Small,
                            kind = if (state.connectionMode == mode) ButtonKind.Primary else ButtonKind.Outline)
                    }
                }
            }
            Notice(when (state.connectionMode) {
                WindowsConnectionMode.TUN -> "Routes device traffic through the tunnel."
                WindowsConnectionMode.PROXY -> "Apps you configure can use the local HTTP or SOCKS5 address shown in Status."
                WindowsConnectionMode.SYSTEM_PROXY -> "Windows apps that follow system proxy settings use the local proxy."
                WindowsConnectionMode.TUN_AND_PROXY -> "Routes device traffic and sets the Windows proxy for compatible apps."
            })
            Divider()
        }
        SwitchRow("Switch on timeout", "Moves to the next fastest saved tunnel the moment the current one times out or stops answering",
            state.failover, { page.dispatch(DesktopAction.Failover(it)) })
        Divider()
        SwitchRow("Competitive mode", "Faster drop detection and a 15 s keepalive for WireGuard tunnels",
            state.competitive, { page.dispatch(DesktopAction.Competitive(it)) })
        Divider()
        SwitchRow("Bypass SNI filtering", "Splits the first TLS packet of Xray configs so filters cannot read the server name (TLS fragment)",
            state.tlsFragment, { page.dispatch(DesktopAction.TlsFragment(it)) })
        Divider()
        SwitchRow("Auto-reconnect", null, state.autoReconnect, { page.dispatch(DesktopAction.AutoReconnect(it)) })
        if (!DesktopPlatform.linux) {
            Divider()
            SwitchRow("Kill switch", null, state.killSwitch, { page.dispatch(DesktopAction.KillSwitch(it)) }, enabled = !isLive && page.idle)
        } else {
            Notice("WireGuard and AmneziaWG use the installed Linux tunnel tools.")
            Notice("Xray provides a local HTTP or SOCKS5 proxy.")
        }
    }
    ConsoleSharingCard(page)
    Card {
        CardHeader("Engines")
        if (state.engines.isEmpty()) Notice("Checking the installed tunnel engines…") else KeyValues(state.engines)
        state.networkService?.let { service ->
            Divider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    UiText("Network service", UiType.bodyStrong)
                    UiText(service, UiType.small, ui.mutedForeground)
                }
                if (service != "Installs on the first connection") UiButton("Remove", { page.dispatch(DesktopAction.RemoveNetworkService) },
                    enabled = page.idle && !isLive, size = ButtonSize.Small, kind = ButtonKind.Ghost)
            }
        }
    }
    Card {
        CardHeader("Log", "Connections, drops, switches and DNS changes since the app opened") {
            UiButton("Copy log", { page.dialogs.copy(EventLog.export()) }, enabled = state.log.isNotEmpty(), size = ButtonSize.Small, icon = Glyph.Copy)
            UiButton("Clear", { page.dispatch(DesktopAction.ClearLog) }, enabled = state.log.isNotEmpty(), size = ButtonSize.Small)
        }
        if (state.log.isEmpty()) Notice("Connect a tunnel or apply a DNS and events appear here.")
        state.log.forEachIndexed { index, entry ->
            if (index > 0) Divider()
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Badge(when (entry.level) {
                    LogLevel.INFO -> "Info"
                    LogLevel.WARN -> "Switch"
                    LogLevel.ERROR -> "Error"
                }, when (entry.level) {
                    LogLevel.INFO -> ui.primary
                    LogLevel.WARN -> ui.warning
                    LogLevel.ERROR -> ui.destructive
                })
                UiText(entry.text, UiType.small, modifier = Modifier.weight(1f))
                UiText(EventLog.time(entry.at), UiType.mono, ui.mutedForeground, monospace = true, translate = false)
            }
        }
    }
}

@Composable
private fun ConsoleSharingCard(page: PageContext) {
    val state = page.state
    Card {
        CardHeader("Share with console", "Xbox, PlayStation and Switch, including game traffic") {
            UiButton("Refresh adapters", { page.dispatch(DesktopAction.RefreshShareAdapters) }, enabled = page.idle, size = ButtonSize.Small, icon = Glyph.Refresh)
        }
        UiText(when (state.shareStatus) {
            null -> if (state.shareAdapter == null) tr("Off") else tr("Applies on the next connection through %s", state.shareAdapter)
            "on" -> tr("Sharing through %s", state.shareAdapter.orEmpty())
            else -> tr(state.shareStatus)
        }, UiType.small, if (state.shareStatus != null && state.shareStatus != "on") ui.warning else ui.mutedForeground, translate = false)
        if (state.shareAdapters.isEmpty()) Notice("No other network adapters found")
        state.shareAdapters.forEach { adapter ->
            val selected = adapter.label == state.shareAdapter
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    UiText(adapter.label, UiType.bodyStrong, translate = false)
                    UiText(adapter.value, UiType.caption, ui.mutedForeground, translate = false)
                }
                UiButton(if (selected) "Stop sharing" else "Share here", {
                    page.dispatch(DesktopAction.ShareThrough(adapter.label.takeUnless { selected }))
                }, enabled = page.idle, size = ButtonSize.Small, kind = if (selected) ButtonKind.Outline else ButtonKind.Primary)
            }
        }
        UiText(if (DesktopPlatform.linux)
            "On the console, set a manual IP address in that adapter's network, with this PC's address as gateway and 1.1.1.1 as DNS."
            else "Connect the console by cable to an adapter, or turn on Mobile hotspot and choose its adapter. The console gets an address automatically. This replaces any other Internet Connection Sharing on this PC.",
            UiType.caption, ui.mutedForeground)
        Divider()
        SwitchRow("LAN proxy for PlayStation and PCs",
            "An HTTP proxy only devices on your local network can use. Set it on the PlayStation or another PC; Windows may ask to allow WhiteGame through the firewall. TCP only: game traffic over UDP needs the sharing above.",
            state.lanProxy, { page.dispatch(DesktopAction.LanProxy(it)) })
        val proxy = state.lanProxyInfo
        when {
            proxy?.error != null -> UiText(proxy.error, UiType.small, ui.warning, translate = false)
            proxy != null -> {
                // One copyable host:port per reachable address, for a PC, console or router.
                proxy.addresses.forEach { address ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        UiText("$address:${proxy.port}", UiType.mono, monospace = true, translate = false, modifier = Modifier.weight(1f))
                        UiButton("Copy", { page.dialogs.copy("$address:${proxy.port}") }, size = ButtonSize.Small, icon = Glyph.Copy,
                            description = "Copy proxy address")
                    }
                }
                KeyValues(listOf(DesktopField("Devices using it", proxy.clients.toString())))
                UiText("Enter one address above as the proxy on the device. PC (Windows): Settings › Network & internet › Proxy › Manual proxy setup. PlayStation: Settings › Network › Set Up Internet Connection › your network › Advanced Settings › Proxy Server › Use. Xbox has no proxy setting: use the desktop app's sharing. Router: only models with an HTTP proxy option can use it. Store, login, chat and downloads go through the tunnel; game traffic over UDP does not.",
                    UiType.caption, ui.mutedForeground)
            }
            state.lanProxy -> UiText("Starts when a tunnel connects.", UiType.small, ui.mutedForeground)
        }
    }
}

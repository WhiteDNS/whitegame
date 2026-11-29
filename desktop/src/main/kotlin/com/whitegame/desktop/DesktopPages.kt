package com.whitegame.desktop

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities
import com.whitegame.app.i18n.tr
import com.whitegame.app.connection.RelayPath
import com.whitegame.app.log.EventLog
import com.whitegame.app.log.LogLevel

internal class DesktopPages(
    private val ui: DesktopStyle,
    private val model: DesktopState,
    private val drafts: DesktopDrafts,
    private val dispatch: (DesktopAction) -> Unit,
    owner: JFrame
) {
    private val dialogs = DesktopDialogs(owner, ui, dispatch)
    private val idle get() = model.busy == null
    private val selected get() = model.profiles.firstOrNull { it.id == model.selectedId }
    private val canTestProfiles get() = idle && !model.phase.isLive && model.phase != DesktopPhase.DISCONNECTING

    fun connect(
        openTunnels: () -> Unit,
        observeUptime: (JLabel) -> Unit,
        observeSession: ((DesktopState) -> Unit) -> Unit
    ): JComponent {
        val ready = model.phase == DesktopPhase.CONNECTED
        val isLive = model.phase.isLive
        val activeProfile = model.profiles.firstOrNull { it.id == model.activeId }
        val stateTrace = when {
            ready -> ui.accent
            model.phase == DesktopPhase.FAILED -> ui.bad
            isLive -> ui.warn
            else -> ui.trace2
        }
        val latency = ui.label("", ui.readout)
        val connectionTitle = if (ready) {
            ui.split(
                ui.column(
                    ui.legend("Latency"),
                    latency
                ),
                ui.column(ui.legend("Uptime"), ui.label(uptime(model.connectionSince), ui.mono).also(observeUptime))
            )
        } else {
            ui.column(
                ui.label(selected?.name ?: "No tunnel selected", ui.title),
                ui.paragraph(model.connectionMessage, rows = 2)
            )
        }
        val traceLegend = ui.legend("Latency")
        val live = ui.label("", ui.small, ui.trace2)
        var previousSamples: List<Double?>? = null
        val trace = ui.latencyTrace { previousSamples.orEmpty() }
        val session = JPanel(BorderLayout()).apply { isOpaque = false }
        var previousSession: List<DesktopField>? = null
        fun updateSession(state: DesktopState) {
            val samples = state.latencyHistory
            if (samples != previousSamples) {
                previousSamples = samples
                val measured = samples.filterNotNull()
                latency.text = metric(samples.lastOrNull(), "ms")
                traceLegend.text = if (measured.isEmpty()) tr("Latency").uppercase() else
                    tr("MIN %s · AVG %s · MAX %s", metric(measured.minOrNull(), "ms"), metric(measured.average(), "ms"), metric(measured.maxOrNull(), "ms"))
                trace.repaint()
            }
            live.text = listOfNotNull(
                tr(state.pingTarget),
                state.pingStats?.let { tr("±%s ms · %s%% loss", it.jitterMs, it.lossPct) },
                state.activePath?.let { tr(if (it == RelayPath.RELAY) "via relay" else "direct path") }
            ).joinToString(" · ")
            val counters = state.session.ifEmpty {
                listOf(
                    DesktopField("Handshake", "None yet"),
                    DesktopField("Downloaded", "0 B"),
                    DesktopField("Uploaded", "0 B"),
                    DesktopField("Endpoint", activeProfile?.endpoint ?: "—"),
                    DesktopField("DNS override", state.preferredDns ?: "System")
                )
            }
            if (counters != previousSession) {
                previousSession = counters
                session.removeAll()
                session.add(ui.table(counters), BorderLayout.CENTER)
                session.revalidate()
                session.repaint()
            }
        }
        updateSession(model)
        observeSession(::updateSession)
        val instrument = ui.box(ui.column(
            ui.legend("•  " + tr(model.phase.label), stateTrace),
            connectionTitle,
            trace,
            traceLegend,
            *listOfNotNull(live.takeIf { ready }).toTypedArray()
        ), glass = true)

        val connectAction = when {
            model.profiles.isEmpty() && !model.recoveryRequired -> ui.box(ui.column(
                ui.legend("No tunnels yet"),
                ui.paragraph("Add a WireGuard, AmneziaWG or Xray config. Paste a profile or import one from a file."),
                ui.button("Add a tunnel", primary = true, action = openTunnels)
            ))
            else -> ui.column(
                ui.button(
                    when {
                        model.phase == DesktopPhase.CONNECTING -> "Connecting…"
                        isLive -> "Disconnect"
                        model.phase == DesktopPhase.DISCONNECTING -> "Disconnecting…"
                        model.recoveryRequired -> "Restore network settings"
                        else -> "Connect"
                    },
                    primary = !isLive,
                    wide = true,
                    enabled = idle && model.phase != DesktopPhase.CONNECTING &&
                        model.phase != DesktopPhase.DISCONNECTING && (isLive || model.recoveryRequired || selected != null)
                ) {
                    dispatch(if (isLive || model.recoveryRequired) DesktopAction.Disconnect else DesktopAction.Connect)
                },
                ui.box(ui.split(
                    ui.column(
                        ui.legend("Tunnel"),
                        ui.label(selected?.name ?: "None selected", ui.subtitle),
                        ui.label(selected?.let { "${it.kind} · ${it.endpoint.ifBlank { tr("No endpoint") }}" }.orEmpty(), ui.monoSmall, ui.trace2)
                    ),
                    ui.button("Choose", enabled = !isLive && idle) {
                        dialogs.chooseProfile(model.profiles, "Choose a tunnel") { dispatch(DesktopAction.SelectProfile(it.id)) }
                    }
                ))
            )
        }
        val recommendation = model.suggestedDns?.let {
            ui.box(ui.split(
                ui.column(ui.legend("Recommended DNS"), ui.label(it.name, ui.subtitle),
                    ui.label("${it.endpoint} · ${metric(it.latencyMs, "ms")}", ui.monoSmall)),
                ui.button("Use DNS", enabled = idle && model.preferredDns != it.endpoint) {
                    dispatch(DesktopAction.ApplyDns(it.endpoint))
                }
            ))
        }
        val networkOptimizer = ui.column(*listOfNotNull(
            ui.section("Network optimizer", "Measure first, then choose a route"),
            ui.button("Analyze network", enabled = idle) { dispatch(DesktopAction.AnalyzeNetwork) },
            model.optimizer?.let { measurement(it, latencyLabel = "Average connection") },
            recommendation
        ).toTypedArray())
        return twoColumns(
            ui.column(instrument, connectAction, networkOptimizer, gap = DesktopSpace.md),
            ui.column(
                ui.section("Session", "Starts when a tunnel comes up"),
                session
            )
        )
    }

    fun tunnels(): JComponent {
        val controls = ui.grid(
            ui.button("New tunnel", primary = true, enabled = idle) { dialogs.editProfile() },
            ui.button("Import file", enabled = idle) {
                dialogs.openConfig { name, text -> dispatch(DesktopAction.ImportProfiles(text, name)) }
            }
        )
        val saved = model.profiles.map(::profile)
        val profileList = ui.column(
            ui.section("Saved", if (saved.size == 1) "1 profile" else tr("%s profiles", saved.size)),
            controls,
            *saved.ifEmpty { listOf(ui.notice("Saved tunnel profiles will appear here.")) }.toTypedArray(),
            gap = DesktopSpace.md
        )
        val subscription = ui.field(drafts.subscription ?: model.subscriptionUrl).apply {
            name = "subscription-url"
            onEdit { drafts.subscription = it }
            isEnabled = idle
        }
        val setup = ui.column(
            ui.section("Provisioning"),
            ui.grid(
                ui.button("Self-hosted setup", enabled = idle) { dialogs.enroll() },
                ui.button("WARP setup", enabled = idle) { dialogs.createWarp() }
            ),
            ui.spacer(DesktopSpace.sm),
            ui.section("WireGuard endpoint scan", "Enter an endpoint per line. IPv6 endpoints use [address]:port."),
            editArea("Test endpoints", "endpoint-draft", drafts.endpoints, rows = 3) { drafts.endpoints = it },
            ui.grid(
                ui.button("Scan endpoints", enabled = canTestProfiles && selected != null) {
                    dispatch(DesktopAction.ScanEndpoints(drafts.endpoints))
                },
                ui.button("Use best", enabled = canTestProfiles && model.endpointTests.any { it.latencyMs != null }) {
                    model.endpointTests.filter { it.latencyMs != null }.minByOrNull { it.latencyMs!! }?.let {
                        dispatch(DesktopAction.UseEndpoint(it.endpoint.ifBlank { it.name }))
                    }
                }
            ),
            *model.endpointTests.map { measurement(it, latencyLabel = "HTTPS delay") }.toTypedArray(),
            ui.spacer(DesktopSpace.sm),
            ui.section("Subscription", "Your own server list"),
            ui.legend("Subscription URL"),
            subscription,
            ui.grid(
                ui.button("Load list", enabled = idle) { dispatch(DesktopAction.LoadSubscription(subscription.text.trim())) },
                ui.button("Rank by ping", enabled = canTestProfiles && model.subscription.isNotEmpty()) {
                    dispatch(DesktopAction.RankSubscription)
                }
            ),
            *listOfNotNull(
                ui.button("Add all profiles", enabled = idle) { dispatch(DesktopAction.AddAllSubscriptionProfiles) }
                    .takeIf { model.subscription.any(DesktopMeasurement::canAdd) }
            ).toTypedArray(),
            *model.subscription.map { item ->
                measurement(item, extra = ui.button("Add profile", enabled = idle) {
                    dispatch(DesktopAction.AddSubscriptionProfile(item.id))
                }.takeIf { item.canAdd })
            }.toTypedArray()
        )
        return twoColumns(profileList, setup)
    }

    private fun profile(profile: DesktopProfile): JComponent {
        val current = profile.id == model.selectedId
        val active = profile.id == model.activeId && model.phase.isLive
        val profileStatus = when {
            active -> "Connected"
            current -> "Selected"
            else -> null
        }
        val title = ui.column(
            ui.label(profile.name, ui.subtitle),
            ui.label(profile.endpoint.ifBlank { "No endpoint" }, ui.monoSmall, ui.trace2),
            gap = DesktopSpace.xs
        )
        val header = if (profileStatus == null) title else ui.split(title, ui.legend(profileStatus, ui.trace))
        val actions = arrayListOf(
            ui.button(if (current) "Selected" else "Select", enabled = idle && !active && !current) {
                dispatch(DesktopAction.SelectProfile(profile.id))
            },
            ui.button("Edit", enabled = idle && !active) { dialogs.editProfile(profile) },
            ui.button("Delete", enabled = idle && !active) { dialogs.deleteProfile(profile) }
        )
        val xray = profile.kind.equals("Xray", ignoreCase = true)
        val export = if (!xray) {
            ui.button("Export config") { dialogs.export(profile) }
        } else ui.button("Copy config") { dialogs.copy(profile.config) }
        val routing = if (profile.fullTunnel) "All traffic" else "Split by AllowedIPs"
        val relay = model.relays[profile.id]
        val relayRow = if (xray) null else ui.column(
            ui.label(relay?.let {
                tr("Relay %s · next connection: %s", it.address, tr(it.preferred))
            } ?: tr("No relay · connects directly"), ui.small, ui.trace2),
            ui.grid(*listOfNotNull(
                ui.button(if (relay == null) "Add relay" else "Edit relay", enabled = idle && !active) {
                    dialogs.editRelay(profile, relay?.address.orEmpty())
                },
                relay?.let {
                    ui.button("Test direct vs relay", enabled = canTestProfiles) { dispatch(DesktopAction.TestPaths(profile.id)) }
                }
            ).toTypedArray()),
            gap = DesktopSpace.xs
        )
        return ui.box(ui.column(*listOfNotNull(
            header,
            ui.label("${profile.kind} · ${tr(routing)}", ui.small, ui.trace3),
            ui.grid(*actions.toTypedArray()),
            export,
            relayRow
        ).toTypedArray(), gap = DesktopSpace.sm))
    }

    fun network(tab: DesktopNetworkTab): JComponent = when (tab) {
        DesktopNetworkTab.DNS -> dns()
        DesktopNetworkTab.GAMES -> games()
    }

    private fun dns(): JComponent = desktopDnsPage(ui, model, drafts, dialogs, dispatch)

    private fun games(): JComponent {
        val search = ui.field(drafts.gameSearch).apply { name = "game-search" }
        val list = DesktopScrollContent().apply { isOpaque = false }
        val installedCount = model.games.count(DesktopGame::installed)
        fun updateMatches() {
            val keyword = search.text.trim()
            val matching = model.games.filter { game ->
                (!drafts.installedOnly || game.installed) &&
                    (keyword.isEmpty() || game.title.contains(keyword, ignoreCase = true) ||
                        game.detail.contains(keyword, ignoreCase = true))
            }
            val rows = matching.map(::game)
            list.removeAll()
            list.add(ui.column(*rows.ifEmpty {
                listOf(ui.notice(when {
                    drafts.installedOnly && !model.gamesScanned -> "Scan this PC to find installed games."
                    drafts.installedOnly && installedCount == 0 -> "No installed games were found on this PC."
                    model.games.isEmpty() -> "Scan this PC or update the game catalog."
                    else -> "No games match your search."
                }))
            }.toTypedArray()), BorderLayout.NORTH)
            list.revalidate()
            list.repaint()
        }
        val gameList = ui.scroll(list, height = 300).apply { name = "game-browser" }
        val previousScroll = drafts.gameScrollPosition
        SwingUtilities.invokeLater {
            if (!gameList.isShowing) return@invokeLater
            gameList.verticalScrollBar.value = previousScroll
            gameList.verticalScrollBar.addAdjustmentListener { drafts.gameScrollPosition = it.value }
        }
        fun searchFromTop() {
            updateMatches()
            gameList.verticalScrollBar.value = 0
            drafts.gameScrollPosition = 0
        }
        search.onEdit {
            drafts.gameSearch = it
            searchFromTop()
        }
        updateMatches()
        val catalog = ui.field(drafts.catalog ?: model.catalogUrl).apply {
            name = "catalog-url"
            onEdit { drafts.catalog = it }
            isEnabled = idle
        }
        val browser = ui.column(
            ui.section("Games", "Discover installed titles and compare server latency"),
            ui.grid(
                ui.button("Scan for games", primary = true, enabled = idle) {
                    drafts.installedOnly = true
                    searchFromTop()
                    dispatch(DesktopAction.DiscoverGames)
                },
                ui.toggle(if (model.gamesScanned) tr("Installed only (%s)", installedCount) else "Installed only", drafts.installedOnly) {
                    drafts.installedOnly = it
                    searchFromTop()
                }
            ),
            ui.legend("Search games"),
            search,
            if (model.gamesScanned) ui.label(tr("%s installed games · %s titles", installedCount, model.games.size), ui.small, ui.trace2)
            else ui.label("Installed games have not been scanned yet", ui.small, ui.trace2),
            gameList
        )
        val results = ui.column(
            ui.section("Game results", "HTTPS connection time to publisher endpoints"),
            *model.gameTests.map { measurement(it, latencyLabel = "HTTPS delay", extra = copyButton(it)) }
                .ifEmpty { listOf(ui.notice("Choose Test latency or Compare routes on a game to see its results.")) }.toTypedArray(),
            ui.spacer(DesktopSpace.sm),
            ui.section("Catalog settings"),
            ui.legend("Catalog URL"),
            catalog,
            ui.button("Update catalog", enabled = idle) { dispatch(DesktopAction.UpdateCatalog(catalog.text.trim())) }
        )
        return twoColumns(browser, results)
    }

    private fun game(game: DesktopGame): JComponent {
        val group = ui.column(
            ui.legend(if (game.installed) "Installed" else "Catalog"),
            ui.resultText(game.title, ui.subtitle, ui.trace),
            *listOfNotNull(game.detail.takeIf(String::isNotBlank)?.let { ui.resultText(it) }).toTypedArray(),
            if (game.canTest) ui.grid(
                ui.button("Test latency", enabled = idle) { dispatch(DesktopAction.TestGame(game.id)) },
                ui.button("Compare routes", enabled = idle) { dispatch(DesktopAction.CompareGame(game.id)) }
            ) else ui.label("No catalog test endpoint", ui.small, ui.trace2),
            *listOfNotNull(game.canTest.takeIf { it }?.let {
                val following = model.pingTarget == game.title
                ui.button(if (following) "Live ping follows this game" else "Follow in match", enabled = !following) {
                    dispatch(DesktopAction.FollowGame(game.id))
                }
            }).toTypedArray()
        )
        return ui.box(group)
    }

    /** Console SharePoint: the tunnel shared to a console through one of this PC's adapters. */
    private fun consoleSharing(): JComponent {
        val status = when (model.shareStatus) {
            null -> if (model.shareAdapter == null) "Off" else tr("Applies on the next connection through %s", model.shareAdapter)
            "on" -> tr("Sharing through %s", model.shareAdapter.orEmpty())
            else -> model.shareStatus
        }
        val rows = model.shareAdapters.map { adapter ->
            val selected = adapter.label == model.shareAdapter
            ui.split(
                ui.column(
                    ui.label(adapter.label, ui.body, translate = false),
                    ui.label(adapter.value, ui.small, ui.trace2, translate = false),
                    gap = DesktopSpace.xs
                ),
                ui.button(if (selected) "Stop sharing" else "Share here", primary = !selected, enabled = idle) {
                    dispatch(DesktopAction.ShareThrough(adapter.label.takeUnless { selected }))
                }
            )
        }
        val help = if (DesktopPlatform.linux)
            "On the console, set a manual IP address in that adapter's network, with this PC's address as gateway and 1.1.1.1 as DNS."
        else "Connect the console by cable to an adapter, or turn on Mobile hotspot and choose its adapter. The console gets an address automatically. This replaces any other Internet Connection Sharing on this PC."
        val proxyInfo = model.lanProxyInfo
        val proxyRows = when {
            proxyInfo?.error != null -> listOf(ui.label(proxyInfo.error, ui.small, ui.warn))
            proxyInfo != null -> listOf(
                ui.dataRow("Proxy server", proxyInfo.addresses.joinToString(", ").ifEmpty { "—" }),
                ui.dataRow("Port", proxyInfo.port.toString()),
                ui.dataRow("Devices using it", proxyInfo.clients.toString())
            )
            model.lanProxy -> listOf(ui.label("Starts when a tunnel connects.", ui.small, ui.trace2))
            else -> emptyList()
        }
        val lanProxy = ui.box(ui.column(
            ui.toggle("LAN proxy for PlayStation and PCs", model.lanProxy) { dispatch(DesktopAction.LanProxy(it)) },
            ui.resultText("An HTTP proxy only devices on your local network can use. Set it on the PlayStation or another PC; Windows may ask to allow WhiteGame through the firewall. TCP only: game traffic over UDP needs the sharing above."),
            *proxyRows.toTypedArray()
        ))
        return ui.column(
            ui.section("Share with console", "Xbox, PlayStation and Switch, including game traffic"),
            ui.label(status, ui.small, if (model.shareStatus != null && model.shareStatus != "on") ui.warn else ui.trace2),
            ui.box(ui.column(*rows.flatMapIndexed { index, row -> if (index == 0) listOf(row) else listOf(ui.hairline(), row) }
                .ifEmpty { listOf(ui.label("No other network adapters found", ui.small, ui.trace2)) }.toTypedArray())),
            ui.button("Refresh adapters", enabled = idle) { dispatch(DesktopAction.RefreshShareAdapters) },
            ui.resultText(help),
            lanProxy
        )
    }

    fun settings(): JComponent {
        val isLive = model.phase.isLive
        val behaviour = ui.column(
            ui.section("Connection", "Applies to the next connection"),
            ui.box(ui.column(*listOfNotNull(
                ui.toggle("Switch on timeout", model.failover) { dispatch(DesktopAction.Failover(it)) },
                ui.resultText("Moves to the next fastest saved tunnel the moment the current one times out or stops answering"),
                ui.hairline(),
                ui.toggle("Competitive mode", model.competitive) { dispatch(DesktopAction.Competitive(it)) },
                ui.resultText("Faster drop detection and a 15 s keepalive for WireGuard tunnels"),
                ui.hairline(),
                ui.toggle("Auto-reconnect", model.autoReconnect) { dispatch(DesktopAction.AutoReconnect(it)) },
                ui.hairline().takeUnless { DesktopPlatform.linux },
                ui.toggle("Kill switch", model.killSwitch, enabled = !isLive && idle) { dispatch(DesktopAction.KillSwitch(it)) }
                    .takeUnless { DesktopPlatform.linux }
            ).toTypedArray())),
            *listOfNotNull(
                ui.notice("WireGuard and AmneziaWG use the installed Linux tunnel tools.").takeIf { DesktopPlatform.linux }
            ).toTypedArray(),
            ui.spacer(DesktopSpace.sm),
            consoleSharing(),
            ui.spacer(DesktopSpace.sm),
            ui.section("Engines"),
            if (model.engines.isEmpty()) ui.notice("Checking the installed tunnel engines…") else deviceDetails(model.engines)
        )
        val rows = model.log.map { entry ->
            val level = when (entry.level) {
                LogLevel.INFO -> "Info" to ui.accent
                LogLevel.WARN -> "Switch" to ui.warn
                LogLevel.ERROR -> "Error" to ui.bad
            }
            ui.column(
                ui.split(ui.legend(level.first, level.second), ui.label(EventLog.time(entry.at), ui.monoSmall, ui.trace3)),
                ui.resultText(entry.text, ui.small, ui.trace),
                gap = DesktopSpace.xs
            )
        }
        val log = ui.column(
            ui.section("Log", "Connections, drops, switches and DNS changes since the app opened"),
            ui.grid(
                ui.button("Copy log", enabled = rows.isNotEmpty()) { dialogs.copy(EventLog.export()) },
                ui.button("Clear", enabled = rows.isNotEmpty()) { dispatch(DesktopAction.ClearLog) }
            ),
            if (rows.isEmpty()) ui.notice("Connect a tunnel or apply a DNS and events appear here.")
            else ui.box(ui.column(*rows.flatMapIndexed { index, row ->
                if (index == 0) listOf(row) else listOf(ui.hairline(), row)
            }.toTypedArray()))
        )
        return twoColumns(behaviour, log)
    }

    private fun deviceDetails(rows: List<DesktopField>) = ui.box(ui.column(
        *rows.flatMapIndexed { index, row ->
            val field = ui.column(ui.legend(row.label), ui.resultText(row.value, ui.mono, ui.trace), gap = DesktopSpace.xs)
            if (index == 0) listOf(field) else listOf(ui.hairline(), field)
        }.toTypedArray()
    ))

    private fun measurement(
        result: DesktopMeasurement,
        latencyLabel: String = "HTTPS ping",
        extra: JComponent? = null
    ): JComponent {
        val missing = if (result.status == "Measuring") "Pending" else "Unavailable"
        val fields = buildList {
            add(DesktopField(latencyLabel, measurementValue(result.latencyMs, "ms", missing)))
            if (result.downloadMbps != null || result.uploadMbps != null) {
                add(DesktopField("Download", measurementValue(result.downloadMbps, "Mbps", missing)))
                add(DesktopField("Upload", measurementValue(result.uploadMbps, "Mbps", missing)))
            }
            if (result.jitterMs != null) add(DesktopField("Jitter", measurementValue(result.jitterMs, "ms", missing)))
            if (result.lossPercent != null) add(DesktopField("Failed probes", measurementValue(result.lossPercent, "%")))
        }
        val name = ui.resultText(result.name, ui.subtitle, ui.trace)
        val headline = if (result.status.isBlank()) name else ui.column(name, ui.resultText(result.status), gap = DesktopSpace.xs)
        val subtitle = listOf(result.protocol, result.endpoint.takeUnless { it == result.name }.orEmpty())
            .filter(String::isNotBlank).joinToString(" · ")
        return ui.box(ui.column(*listOfNotNull(
            headline,
            subtitle.takeIf(String::isNotBlank)?.let { ui.resultText(it, ui.monoSmall) },
            ui.table(fields),
            result.detail.takeIf(String::isNotBlank)?.let { ui.resultText(it) },
            extra
        ).toTypedArray()))
    }

    private fun copyButton(result: DesktopMeasurement) = ui.button("Copy report") { dialogs.copy(asText(result)) }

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

    private fun editArea(
        label: String,
        fieldId: String,
        value: String,
        rows: Int,
        onChange: (String) -> Unit
    ): JComponent {
        val editor = ui.editor(value, rows).apply {
            name = fieldId
            isEnabled = idle
            onEdit(onChange)
        }
        return ui.column(ui.legend(label), ui.scroll(editor, height = (rows + 1) * DesktopSpace.lg))
    }

    private fun twoColumns(left: JComponent, right: JComponent) = ui.grid(
        JPanel(BorderLayout()).apply { isOpaque = false; add(left, BorderLayout.NORTH) },
        JPanel(BorderLayout()).apply { isOpaque = false; add(right, BorderLayout.NORTH) },
        gap = DesktopSpace.xl
    )

    private fun metric(value: Double?, unit: String): String = measurementValue(value, unit)
}

/** Wrap result text at the minimum desktop column width and scroll longer diagnostic messages. */
internal fun DesktopStyle.resultText(value: String, font: Font = small, foreground: Color = trace2): JComponent {
    val text = paragraph(value, rows = 0, foreground = foreground).apply {
        this.font = font
        columns = 0
        setSize(300, Short.MAX_VALUE.toInt())
    }
    val lineHeight = text.getFontMetrics(font).height
    if (value.length < 400) return text
    // Long diagnostics scroll after four lines; the box is only as tall as the text at its real width.
    return object : javax.swing.JScrollPane(text) {
        override fun getPreferredSize() = Dimension(super.getPreferredSize().width, minOf(text.preferredSize.height, lineHeight * 4))
        override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
    }.apply {
        border = javax.swing.border.EmptyBorder(0, 0, 0, 0)
        isOpaque = false
        viewport.isOpaque = false
        text.isFocusable = true
        horizontalScrollBarPolicy = javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
}

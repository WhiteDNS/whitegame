package com.whitegame.desktop

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whitegame.app.i18n.Language
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.tr
import kotlinx.coroutines.delay
import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.SwingUtilities

internal enum class DesktopPage(val label: String) {
    CONNECT("Connect"), TUNNELS("Tunnels"), NETWORK("Network"), SETTINGS("Settings")
}

internal enum class DesktopNetworkTab(val label: String) {
    DNS("DNS"), GAMES("Games")
}

internal class DesktopNavigation {
    data class Location(val page: DesktopPage, val tab: DesktopNetworkTab, val scrollPosition: Int = 0)

    private val history = ArrayDeque<Location>()
    var current = Location(DesktopPage.CONNECT, DesktopNetworkTab.DNS)
        private set
    val canGoBack get() = history.isNotEmpty()

    fun open(page: DesktopPage, tab: DesktopNetworkTab, scrollPosition: Int): Boolean {
        if (page == current.page && tab == current.tab) return false
        history.addLast(current.copy(scrollPosition = scrollPosition))
        current = Location(page, tab)
        return true
    }

    fun goBack(): Boolean {
        current = history.removeLastOrNull() ?: return false
        return true
    }
}

/** Text typed into pages, kept while the user moves between them. */
internal class DesktopDrafts {
    var dnsSearch = ""
    var extraResolverIps = ""
    var dnsResolverId: String? = null
    var dnsResultsOnly = false
    var endpoints = ""
    var subscription: String? = null
    var catalog: String? = null
    var gameSearch = ""
    var installedOnly = false
    var manualDns = ""
}

internal fun uptime(connectedSince: Long?, now: Long = System.currentTimeMillis()): String {
    if (connectedSince == null) return "—"
    val seconds = ((now - connectedSince) / 1000).coerceAtLeast(0)
    return "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
}

/** Navigation, drafts and dialogs for one window; independent of AWT so tests can drive it. */
internal class ShellState(val dispatch: (DesktopAction) -> Unit) {
    private val navigation = DesktopNavigation()
    var location by mutableStateOf(navigation.current)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    val drafts = DesktopDrafts()
    val dialogs = DialogHost(dispatch)
    var scroll = ScrollState(0)

    fun navigate(page: DesktopPage, tab: DesktopNetworkTab = location.tab) {
        if (navigation.open(page, tab, scroll.value)) sync()
    }

    fun goBack() {
        if (navigation.goBack()) sync()
    }

    private fun sync() {
        location = navigation.current
        canGoBack = navigation.canGoBack
    }

    fun connectEnabled(state: DesktopState): Boolean = state.busy == null && state.phase != DesktopPhase.CONNECTING &&
        state.phase != DesktopPhase.DISCONNECTING &&
        (state.phase.isLive || state.recoveryRequired || state.profiles.any { it.id == state.selectedId })

    fun toggleConnection(state: DesktopState) {
        if (!connectEnabled(state)) return
        dispatch(if (state.phase.isLive || state.recoveryRequired) DesktopAction.Disconnect else DesktopAction.Connect)
    }

    /** Esc closes a dialog or goes back; Alt+Left goes back; Ctrl+Enter connects or disconnects. */
    fun onKey(event: KeyEvent, state: DesktopState): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when {
            event.key == Key.Escape && dialogs.stack.isNotEmpty() -> { dialogs.close(); true }
            event.key == Key.Escape || (event.isAltPressed && event.key == Key.DirectionLeft) -> { goBack(); true }
            event.isCtrlPressed && event.key == Key.Enter && dialogs.stack.isEmpty() -> { toggleConnection(state); true }
            else -> false
        }
    }
}

/** The desktop window. The controller drives it with [render]; everything else is Compose. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal class DesktopUi(actions: DesktopActions) {
    private var state by mutableStateOf(DesktopState())
    private val shell = ShellState(actions::dispatch)
    private val window = ComposeWindow().apply {
        title = "WhiteGame"
        javaClass.getResource("/logo_bw.png")?.let { iconImage = javax.swing.ImageIcon(it).image }
        minimumSize = Dimension(1060, 680)
        size = Dimension(1320, 820)
        setLocationRelativeTo(null)
        defaultCloseOperation = javax.swing.WindowConstants.DO_NOTHING_ON_CLOSE
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                // With a tray icon, closing keeps the tunnel and live ping running; Quit lives in the tray menu.
                if (tray.available) {
                    isVisible = false
                    tray.announceHidden()
                } else actions.dispatch(DesktopAction.Close)
            }
        })
        setContent(onPreviewKeyEvent = { shell.onKey(it, this@DesktopUi.state) }) { DesktopRoot(this@DesktopUi.state, shell) }
    }
    private val tray = DesktopTray(actions) { SwingUtilities.invokeLater(::bringToFront) }

    init {
        shell.dialogs.frame = window
    }

    fun bringToFront() {
        isVisible = true
        if (window.extendedState and java.awt.Frame.ICONIFIED != 0) window.extendedState = window.extendedState and java.awt.Frame.ICONIFIED.inv()
        window.toFront()
        window.requestFocus()
    }

    var isVisible: Boolean
        get() = window.isVisible
        set(value) {
            window.isVisible = value
            // The native frame exists only once the window is shown.
            if (value) WindowsTitleBar.apply(window, state.dark)
        }

    /** Background engine callbacks can call this method directly. */
    fun render(update: DesktopState) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { render(update) }
            return
        }
        if (update.dark != state.dark) WindowsTitleBar.apply(window, update.dark)
        state = update
        tray.render(update)
        // Keep the route probe visible without switching back to the main window.
        val title = update.pingStats?.takeIf { update.phase == DesktopPhase.CONNECTED }
            ?.let { tr("WhiteGame · %s", tr("Route probe · %s", it.summary())) } ?: tr("WhiteGame")
        if (window.title != title) window.title = title
    }

    fun dispose() {
        tray.remove()
        window.dispose()
    }
}

@Composable
internal fun DesktopRoot(state: DesktopState, shell: ShellState) {
    // Text is translated while composing, so a language switch must rebuild the whole tree, direction included.
    key(state.language) { DesktopTree(state, shell) }
}

@Composable
private fun DesktopTree(state: DesktopState, shell: ShellState) {
    UiTheme(state.dark) {
        Box(Modifier.fillMaxSize().background(ui.background)) {
            Column(Modifier.fillMaxSize()) {
                TopBar(state, shell)
                BusyBanner(state, shell)
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                    // Narrow windows trade the sidebar labels and some panel width for page content.
                    val rail = maxWidth < 1240.dp
                    val panel = if (maxWidth < 1160.dp) 280.dp else 320.dp
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Sidebar(shell, rail)
                        PageArea(state, shell, Modifier.weight(1f))
                        ConnectPanel(state, shell, panel)
                    }
                }
                StatusBar(state)
            }
            NoticeToast(state)
            DialogLayer(shell.dialogs, state)
        }
    }
}

// ---------------------------------------------------------------- chrome

@Composable
private fun TopBar(state: DesktopState, shell: ShellState) {
    val colors = ui
    Row(
        Modifier.fillMaxWidth().height(56.dp).background(Brush.verticalGradient(listOf(colors.cardTop, colors.card)))
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Image(painterResource("logo_bw.png"), null, Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)))
        UiText("WhiteGame", UiType.bodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold), translate = false)
        Spacer(Modifier.weight(1f))
        // Each language named in its own script, so someone who cannot read the current one still finds theirs.
        val languages = listOf(Language.ENGLISH, Language.PERSIAN)
        Segmented(listOf("EN", "فا"), languages.indexOf(Tr.language).coerceAtLeast(0)) { index ->
            if (languages[index] != Tr.language) shell.dispatch(DesktopAction.SetLanguage(languages[index]))
        }
        IconButton(if (state.dark) Glyph.Sun else Glyph.Moon, if (state.dark) "Switch to light mode" else "Switch to dark mode",
            { shell.dispatch(DesktopAction.Theme(!state.dark)) }, kind = ButtonKind.Outline)
    }
    Divider()
}

@Composable
private fun BusyBanner(state: DesktopState, shell: ShellState) {
    val busy = state.busy ?: return
    Row(
        Modifier.fillMaxWidth().background(ui.primary.copy(alpha = 0.08f)).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spinner(ui.primary)
        UiText(busy, UiType.small, ui.foreground, Modifier.weight(1f), maxLines = 1)
        UiButton("Stop", { shell.dispatch(DesktopAction.Stop) }, size = ButtonSize.Small)
    }
    Divider()
}

@Composable
private fun Spinner(color: Color) {
    val turn by rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)))
    Canvas(Modifier.size(16.dp).rotate(turn)) {
        drawArc(color, 0f, 270f, false, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** The latest notice as a toast; it fades on its own and a new notice replaces it. */
@Composable
private fun NoticeToast(state: DesktopState) {
    var dismissed by remember { mutableStateOf<String?>(null) }
    val notice = state.notice.takeIf { it.isNotBlank() && it != dismissed && state.busy == null } ?: return
    LaunchedEffect(notice) { delay(7000); dismissed = notice }
    Box(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, bottom = 52.dp), contentAlignment = Alignment.BottomEnd) {
        Row(
            Modifier.widthIn(max = 420.dp).surface(ui).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top
        ) {
            UiIcon(Glyph.Check, ui.primary)
            UiText(notice, UiType.small, modifier = Modifier.weight(1f, fill = false))
            IconButton(Glyph.Close, "Close", { dismissed = notice })
        }
    }
}

@Composable
private fun StatusBar(state: DesktopState) {
    Divider()
    Row(
        Modifier.fillMaxWidth().height(34.dp).background(ui.sidebarFoot).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        val version = DesktopUi::class.java.`package`?.implementationVersion
        UiText(listOfNotNull("WhiteGame", version).joinToString(" "), UiType.caption, ui.mutedForeground, translate = false)
        UiText("·", UiType.caption, ui.mutedForeground, translate = false)
        UiText(state.engineSummary.ifBlank { "WireGuard | AmneziaWG | Xray" }, UiType.mono.copy(fontSize = 11.5.sp), ui.mutedForeground,
            monospace = true, translate = false)
        UiText("·", UiType.caption, ui.mutedForeground, translate = false)
        UiText(DesktopPlatform.name, UiType.caption, ui.mutedForeground, translate = false)
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(7.dp).clip(CircleShape).background(phaseColor(state.phase)))
        UiText(state.connectionLabel, UiType.caption, ui.mutedForeground)
    }
}

// ---------------------------------------------------------------- navigation

private data class NavItem(val label: String, val glyph: Glyph, val page: DesktopPage, val tab: DesktopNetworkTab? = null)

private val navigation = listOf(
    "Connection" to listOf(NavItem("Status", Glyph.Activity, DesktopPage.CONNECT), NavItem("Tunnels", Glyph.Layers, DesktopPage.TUNNELS)),
    "Network" to listOf(
        NavItem("DNS", Glyph.Globe, DesktopPage.NETWORK, DesktopNetworkTab.DNS),
        NavItem("Games", Glyph.Gamepad, DesktopPage.NETWORK, DesktopNetworkTab.GAMES)
    ),
    "System" to listOf(NavItem("Settings", Glyph.Settings, DesktopPage.SETTINGS)),
)

@Composable
private fun Sidebar(shell: ShellState, rail: Boolean) {
    Column(
        Modifier.width(if (rail) 64.dp else 220.dp).fillMaxHeight().clip(RoundedCornerShape(UiShape.lg)).background(ui.sidebar)
            .border(1.dp, ui.border, RoundedCornerShape(UiShape.lg)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        navigation.forEachIndexed { index, (section, items) ->
            if (rail) {
                if (index > 0) Divider(Modifier.padding(vertical = 8.dp))
            } else Legend(section, modifier = Modifier.padding(start = 10.dp, top = 12.dp, bottom = 6.dp))
            items.forEach { item ->
                val location = shell.location
                val active = location.page == item.page && (item.tab == null || location.tab == item.tab)
                NavRow(item, active, rail) { shell.navigate(item.page, item.tab ?: location.tab) }
            }
        }
    }
}

@Composable
private fun NavRow(item: NavItem, active: Boolean, rail: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val colors = ui
    Row(
        Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(UiShape.md))
            .background(when { active -> colors.primary.copy(alpha = 0.12f); hovered -> colors.muted; else -> Color.Transparent })
            .hoverable(interaction)
            .clickable(interaction, null, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = tr(item.label) }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (rail) Arrangement.Center else Arrangement.spacedBy(10.dp)
    ) {
        UiIcon(item.glyph, if (active) colors.primary else colors.mutedForeground, if (rail) 18.dp else 16.dp)
        if (!rail) UiText(item.label, if (active) UiType.bodyStrong else UiType.body, if (active) colors.primary else colors.foreground.copy(alpha = 0.85f))
    }
}

@Composable
private fun PageArea(state: DesktopState, shell: ShellState, modifier: Modifier) {
    val location = shell.location
    key(location) {
        val scroll = remember { ScrollState(location.scrollPosition) }
        shell.scroll = scroll
        Box(modifier.fillMaxHeight().clip(RoundedCornerShape(UiShape.lg)).background(ui.background)
            .border(1.dp, ui.border, RoundedCornerShape(UiShape.lg))) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 28.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                val page = PageContext(state, shell.dispatch, shell.dialogs, shell.drafts, shell::navigate)
                Column(Modifier.widthIn(max = 1240.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when (location.page) {
                        DesktopPage.CONNECT -> StatusPage(page)
                        DesktopPage.TUNNELS -> TunnelsPage(page)
                        DesktopPage.NETWORK -> if (location.tab == DesktopNetworkTab.DNS) DnsPage(page) else GamesPage(page)
                        DesktopPage.SETTINGS -> SettingsPage(page)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- connect panel

@Composable
private fun ConnectPanel(state: DesktopState, shell: ShellState, width: Dp) {
    val colors = ui
    val isLive = state.phase.isLive
    val selected = state.profiles.firstOrNull { it.id == state.selectedId }
    val enabled = shell.connectEnabled(state)
    BoxWithConstraints(Modifier.width(width).fillMaxHeight().surface(colors).padding(20.dp)) {
    // A short window shrinks the orb and drops the shortcut hint before anything overlaps.
    val short = maxHeight < 600.dp
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (short) 10.dp else 14.dp)
    ) {
        Spacer(Modifier.weight(1f))
        ConnectOrb(state.phase, enabled, if (short) 168.dp else 232.dp) { shell.toggleConnection(state) }
        UiText(when (state.phase) {
            DesktopPhase.CONNECTED -> state.connectionLabel
            DesktopPhase.CONNECTING -> "Connecting…"
            DesktopPhase.RECONNECTING -> "Reconnecting"
            DesktopPhase.DISCONNECTING -> "Disconnecting…"
            DesktopPhase.FAILED -> "Connection failed"
            DesktopPhase.DISCONNECTED -> "Ready when you are"
        }, UiType.pageTitle.copy(fontSize = 22.sp))
        if (state.phase == DesktopPhase.CONNECTED) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                UiText(measurementValue(state.latencyHistory.lastOrNull(), "").trim().ifEmpty { "—" }, UiType.readout, translate = false)
                UiText("ms", UiType.body, colors.mutedForeground, Modifier.padding(bottom = 6.dp), translate = false)
            }
            UiText(listOfNotNull(state.pingProbe?.let { tr("Route probe · %s", it) }, state.routeCheck?.let { tr(it) }).joinToString(" · "),
                UiType.caption, colors.mutedForeground, translate = false)
            if (state.activeConnectionMode.usesTun) {
                if (state.cloudflareBypassesTunnel) {
                    UiText("Windows routes the IPv4 check outside the tunnel.", UiType.small, ui.warning,
                        align = androidx.compose.ui.text.style.TextAlign.Center)
                } else if (state.showsObservedIp) state.exit?.let { ExitLine(it, "Public IP via the device route") }
            } else if (state.showsProxyIp) state.proxyExit?.let { ExitLine(it, "Public IP via the local proxy") }
        } else UiText(state.connectionMessage, UiType.small, colors.mutedForeground, maxLines = 3, align = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.weight(1f))
        if (state.profiles.isEmpty() && !state.recoveryRequired) {
            UiButton("Add a tunnel", { shell.navigate(DesktopPage.TUNNELS) }, Modifier.fillMaxWidth(), ButtonKind.Primary, ButtonSize.Large, icon = Glyph.Plus)
        } else {
            Row(
                Modifier.fillMaxWidth().surface(colors, raised = false).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Legend("Tunnel")
                    UiText(selected?.name ?: tr("None selected"), UiType.bodyStrong, translate = false, maxLines = 1)
                    if (selected != null) UiText("${selected.kind} · ${selected.endpoint.ifBlank { tr("No endpoint") }}",
                        UiType.mono.copy(fontSize = 11.5.sp), colors.mutedForeground, translate = false, monospace = true, maxLines = 1)
                }
                UiButton("Choose", {
                    shell.dialogs.show(DialogSpec.ChooseProfile(state.profiles, "Choose a tunnel") { shell.dispatch(DesktopAction.SelectProfile(it.id)) })
                }, enabled = !isLive && state.busy == null, size = ButtonSize.Small)
            }
            UiButton(
                when {
                    state.phase == DesktopPhase.CONNECTING -> "Connecting…"
                    isLive -> "Disconnect"
                    state.phase == DesktopPhase.DISCONNECTING -> "Disconnecting…"
                    state.recoveryRequired -> "Restore network settings"
                    else -> "Connect"
                },
                { shell.toggleConnection(state) }, Modifier.fillMaxWidth(),
                if (isLive) ButtonKind.Outline else ButtonKind.Primary, ButtonSize.Large, enabled, if (isLive) Glyph.Power else Glyph.Zap
            )
            if (!short) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                UiText("or press", UiType.caption, colors.mutedForeground)
                Kbd("Ctrl")
                Kbd("Enter")
            }
        }
    }
    }
}

/** The country and public IP observed by Cloudflare. */
@Composable
private fun ExitLine(exit: com.whitegame.app.network.PublicIp.Exit, label: String) {
    val code = exit.country?.lowercase()
    val hasFlag = remember(code) { code != null && DesktopUi::class.java.getResource("/flags/$code.png") != null }
    val country = remember(code, Tr.language) {
        code?.let { java.util.Locale("", it.uppercase()).getDisplayCountry(java.util.Locale(Tr.language.tag)) }?.takeIf { it.isNotBlank() }
    }
    Column(
        Modifier.padding(top = 6.dp).clip(RoundedCornerShape(UiShape.md)).background(ui.muted.copy(alpha = 0.5f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        UiText(label, UiType.caption, ui.mutedForeground)
        if (country != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasFlag) Image(painterResource("flags/$code.png"), null,
                Modifier.size(22.dp, 16.dp).clip(RoundedCornerShape(3.dp)).border(1.dp, ui.border, RoundedCornerShape(3.dp)))
            UiText(country, UiType.bodyStrong, translate = false, maxLines = 1)
        }
        UiText(exit.ip, UiType.mono.copy(fontSize = 11.5.sp), ui.mutedForeground, monospace = true, translate = false, maxLines = 1)
    }
}

@Composable
private fun Kbd(text: String) {
    val shape = RoundedCornerShape(4.dp)
    Box(Modifier.clip(shape).background(ui.secondary).border(1.dp, ui.border, shape).padding(horizontal = 6.dp, vertical = 1.dp)) {
        UiText(text, UiType.caption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold), translate = false)
    }
}

/** WhiteAesther-style orb: rings around a lit disc with the power mark; it turns while connecting. */
@Composable
private fun ConnectOrb(phase: DesktopPhase, enabled: Boolean, diameter: Dp, onClick: () -> Unit) {
    val colors = ui
    val working = phase == DesktopPhase.CONNECTING || phase == DesktopPhase.RECONNECTING || phase == DesktopPhase.DISCONNECTING
    val connected = phase == DesktopPhase.CONNECTED
    val transition = rememberInfiniteTransition()
    val sweep by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(1150, easing = LinearEasing)))
    val orbit by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(26000, easing = LinearEasing)))
    val breathe by transition.animateFloat(0.36f, 0.72f, infiniteRepeatable(tween(2100), RepeatMode.Reverse))
    val tint = when {
        connected -> colors.primary
        phase == DesktopPhase.FAILED -> colors.destructive
        working -> colors.warning
        else -> colors.mutedForeground
    }
    Box(
        Modifier.size(diameter).clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = tr(if (phase.isLive) "Disconnect" else "Connect") },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val outer = size.minDimension / 2f - 2f
            if (connected) drawCircle(Brush.radialGradient(listOf(colors.primary.copy(alpha = 0.22f * breathe), Color.Transparent), c, outer), outer, c)
            drawCircle(colors.border, outer - 8f, c, style = Stroke(1.5f))
            rotate(orbit, c) {
                drawCircle(colors.mutedForeground.copy(alpha = 0.35f), outer - 22f, c,
                    style = Stroke(1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 12f))))
            }
            val disc = outer - 40f
            drawCircle(Brush.verticalGradient(listOf(colors.cardTop.copy(alpha = 1f), colors.card), c.y - disc, c.y + disc), disc, c)
            drawCircle(if (connected) colors.primary.copy(alpha = 0.6f) else colors.borderStrong, disc, c, style = Stroke(1.5f))
            if (working) drawArc(tint, sweep, 80f, false, Offset(c.x - disc, c.y - disc), Size(disc * 2, disc * 2), style = Stroke(3f, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            UiIcon(Glyph.Power, tint, if (diameter < 200.dp) 34.dp else 40.dp)
            // The small orb has no room for the label; the button below says the same.
            if (diameter >= 200.dp) Legend(if (phase.isLive) "Tap to disconnect" else "Tap to connect", tint)
        }
    }
}

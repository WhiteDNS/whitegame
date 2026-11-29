package com.whitegame.desktop

import com.whitegame.app.i18n.Language
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.tr
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.ImageIcon
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.border.EmptyBorder
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.JTextComponent

internal enum class DesktopPage(val label: String, val icon: DesktopIcon) {
    CONNECT("Connect", DesktopIcon.BOLT), TUNNELS("Tunnels", DesktopIcon.LAYERS),
    NETWORK("Network", DesktopIcon.TREND), SETTINGS("Settings", DesktopIcon.GEAR)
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

internal class DesktopDrafts {
    var dnsSearch = ""
    var extraResolverIps = ""
    var dnsResolverId: String? = null
    var manualDns = ""
    var dnsResultsOnly = false
    var endpoints = ""
    var subscription: String? = null
    var catalog: String? = null
    var gameSearch = ""
    var gameScrollPosition = 0
    var installedOnly = false
}

internal class DesktopWindow(private val actions: DesktopActions) : JFrame("WhiteGame") {
    private var state = DesktopState()
    private val navigation = DesktopNavigation()
    private val page get() = navigation.current.page
    private val networkTab get() = navigation.current.tab
    private val drafts = DesktopDrafts()
    private var view = WindowView(DesktopStyle(state.dark), ::stop)
    private var bodyState: List<Any?>? = null
    private var headerState: List<Any?>? = null
    private var tabState: Pair<DesktopPage, DesktopNetworkTab>? = null
    private var refreshPending = false
    private var uptimeLabel: javax.swing.JLabel? = null
    private var sessionView: ((DesktopState) -> Unit)? = null
    private val clock = Timer(1000) {
        uptimeLabel?.let { label ->
            val time = uptime(state.connectionSince)
            if (label.text != time) label.text = time
        }
    }

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        javaClass.getResource("/logo_bw.png")?.let { iconImage = ImageIcon(it).image }
        minimumSize = Dimension(880, 610)
        size = Dimension(1120, 810)
        setLocationRelativeTo(null)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = actions.dispatch(DesktopAction.Close)
            override fun windowClosed(e: WindowEvent) = clock.stop()
        })
        for (key in listOf("ESCAPE", "alt LEFT")) {
            rootPane.registerKeyboardAction({ goBack() }, KeyStroke.getKeyStroke(key), JComponent.WHEN_IN_FOCUSED_WINDOW)
        }
        contentPane = view.shell
        addWindowListener(object : WindowAdapter() {
            // Start with focus on the window itself, so no control shows a ring until Tab is pressed.
            override fun windowOpened(e: WindowEvent) { view.shell.requestFocusInWindow() }
        })
        clock.start()
        refresh()
    }

    /** Background engine callbacks can call this method directly. */
    fun render(update: DesktopState) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { render(update) }
            return
        }
        state = update
        if (!refreshPending) {
            refreshPending = true
            SwingUtilities.invokeLater {
                refreshPending = false
                refresh()
            }
        }
    }

    private fun refresh(scrollPosition: Int? = null) {
        val body = visibleState()
        val headerKey = listOf(page, navigation.canGoBack)
        val tabs = page to networkTab
        val paletteChanged = view.style.dark != state.dark || view.style.rtl != Tr.isRtl
        val replaceBody = paletteChanged || bodyState != body
        val rebuildChrome = paletteChanged || headerState != headerKey || tabState != tabs
        val oldPosition = scrollPosition ?: view.pane.verticalScrollBar.value
        val focus = if (replaceBody && scrollPosition == null) focusedEditor() else null

        if (paletteChanged) {
            view = WindowView(DesktopStyle(state.dark), ::stop)
            contentPane = view.shell
        }
        val style = view.style
        if (paletteChanged || headerState != headerKey) {
            view.header.replace(style.column(header(style), style.hairline(), gap = DesktopSpace.md))
            headerState = headerKey
        }
        if (paletteChanged || tabState != tabs) {
            val mainTabs = DesktopPage.entries.map { destination ->
                style.railItem(destination.label, destination.icon, page == destination) { navigate(destination) }
            }
            view.navigation.replace(style.rail(*mainTabs.toTypedArray()))
            view.networkTabs.isVisible = page == DesktopPage.NETWORK
            if (view.networkTabs.isVisible) {
                val sections = DesktopNetworkTab.entries.map { section ->
                    style.tab(section.label, networkTab == section) { navigate(DesktopPage.NETWORK, section) }
                }
                // A segmented control sized to its labels, not a bar across the whole window.
                val track = style.box(style.grid(*sections.toTypedArray(), gap = DesktopSpace.xs).apply {
                    border = EmptyBorder(DesktopSpace.xs, DesktopSpace.xs, DesktopSpace.xs, DesktopSpace.xs)
                }, padded = false)
                view.networkTabs.replace(capped(track, 140 * sections.size, style.rtl))
            }
            tabState = tabs
        }
        if (replaceBody) {
            uptimeLabel = null
            sessionView = null
            val pages = DesktopPages(style, state, drafts, actions::dispatch, this)
            view.content.replace(capped(when (page) {
                DesktopPage.CONNECT -> pages.connect(
                    openTunnels = { navigate(DesktopPage.TUNNELS) },
                    observeUptime = { uptimeLabel = it },
                    observeSession = { sessionView = it }
                )
                DesktopPage.TUNNELS -> pages.tunnels()
                DesktopPage.NETWORK -> pages.network(networkTab)
                DesktopPage.SETTINGS -> pages.settings()
            }, MAX_CONTENT_WIDTH, style.rtl), BorderLayout.NORTH)
            bodyState = body
        } else {
            sessionView?.invoke(state)
        }
        val feedbackChanged = view.showFeedback(state.busy, state.notice)
        // The taskbar shows the live ping, so it is readable mid-match without switching windows.
        val windowTitle = state.pingStats?.takeIf { state.phase == DesktopPhase.CONNECTED }
            ?.let { tr("WhiteGame · %s", it.summary()) } ?: tr("WhiteGame")
        if (title != windowTitle) title = windowTitle
        if (replaceBody || rebuildChrome || feedbackChanged || scrollPosition != null) {
            style.orient(view.shell)
            validate()
            if (view.pane.verticalScrollBar.value != oldPosition) view.pane.verticalScrollBar.value = oldPosition
            focus?.let { selection ->
                val replacement = findNamed(view.content, selection.name) as? JTextComponent
                if (replacement?.isEnabled == true) {
                    replacement.requestFocusInWindow()
                    replacement.caret.setDot(selection.mark.coerceAtMost(replacement.document.length))
                    replacement.caret.moveDot(selection.dot.coerceAtMost(replacement.document.length))
                }
            }
        }
    }

    private data class EditorSelection(val name: String, val dot: Int, val mark: Int)

    private fun focusedEditor(): EditorSelection? {
        val field = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner as? JTextComponent
        val name = field?.name ?: return null
        if (!SwingUtilities.isDescendingFrom(field, view.content)) return null
        return EditorSelection(name, field.caret.dot, field.caret.mark)
    }

    private fun stop() = actions.dispatch(DesktopAction.Stop)

    private fun header(style: DesktopStyle): JComponent {
        val (title, subtitle) = when (page) {
            DesktopPage.CONNECT -> "White²" to "WireGuard | AmneziaWG | Xray"
            DesktopPage.TUNNELS -> "Tunnels" to "WireGuard, AmneziaWG and Xray profiles"
            DesktopPage.NETWORK -> "Network" to "Measure the path your games actually take"
            DesktopPage.SETTINGS -> "Settings" to "Connection behaviour, engines and the event log"
        }
        val text = style.column(style.label(title, style.brand), style.label(subtitle, style.small, style.trace2), gap = 2)
        val theme = style.button(if (state.dark) "Light mode" else "Dark mode", compact = true) {
            actions.dispatch(DesktopAction.Theme(!state.dark))
        }.apply {
            val action = tr(if (state.dark) "Switch to light mode" else "Switch to dark mode")
            toolTipText = action
            accessibleContext.accessibleName = action
        }
        val nextLanguage = if (Tr.language == Language.PERSIAN) Language.ENGLISH else Language.PERSIAN
        // Named in its own language, so someone who cannot read the current one still finds it.
        val language = style.button(nextLanguage.nativeName, compact = true) {
            actions.dispatch(DesktopAction.SetLanguage(nextLanguage))
        }.apply {
            toolTipText = if (nextLanguage == Language.PERSIAN) "تغییر زبان به فارسی" else "Switch to English"
            accessibleContext.accessibleName = toolTipText
        }
        // The page subtitle already names the engines, so the toolbar keeps only its actions.
        val switches = style.split(language, theme, gap = DesktopSpace.sm)
        val controls = if (!navigation.canGoBack) switches else style.split(
            style.button("Back", compact = true, action = ::goBack).apply { toolTipText = "Go back (Alt+Left or Esc)" },
            switches, gap = DesktopSpace.sm
        )
        // Toolbar buttons sit on the title's top line instead of stretching to the header's height.
        val toolbar = javax.swing.JPanel(BorderLayout()).apply { isOpaque = false; add(controls, BorderLayout.NORTH) }
        return style.split(text, toolbar)
    }

    private fun navigate(destination: DesktopPage, tab: DesktopNetworkTab = networkTab) {
        val currentScroll = view.pane.verticalScrollBar.value
        if (navigation.open(destination, tab, currentScroll)) refreshNavigation()
    }

    private fun goBack() {
        if (navigation.goBack()) refreshNavigation()
    }

    private fun refreshNavigation() {
        refresh(scrollPosition = navigation.current.scrollPosition)
    }

    private fun visibleState(): List<Any?> {
        val shared = listOf(page, state.busy != null)
        return shared + when (page) {
            DesktopPage.CONNECT -> listOf(
                state.profiles, state.selectedId, state.activeId, state.phase, state.connectionMessage,
                state.preferredDns, state.recoveryRequired, state.optimizer, state.suggestedDns,
                state.pingTarget, state.activePath
            )
            DesktopPage.TUNNELS -> listOf(
                state.profiles, state.selectedId, state.activeId, state.phase, state.endpointTests,
                state.subscription, state.subscriptionUrl, state.relays
            )
            DesktopPage.NETWORK -> listOf(networkTab) + when (networkTab) {
                DesktopNetworkTab.DNS -> listOf(state.resolvers, state.dns, state.preferredDns, state.publicIp)
                DesktopNetworkTab.GAMES -> listOf(state.games, state.gamesScanned, state.gameTests, state.catalogUrl, state.pingTarget)
            }
            DesktopPage.SETTINGS -> listOf(
                state.autoReconnect, state.killSwitch, state.failover, state.competitive,
                state.shareAdapter, state.shareAdapters, state.shareStatus, state.lanProxy, state.lanProxyInfo,
                state.phase, state.engines, state.log
            )
        }
    }

    private fun findNamed(root: Component, id: String): Component? {
        if (root.name == id) return root
        return (root as? Container)?.components?.firstNotNullOfOrNull { findNamed(it, id) }
    }

    private class WindowView(val style: DesktopStyle, onStop: () -> Unit) {
        val header = slot().apply { border = EmptyBorder(DesktopSpace.xl, DesktopSpace.xl, DesktopSpace.md, DesktopSpace.xl) }
        val networkTabs = slot().apply { border = EmptyBorder(0, DesktopSpace.xl, DesktopSpace.md, DesktopSpace.xl) }
        val navigation = slot().apply {
            border = if (style.rtl) EmptyBorder(DesktopSpace.md, 0, DesktopSpace.md, DesktopSpace.md)
            else EmptyBorder(DesktopSpace.md, DesktopSpace.md, DesktopSpace.md, 0)
        }
        val content = DesktopScrollContent().apply {
            isOpaque = false
            border = EmptyBorder(DesktopSpace.xs, DesktopSpace.xl, DesktopSpace.xl, DesktopSpace.xl)
        }
        val pane = style.scroll(content)
        private val message = style.paragraph("", rows = 2, foreground = style.trace)
        private val stop = style.button("Stop", action = onStop)
        private val feedback = slot().apply {
            isVisible = false
            border = EmptyBorder(0, DesktopSpace.edge, DesktopSpace.sm, DesktopSpace.edge)
            add(style.box(style.split(message, stop).apply {
                border = EmptyBorder(DesktopSpace.xs, DesktopSpace.md, DesktopSpace.xs, DesktopSpace.xs)
            }, padded = false), BorderLayout.CENTER)
        }
        val shell = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: java.awt.Graphics) = style.paintBackdrop(g, width, height)
        }.apply {
            background = style.ink
            isFocusable = true
            add(navigation, BorderLayout.LINE_START)
            add(slot().apply {
                add(slot().apply {
                    add(header, BorderLayout.NORTH)
                    add(networkTabs, BorderLayout.CENTER)
                }, BorderLayout.NORTH)
                add(pane, BorderLayout.CENTER)
                add(feedback, BorderLayout.SOUTH)
            }, BorderLayout.CENTER)
        }

        fun showFeedback(busy: String?, notice: String): Boolean {
            val text = listOfNotNull(busy, notice.takeIf(String::isNotBlank)).joinToString("\n") { tr(it) }
            val visible = text.isNotBlank()
            val stoppable = busy != null
            val layoutChanged = feedback.isVisible != visible || stop.isVisible != stoppable
            if (message.text != text) {
                message.text = text
                message.toolTipText = text.takeIf(String::isNotBlank)
            }
            feedback.isVisible = visible
            stop.isVisible = stoppable
            return layoutChanged
        }

        private fun slot() = JPanel(BorderLayout()).apply { isOpaque = false }
    }

}

internal class DesktopScrollContent : JPanel(BorderLayout()), Scrollable {
    override fun getPreferredScrollableViewportSize() = preferredSize
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) = DesktopSpace.xl
    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) =
        if (orientation == SwingConstants.VERTICAL) (visibleRect.height - DesktopSpace.xl).coerceAtLeast(DesktopSpace.xl)
        else visibleRect.width
}

/** Readable line lengths on wide screens: pages stop growing at this width (Fluent content max). */
private const val MAX_CONTENT_WIDTH = 1400

/** Holds [content] at most [maxWidth] wide, against the reading start edge. */
private fun capped(content: JComponent, maxWidth: Int, rtl: Boolean): JComponent = JPanel(object : java.awt.LayoutManager {
    override fun addLayoutComponent(name: String?, comp: Component?) = Unit
    override fun removeLayoutComponent(comp: Component?) = Unit
    override fun preferredLayoutSize(parent: Container): Dimension {
        val preferred = content.preferredSize
        return Dimension(minOf(preferred.width, maxWidth), preferred.height)
    }
    override fun minimumLayoutSize(parent: Container): Dimension = Dimension(0, content.minimumSize.height)
    override fun layoutContainer(parent: Container) {
        val width = minOf(parent.width, maxWidth)
        content.setBounds(if (rtl) parent.width - width else 0, 0, width, parent.height)
    }
}).apply {
    isOpaque = false
    add(content)
}

private fun JPanel.replace(value: JComponent, position: String = BorderLayout.CENTER) {
    removeAll()
    add(value, position)
    revalidate()
    repaint()
}

internal fun uptime(connectedSince: Long?): String {
    if (connectedSince == null) return "—"
    val seconds = ((System.currentTimeMillis() - connectedSince) / 1000).coerceAtLeast(0)
    return "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
}

internal fun JTextComponent.onEdit(update: (String) -> Unit) {
    document.addDocumentListener(object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent) = update(text)
        override fun removeUpdate(e: DocumentEvent) = update(text)
        override fun changedUpdate(e: DocumentEvent) = update(text)
    })
}

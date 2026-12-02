package com.whitegame.desktop

import com.whitegame.app.i18n.tr
import java.awt.CheckboxMenuItem
import java.awt.Menu
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon

/**
 * The notification-area icon: it keeps WhiteGame running after the window closes and offers the
 * everyday controls on right-click. Null-safe: without a system tray every call does nothing.
 */
internal class DesktopTray(private val actions: DesktopActions, private val open: () -> Unit) {
    private val openItem = MenuItem()
    private val connectItem = MenuItem()
    private val tunnels = Menu()
    private val quitItem = MenuItem()
    private var state = DesktopState()
    private var tunnelsKey: List<Any?> = emptyList()
    private var hiddenNoticeShown = false

    private val icon: TrayIcon? = if (!SystemTray.isSupported()) null else runCatching {
        openItem.addActionListener { open() }
        connectItem.addActionListener {
            actions.dispatch(if (state.phase.isLive) DesktopAction.Disconnect else DesktopAction.Connect)
        }
        quitItem.addActionListener { actions.dispatch(DesktopAction.Close) }
        val menu = PopupMenu().apply {
            add(openItem)
            addSeparator()
            add(connectItem)
            add(tunnels)
            addSeparator()
            add(quitItem)
        }
        val image = Toolkit.getDefaultToolkit().getImage(DesktopTray::class.java.getResource("/logo_bw.png"))
        TrayIcon(image, "WhiteGame", menu).apply {
            isImageAutoSize = true
            addActionListener { open() } // double-click
            SystemTray.getSystemTray().add(this)
        }
    }.getOrNull()

    val available: Boolean get() = icon != null

    /** Call on the AWT event thread with every state change. */
    fun render(update: DesktopState) {
        val tray = icon ?: return
        state = update
        val live = update.phase.isLive
        val selected = update.profiles.firstOrNull { it.id == update.selectedId }
        openItem.label = tr("Open WhiteGame")
        quitItem.label = tr("Quit WhiteGame")
        connectItem.label = when {
            live -> tr("Disconnect")
            selected != null -> tr("Connect · %s", selected.name)
            else -> tr("Connect")
        }
        connectItem.isEnabled = update.busy == null && (live || selected != null)
        tunnels.label = tr("Tunnel")
        tunnels.isEnabled = !live && update.busy == null && update.profiles.isNotEmpty()
        val key = listOf(update.language, update.selectedId) + update.profiles.map { it.id to it.name }
        if (key != tunnelsKey) {
            tunnelsKey = key
            tunnels.removeAll()
            update.profiles.forEach { profile ->
                tunnels.add(CheckboxMenuItem(profile.name, profile.id == update.selectedId).apply {
                    // Picking the current tunnel again must not leave it unticked.
                    addItemListener { state = true; actions.dispatch(DesktopAction.SelectProfile(profile.id)) }
                })
            }
        }
        // The tooltip doubles as a glanceable status line, ping included while connected.
        tray.toolTip = listOfNotNull(
            "WhiteGame",
            tr(update.connectionLabel),
            selected?.name?.takeIf { live },
            update.pingStats?.takeIf { update.phase == DesktopPhase.CONNECTED }?.let { tr("%s ms", it.ms) }
        ).joinToString(" · ")
    }

    /** Explains once per run where the closed window went. */
    fun announceHidden() {
        val tray = icon ?: return
        if (hiddenNoticeShown) return
        hiddenNoticeShown = true
        tray.displayMessage("WhiteGame", tr("WhiteGame is still running. Right-click the tray icon to connect, open or quit."), TrayIcon.MessageType.INFO)
    }

    fun remove() {
        icon?.let { runCatching { SystemTray.getSystemTray().remove(it) } }
    }
}

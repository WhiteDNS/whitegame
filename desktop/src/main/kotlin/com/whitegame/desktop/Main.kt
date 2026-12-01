package com.whitegame.desktop

import com.whitegame.app.i18n.tr
import java.awt.RenderingHints
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // The same executable is the Windows network service and its one-time installer.
    when (args.firstOrNull()) {
        "--service" -> { WindowsServiceHost.run(); exitProcess(0) }
        "--install-service" -> exitProcess(WindowsServiceSetup.installElevated())
        "--uninstall-service" -> exitProcess(WindowsServiceSetup.uninstallElevated())
    }
    SwingUtilities.invokeLater {
        UIManager.put(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        try {
            val directory = Files.createDirectories(DesktopPlatform.dataDirectory())
            val instanceFile = FileChannel.open(
                directory.resolve("whitegame.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE
            )
            try {
                val instance = instanceFile.tryLock()
                if (instance == null) {
                    // Already running, perhaps hidden in the tray: ask that copy to show its window.
                    instanceFile.close()
                    Files.writeString(directory.resolve(DesktopController.SHOW_REQUEST), "")
                    return@invokeLater
                }
                DesktopController(DesktopStore(directory)) {
                    try { instance.release() } finally { instanceFile.close() }
                }.show()
            } catch (e: Exception) {
                instanceFile.close()
                throw e
            }
        } catch (e: Exception) {
            JOptionPane.showMessageDialog(null, tr(e.message ?: "Could not start WhiteGame."), "WhiteGame", JOptionPane.ERROR_MESSAGE)
        }
    }
}

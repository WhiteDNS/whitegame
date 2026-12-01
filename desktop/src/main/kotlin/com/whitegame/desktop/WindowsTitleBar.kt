package com.whitegame.desktop

import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.Window

/** Paints the native Windows title bar dark or light to match the app theme. */
internal object WindowsTitleBar {
    private interface Dwm : StdCallLibrary {
        fun DwmSetWindowAttribute(hwnd: HWND, attribute: Int, value: IntByReference, size: Int): Int
    }

    // DWMWA_USE_IMMERSIVE_DARK_MODE: 20 on Windows 10 20H1 and later, 19 on earlier Windows 10 builds.
    private val attributes = intArrayOf(20, 19)
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")
    private val dwm by lazy { if (windows) runCatching { Native.load("dwmapi", Dwm::class.java) }.getOrNull() else null }

    fun apply(window: Window, dark: Boolean) {
        val api = dwm ?: return
        if (!window.isDisplayable) return
        runCatching {
            val hwnd = HWND(Native.getWindowPointer(window))
            val value = IntByReference(if (dark) 1 else 0)
            attributes.firstOrNull { api.DwmSetWindowAttribute(hwnd, it, value, 4) == 0 }
            // Windows 10 repaints the frame only after the non-client area changes.
            window.repaint()
        }
    }
}

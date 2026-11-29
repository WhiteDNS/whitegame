package com.whitegame.desktop

import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.hasPersian
import com.whitegame.app.i18n.tr
import java.awt.Component
import java.awt.ComponentOrientation
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.GridLayout
import java.awt.Insets
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.font.TextAttribute
import java.awt.geom.RoundRectangle2D
import java.util.Locale
import javax.swing.AbstractButton
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.Icon
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ScrollPaneConstants
import javax.swing.border.EmptyBorder
import javax.swing.border.LineBorder
import javax.swing.plaf.basic.BasicScrollBarUI
import javax.swing.text.JTextComponent

internal object DesktopSpace {
    const val xs = 4
    const val sm = 8
    const val md = 12
    const val lg = 16
    const val xl = 24
    const val xxl = 32
    const val edge = 18
}

/** WhiteVPN palette with liquid-glass surfaces, shared in spirit with the Android theme. */
internal class DesktopStyle(val dark: Boolean) {
    val ink = color(0x050E09, 0xF1F9F5)
    val panel = color(0x0F1B16, 0xF8FDFB)
    val inset = color(0x15231D, 0xECF6F1)
    val line = color(0x273730, 0xB9C8C1)
    val lineSoft = color(0x1B2A23, 0xD3E2DB)
    val trace = color(0xE4EEE9, 0x0A1410)
    val trace2 = color(0x9BA8A2, 0x495650)
    val trace3 = color(0x7E8C86, 0x5C6964)
    val accent = color(0x3FBE90, 0x007E50)
    val accentEnd = color(0x71CDA7, 0x4BAE87)
    val onAccent = color(0x02130C, 0xF4FAF7)
    val accentSoft = color(0x09251A, 0xD6EFE3)
    val warn = color(0xE8AA4E, 0x7A5200)
    val bad = color(0xF07F77, 0xA92F2F)
    private val glassTop = Color(if (dark) 0x29E4EEE9 else -0x24000001, true)
    private val glassBottom = Color(if (dark) 0x0AE4EEE9 else -0x73000001, true)
    private val glassEdge = Color(if (dark) 0x2EE4EEE9 else -0x0D000001, true)
    private val bevel = Color(if (dark) 0x38FFFFFF else -0x1, true)
    private val glow = Color(if (dark) 0x473FBE90 else 0x384BAE87, true)
    /** Fixed at construction; a language switch builds a new style, like a theme switch. */
    val rtl = Tr.isRtl
    // One bundled family (Vazirmatn carries Latin and Persian) in real weights: Java renders it
    // smoother than hinted system faces, and nothing is synthetically emboldened.
    val brand = typeface(SEMIBOLD, 26f)
    val title = typeface(SEMIBOLD, 18f)
    val subtitle = typeface(MEDIUM, 15f)
    val body = typeface(REGULAR, 14f)
    val small = typeface(REGULAR, 13f)
    val buttonFont = typeface(MEDIUM, 14f)
    val mono = Font(monoFamily, Font.PLAIN, 13)
    val monoSmall = mono.deriveFont(12f)
    val readout = typeface(SEMIBOLD, 40f)
    // Letter tracking would split joined Persian letters apart.
    private val legendFont = typeface(SEMIBOLD, 11f)
        .let { if (rtl) it else it.deriveFont(mapOf(TextAttribute.TRACKING to 0.06f)) }
    val orientation: ComponentOrientation =
        if (rtl) ComponentOrientation.RIGHT_TO_LEFT else ComponentOrientation.LEFT_TO_RIGHT

    /** After orienting a tree for Persian, keep configs, addresses and numbers left to right. */
    fun orient(root: Component) {
        root.applyComponentOrientation(orientation)
        if (rtl) keepLtr(root)
    }

    private fun keepLtr(component: Component) {
        if ((component as? JComponent)?.getClientProperty(LTR) == true) {
            component.applyComponentOrientation(ComponentOrientation.LEFT_TO_RIGHT)
            return
        }
        (component as? java.awt.Container)?.components?.forEach(::keepLtr)
    }

    private fun <T : JComponent> T.ltr(): T = apply { putClientProperty(LTR, true) }

    private fun color(darkRgb: Int, lightRgb: Int) = Color(if (dark) darkRgb else lightRgb)

    /** Latency quality colour; the value text beside it always carries the meaning too. */
    fun latencyColor(ms: Double?): Color = when {
        ms == null -> bad
        ms < 50 -> accent
        ms < 120 -> warn
        else -> bad
    }

    /** Window background: ink with the soft emerald glow the glass surfaces sit over. */
    fun paintBackdrop(g: Graphics, width: Int, height: Int) {
        val brush = graphics(g)
        brush.color = ink
        brush.fillRect(0, 0, width, height)
        if (width > 0 && height > 0) {
            brush.paint = RadialGradientPaint(
                width * 0.35f, height * 0.08f, maxOf(width, height) * 0.7f,
                floatArrayOf(0f, 1f), arrayOf(glow, Color(glow.rgb and 0xFFFFFF, true))
            )
            brush.fillRect(0, 0, width, height)
        }
        brush.dispose()
    }

    private fun paintGlass(brush: Graphics2D, shape: java.awt.Shape, height: Int, radius: Double) {
        brush.paint = GradientPaint(0f, 0f, glassTop, 0f, height.toFloat(), glassBottom)
        brush.fill(shape)
        brush.color = glassEdge
        brush.draw(shape)
        brush.color = bevel
        brush.drawLine((radius / 2).toInt(), 1, (shape.bounds.width - radius / 2).toInt(), 1)
    }

    /** Text is translated here, so pages pass English; data without a translation shows as is. */
    /** [translate] false shows system names (adapters, devices) exactly as the OS reports them. */
    fun label(value: String, font: Font = body, foreground: Color = trace, translate: Boolean = true) = JLabel().apply {
        putClientProperty("html.disable", true)
        text = if (translate) tr(value) else value
        this.font = fit(text, font)
        this.foreground = foreground
        if (font.family == mono.family && !hasPersian(text)) ltr()
    }

    /** Mono faces have no Persian glyphs; Persian text in a mono slot uses the interface face instead. */
    fun fit(text: String, font: Font): Font =
        if (font.family == mono.family && hasPersian(text))
            typeface(REGULAR, font.size2D + 1)
        else font

    fun legend(value: String, foreground: Color = trace2) = label(tr(value).uppercase(Locale.ROOT), legendFont, foreground)

    fun column(vararg children: JComponent, gap: Int = DesktopSpace.sm) = JPanel().apply {
        isOpaque = false
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        children.forEachIndexed { index, child ->
            if (index != 0) add(Box.createVerticalStrut(gap))
            child.alignmentX = if (rtl) JComponent.RIGHT_ALIGNMENT else JComponent.LEFT_ALIGNMENT
            add(child)
        }
    }

    fun grid(vararg children: JComponent, gap: Int = DesktopSpace.sm) =
        JPanel(GridLayout(1, children.size, gap, 0)).apply {
            isOpaque = false
            for (child in children) add(child)
        }

    fun spacer(height: Int) = JPanel().apply {
        isOpaque = false
        preferredSize = Dimension(1, height)
        maximumSize = Dimension(Int.MAX_VALUE, height)
    }

    fun hairline() = JPanel().apply {
        background = line
        preferredSize = Dimension(1, 1)
        maximumSize = Dimension(Int.MAX_VALUE, 1)
    }

    // Rows and cards report their current preferred height as their maximum, so wrapped text that
    // gains a line on a narrow window grows the container instead of being clipped.
    fun split(left: JComponent, trailing: JComponent, gap: Int = DesktopSpace.md): JPanel =
        object : JPanel(BorderLayout(gap, 0)) {
            override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
        }.apply {
            isOpaque = false
            add(left, BorderLayout.CENTER)
            add(trailing, BorderLayout.LINE_END)
        }

    /** A card; `glass` floats it over the backdrop (status instrument, navigation, tab tracks). */
    fun box(content: JComponent, glass: Boolean = false, padded: Boolean = true): JPanel =
        object : JPanel(BorderLayout()) {
            override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
            init {
                isOpaque = false
                if (padded) border = EmptyBorder(DesktopSpace.lg, DesktopSpace.lg + 2, DesktopSpace.lg, DesktopSpace.lg + 2)
                add(content, BorderLayout.CENTER)
            }
            override fun paintComponent(g: Graphics) {
                val brush = graphics(g)
                val radius = if (glass) 20.0 else 16.0
                val outline = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, radius, radius)
                if (glass) paintGlass(brush, outline, height, radius) else {
                    brush.color = panel
                    brush.fill(outline)
                    brush.color = lineSoft
                    brush.draw(outline)
                }
                brush.dispose()
                super.paintComponent(g)
            }
        }

    fun section(title: String, description: String = ""): JComponent =
        if (description.isBlank()) column(legend(title), gap = DesktopSpace.xs)
        else column(legend(title), label(description, small, trace3), gap = DesktopSpace.xs)

    /** Wrapped text whose height follows its real width, so cards never keep blank lines. */
    private class WrappingText(text: String, rows: Int) : JTextArea(text, rows, 20) {
        override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
        override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
            val widthChanged = width != this.width
            super.setBounds(x, y, width, height)
            if (widthChanged && preferredSize.height != height) javax.swing.SwingUtilities.invokeLater {
                // Inside a capped scroll box the box itself must re-measure, not just its viewport.
                val outer = (parent as? javax.swing.JViewport)?.parent?.parent ?: parent
                outer?.revalidate()
            }
        }
    }

    fun paragraph(value: String, rows: Int = 0, foreground: Color = trace2): JTextArea = WrappingText(tr(value), rows).apply {
        isEditable = false
        isFocusable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
        caretPosition = 0
        font = small
        this.foreground = foreground
    }

    fun notice(value: String, rows: Int = 0) = box(paragraph(value, rows))

    fun dataRow(label: String, value: String): JComponent =
        split(this.label(label, body, trace2), this.label(value, mono)).apply {
            border = EmptyBorder(DesktopSpace.sm, DesktopSpace.lg, DesktopSpace.sm, DesktopSpace.lg)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }

    fun table(rows: List<DesktopField>): JComponent = box(
        column(*rows.flatMapIndexed { index, row ->
            if (index == 0) listOf(dataRow(row.label, row.value))
            else listOf(hairline(), dataRow(row.label, row.value))
        }.toTypedArray(), gap = 0),
        padded = false
    )

    /**
     * Buttons fit their label (Fluent sizing) so short actions do not stretch into empty bars;
     * [wide] fills the row for a page's main action. [compact] is the 32 px toolbar size.
     */
    fun button(
        value: String, primary: Boolean = false, enabled: Boolean = true,
        wide: Boolean = false, compact: Boolean = false, action: () -> Unit
    ): JButton =
        object : JButton() {
            init {
                putClientProperty("html.disable", true)
                text = tr(value)
                font = buttonFont
                foreground = if (primary) onAccent else trace
                isContentAreaFilled = false
                isBorderPainted = false
                isFocusPainted = false
                isRolloverEnabled = true
                // A mouse click does not leave a focus ring behind; Tab still reaches the button.
                isRequestFocusEnabled = false
                isEnabled = enabled
                if (compact) font = typeface(MEDIUM, 13f)
                border = EmptyBorder(0, if (compact) DesktopSpace.md else DesktopSpace.lg, 0, if (compact) DesktopSpace.md else DesktopSpace.lg)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                val height = if (compact) 32 else if (wide && primary) 40 else 34
                preferredSize = Dimension(super.getPreferredSize().width, height)
                minimumSize = preferredSize
                maximumSize = Dimension(if (wide) Int.MAX_VALUE else preferredSize.width, height)
                addActionListener { action() }
            }
            override fun paintComponent(g: Graphics) {
                val brush = graphics(g)
                val bounds = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, CONTROL_ARC, CONTROL_ARC)
                brush.color = when {
                    !isEnabled -> inset
                    primary -> if (model.isPressed) accentEnd else if (model.isRollover) accentEnd else accent
                    model.isPressed -> lineSoft
                    model.isRollover -> inset
                    else -> panel
                }
                brush.fill(bounds)
                brush.color = when {
                    hasFocus() -> accentEnd
                    primary && isEnabled -> accent
                    else -> line
                }
                brush.draw(bounds)
                brush.dispose()
                foreground = when {
                    !isEnabled -> trace3
                    primary -> onAccent
                    else -> trace
                }
                super.paintComponent(g)
            }
        }

    fun toggle(value: String, selected: Boolean, enabled: Boolean = true, action: (Boolean) -> Unit) =
        JCheckBox(tr(value), selected).apply {
            isOpaque = false
            isEnabled = enabled
            foreground = trace
            font = body
            icon = switchIcon
            iconTextGap = DesktopSpace.md
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            border = EmptyBorder(DesktopSpace.xs, 0, DesktopSpace.xs, 0)
            addActionListener { action(isSelected) }
        }

    /** A switch instead of the platform check box: track and knob show on/off, the label names it. */
    private val switchIcon = object : Icon {
        override fun getIconWidth() = 36
        override fun getIconHeight() = 20
        override fun paintIcon(c: Component, g: Graphics, x: Int, y: Int) {
            val button = c as AbstractButton
            val on = button.isSelected
            val brush = graphics(g)
            brush.color = if (!button.isEnabled) inset else if (on) accent else inset
            brush.fillRoundRect(x, y, 36, 20, 20, 20)
            brush.color = if (on && button.isEnabled) accent else if (button.hasFocus()) accentEnd else line
            brush.drawRoundRect(x, y, 35, 19, 20, 20)
            brush.color = if (on) onAccent else trace2
            brush.fillOval(if (on) x + 19 else x + 3, y + 3, 14, 14)
            brush.dispose()
        }
    }

    fun field(value: String = "", columns: Int = 20) = JTextField(value, columns).apply {
        applyFieldStyle(this)
        preferredSize = Dimension(preferredSize.width, 34)
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    fun password() = JPasswordField(20).apply {
        applyFieldStyle(this)
        preferredSize = Dimension(preferredSize.width, 34)
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    fun editor(value: String, rows: Int) = JTextArea(value, rows, 38).apply {
        applyFieldStyle(this)
        tabSize = 4
    }

    private fun applyFieldStyle(field: JTextComponent) {
        field.ltr()
        field.background = inset
        field.foreground = trace
        field.caretColor = accent
        field.selectionColor = accent
        field.selectedTextColor = onAccent
        field.font = mono
        field.border = BorderFactory.createCompoundBorder(
            LineBorder(line, 1, true), EmptyBorder(DesktopSpace.xs + 2, DesktopSpace.md, DesktopSpace.xs + 2, DesktopSpace.md)
        )
    }

    fun scroll(content: JComponent, height: Int? = null) = JScrollPane(content).apply {
        border = EmptyBorder(0, 0, 0, 0)
        isOpaque = false
        // Transparent so the window backdrop's glow shows behind scrolling pages.
        viewport.isOpaque = false
        horizontalScrollBarPolicy = if (content is JTextArea) ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
            else ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        verticalScrollBar.setUI(monochromeScrollBar())
        horizontalScrollBar.setUI(monochromeScrollBar())
        // Transparent tracks: an opaque bar paints the look-and-feel's white behind the thumb.
        verticalScrollBar.isOpaque = false
        horizontalScrollBar.isOpaque = false
        verticalScrollBar.preferredSize = Dimension(10, 0)
        verticalScrollBar.unitIncrement = 20
        if (height != null) {
            preferredSize = Dimension(1, height)
            maximumSize = Dimension(Int.MAX_VALUE, height)
        }
    }

    private fun monochromeScrollBar() = object : BasicScrollBarUI() {
        override fun configureScrollBarColors() {
            trackColor = ink
            trackHighlightColor = inset
            thumbColor = trace3
            thumbDarkShadowColor = trace3
            thumbHighlightColor = trace3
            thumbLightShadowColor = trace3
            scrollBarWidth = DesktopSpace.md
        }

        override fun paintTrack(g: Graphics, c: JComponent, trackBounds: java.awt.Rectangle) = Unit

        override fun paintThumb(g: Graphics, c: JComponent, thumbBounds: java.awt.Rectangle) {
            if (thumbBounds.isEmpty) return
            val brush = graphics(g)
            brush.color = if (isThumbRollover) trace3 else line
            val w = minOf(thumbBounds.width, thumbBounds.height) - 4
            brush.fillRoundRect(thumbBounds.x + 2, thumbBounds.y + 2, thumbBounds.width - 4, thumbBounds.height - 4, w, w)
            brush.dispose()
        }

        override fun createDecreaseButton(orientation: Int): JButton = spacerButton()

        override fun createIncreaseButton(orientation: Int): JButton = spacerButton()

        private fun spacerButton() = JButton().apply {
            preferredSize = Dimension(0, 0)
            isFocusable = false
        }
    }

    /** Segment inside a glass track; the active one is filled emerald. */
    fun tab(value: String, active: Boolean, navigate: () -> Unit): JComponent = navButton(value, active, navigate, rail = false) { brush, w, h ->
        val text = tr(value)
        brush.font = typeface(if (active) SEMIBOLD else MEDIUM, 14f)
        brush.drawString(text, (w - brush.fontMetrics.stringWidth(text)) / 2, (h + brush.fontMetrics.ascent - brush.fontMetrics.descent) / 2)
    }.apply { preferredSize = Dimension(96, 32) }

    /** Side-rail destination with a drawn icon, so it renders the same on Windows and Linux. */
    fun railItem(value: String, icon: DesktopIcon, active: Boolean, navigate: () -> Unit): JComponent =
        navButton(value, active, navigate, rail = true) { brush, w, h ->
            val text = tr(value)
            brush.font = typeface(if (active) SEMIBOLD else REGULAR, 14f)
            val baseline = (h + brush.fontMetrics.ascent - brush.fontMetrics.descent) / 2
            val iconColor = if (active) accent else trace2
            // Persian mirrors the row: icon on the right, label right-aligned before it.
            if (rtl) {
                brush.color = iconColor
                drawIcon(brush, icon, w - 34, (h - 18) / 2)
                brush.color = if (active) trace else trace2
                brush.drawString(text, w - 46 - brush.fontMetrics.stringWidth(text), baseline)
            } else {
                brush.color = iconColor
                drawIcon(brush, icon, 16, (h - 18) / 2)
                brush.color = if (active) trace else trace2
                brush.drawString(text, 46, baseline)
            }
        }.apply {
            preferredSize = Dimension(188, 38)
            maximumSize = Dimension(Int.MAX_VALUE, 38)
        }

    private fun navButton(value: String, active: Boolean, navigate: () -> Unit, rail: Boolean, paint: (Graphics2D, Int, Int) -> Unit) =
        object : JButton() {
            init {
                isContentAreaFilled = false
                isBorderPainted = false
                isFocusPainted = false
                isRolloverEnabled = true
                margin = Insets(0, 0, 0, 0)
                isRequestFocusEnabled = false
                toolTipText = tr(value)
                getAccessibleContext().accessibleName = tr(value)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addActionListener { navigate() }
            }
            override fun paintComponent(g: Graphics) {
                val brush = graphics(g)
                val shape = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, CONTROL_ARC, CONTROL_ARC)
                when {
                    // Rail: a soft fill plus a short accent bar at the leading edge, as in Windows 11 navigation.
                    active && rail -> {
                        brush.color = accentSoft
                        brush.fill(shape)
                        brush.color = accent
                        val bar = RoundRectangle2D.Double(if (rtl) width - 4.0 else 1.0, height * 0.28, 3.0, height * 0.44, 3.0, 3.0)
                        brush.fill(bar)
                    }
                    active -> {
                        brush.color = accent
                        brush.fill(shape)
                    }
                    hasFocus() || model.isRollover -> {
                        brush.color = inset
                        brush.fill(shape)
                    }
                }
                if (hasFocus()) {
                    brush.color = accentEnd
                    brush.draw(shape)
                }
                brush.color = if (active && !rail) onAccent else trace2
                paint(brush, width, height)
                brush.dispose()
            }
        }

    /** The navigation rail: a glass column of destinations. */
    fun rail(vararg items: JComponent): JComponent = box(
        column(*items, gap = 2).let {
            JPanel(BorderLayout()).apply { isOpaque = false; add(it, BorderLayout.NORTH) }
        }.apply { border = EmptyBorder(DesktopSpace.sm, DesktopSpace.sm, DesktopSpace.sm, DesktopSpace.sm) },
        padded = false
    ).apply { preferredSize = Dimension(208, 1) }

    private fun drawIcon(brush: Graphics2D, icon: DesktopIcon, x: Int, y: Int) {
        brush.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val path = java.awt.geom.Path2D.Float()
        fun move(px: Double, py: Double) = path.moveTo(x + px * 0.75, y + py * 0.75)
        fun line(px: Double, py: Double) = path.lineTo(x + px * 0.75, y + py * 0.75)
        // 24-unit icon grid scaled to 18 px.
        when (icon) {
            DesktopIcon.BOLT -> { move(13.0, 2.0); line(4.0, 14.0); line(11.0, 14.0); line(10.0, 22.0); line(19.0, 10.0); line(12.0, 10.0); path.closePath() }
            DesktopIcon.LAYERS -> { move(12.0, 3.0); line(21.0, 8.0); line(12.0, 13.0); line(3.0, 8.0); path.closePath(); move(3.0, 13.0); line(12.0, 18.0); line(21.0, 13.0) }
            DesktopIcon.TREND -> { move(3.0, 17.0); line(8.0, 11.0); line(12.0, 15.0); line(20.0, 6.0); move(14.0, 6.0); line(20.0, 6.0); line(20.0, 12.0) }
            DesktopIcon.GEAR -> {
                path.append(java.awt.geom.Ellipse2D.Double(x + 6.75, y + 6.75, 4.5, 4.5), false)
                path.append(java.awt.geom.Ellipse2D.Double(x + 3.75, y + 3.75, 10.5, 10.5), false)
                for (step in 0 until 8) {
                    val angle = Math.PI / 4 * step
                    move(12 + 7 * Math.cos(angle), 12 + 7 * Math.sin(angle))
                    line(12 + 10 * Math.cos(angle), 12 + 10 * Math.sin(angle))
                }
            }
        }
        brush.draw(path)
    }

    fun latencyTrace(samples: () -> List<Double?>) = object : JComponent() {
        override fun getPreferredSize() = Dimension(200, 150)
        override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
        override fun paintComponent(g: Graphics) {
            val brush = graphics(g)
            val top = DesktopSpace.md
            val bottom = height - DesktopSpace.sm
            brush.color = line
            brush.drawLine(0, bottom, width, bottom)
            brush.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, floatArrayOf(2f, 5f), 0f)
            brush.drawLine(0, (top + bottom) / 2, width, (top + bottom) / 2)
            brush.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            brush.color = accent
            val points = samples().takeLast(48)
            val scale = maxOf(120.0, points.filterNotNull().maxOrNull() ?: 0.0)
            for ((index, sample) in points.withIndex()) {
                if (sample == null) continue
                val x = width * (48 - points.size + index) / 47
                val y = (bottom - sample.coerceIn(0.0, scale) / scale * (bottom - top)).toInt()
                val previous = points.getOrNull(index - 1)
                if (previous == null) brush.fillOval(x - 2, y - 2, 4, 4)
                else {
                    val previousX = width * (47 - points.size + index) / 47
                    val previousY = (bottom - previous.coerceIn(0.0, scale) / scale * (bottom - top)).toInt()
                    brush.drawLine(previousX, previousY, x, y)
                }
            }
            brush.dispose()
        }
    }

    private fun graphics(g: Graphics) = (g.create() as Graphics2D).apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        // The desktop's own text mode (ClearType on Windows) so drawn labels match Swing's.
        for ((key, value) in textHints) if (key is RenderingHints.Key) setRenderingHint(key, value)
        setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    }

    private fun typeface(weight: String, size: Float): Font =
        faces[weight]?.deriveFont(size) ?: Font(sans, if (weight == REGULAR) Font.PLAIN else Font.BOLD, size.toInt())

    private companion object {
        private val installed by lazy {
            runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet() }
                .getOrDefault(emptySet())
        }
        private fun pick(vararg names: String, fallback: String) = names.firstOrNull { it in installed } ?: fallback

        // Segoe UI ships with Windows; the rest are common Linux desktop faces.
        val sans by lazy { pick("Segoe UI", "Inter", "Noto Sans", "Ubuntu", "Cantarell", "DejaVu Sans", fallback = Font.SANS_SERIF) }

        const val REGULAR = "regular"
        const val MEDIUM = "medium"
        const val SEMIBOLD = "semibold"
        /** Controls use a 6 px corner radius (arc 12), cards 8 px; Fluent 2 layer and control radii. */
        const val CONTROL_ARC = 12.0

        /** Bundled Vazirmatn weights, so both languages look the same on every Windows and Linux machine. */
        val faces: Map<String, Font> by lazy {
            listOf(REGULAR, MEDIUM, SEMIBOLD, "bold").mapNotNull { weight ->
                runCatching {
                    DesktopStyle::class.java.getResourceAsStream("/font/vazirmatn_$weight.ttf")!!.use { stream ->
                        weight to Font.createFont(Font.TRUETYPE_FONT, stream).also {
                            GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(it)
                        }
                    }
                }.getOrNull()
            }.toMap()
        }

        val persian: String by lazy { faces[REGULAR]?.family ?: sans }

        val textHints: Map<*, *> by lazy {
            (java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints") as? Map<*, *>)
                ?: mapOf(RenderingHints.KEY_TEXT_ANTIALIASING to RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        }

        const val LTR = "whitegame.ltr"
        val monoFamily by lazy { pick("Cascadia Mono", "Consolas", "JetBrains Mono", "Ubuntu Mono", "DejaVu Sans Mono", fallback = Font.MONOSPACED) }
    }
}

internal enum class DesktopIcon { BOLT, LAYERS, TREND, GEAR }

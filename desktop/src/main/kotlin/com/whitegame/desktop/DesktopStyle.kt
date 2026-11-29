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
    private val face = if (rtl) persian else sans
    // Persian glyphs sit smaller than Latin at the same point size.
    private val bump = if (rtl) 1 else 0
    val brand = Font(face, Font.BOLD, 28)
    val title = Font(face, Font.BOLD, 19)
    val subtitle = Font(face, Font.BOLD, 15 + bump)
    val body = Font(face, Font.PLAIN, 14 + bump)
    val small = Font(face, Font.PLAIN, 12 + bump)
    val buttonFont = Font(face, Font.BOLD, 14 + bump)
    val mono = Font(monoFamily, Font.PLAIN, 13)
    val monoSmall = mono.deriveFont(11f)
    val readout = mono.deriveFont(Font.BOLD, 46f)
    // Letter tracking would split joined Persian letters apart.
    private val legendFont = Font(face, Font.BOLD, 10 + bump)
        .let { if (rtl) it else it.deriveFont(mapOf(TextAttribute.TRACKING to 0.10f)) }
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
            Font(persian, font.style, font.size + 1)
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

    fun split(left: JComponent, trailing: JComponent, gap: Int = DesktopSpace.md) =
        JPanel(BorderLayout(gap, 0)).apply {
            isOpaque = false
            add(left, BorderLayout.CENTER)
            add(trailing, BorderLayout.LINE_END)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }

    /** A card; `glass` floats it over the backdrop (status instrument, navigation, tab tracks). */
    fun box(content: JComponent, glass: Boolean = false, padded: Boolean = true): JPanel =
        object : JPanel(BorderLayout()) {
            init {
                isOpaque = false
                if (padded) border = EmptyBorder(DesktopSpace.lg, DesktopSpace.lg, DesktopSpace.lg, DesktopSpace.lg)
                add(content, BorderLayout.CENTER)
            }
            override fun paintComponent(g: Graphics) {
                val brush = graphics(g)
                val radius = if (glass) 32.0 else 24.0
                val outline = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, radius, radius)
                if (glass) paintGlass(brush, outline, height, radius) else {
                    brush.color = panel
                    brush.fill(outline)
                    brush.color = line
                    brush.draw(outline)
                }
                brush.dispose()
                super.paintComponent(g)
            }
        }.apply { maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height) }

    fun section(title: String, description: String = ""): JComponent =
        if (description.isBlank()) column(legend(title), gap = DesktopSpace.xs)
        else column(legend(title), label(description, small, trace3), gap = DesktopSpace.xs)

    fun paragraph(value: String, rows: Int = 2, foreground: Color = trace2) = JTextArea(tr(value), rows, 20).apply {
        isEditable = false
        isFocusable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
        caretPosition = 0
        font = small
        this.foreground = foreground
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    fun notice(value: String, rows: Int = 2) = box(paragraph(value, rows))

    fun dataRow(label: String, value: String): JComponent =
        split(this.label(label, body, trace2), this.label(value, mono)).apply {
            border = EmptyBorder(DesktopSpace.sm, DesktopSpace.md, DesktopSpace.sm, DesktopSpace.md)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }

    fun table(rows: List<DesktopField>): JComponent = box(
        column(*rows.flatMapIndexed { index, row ->
            if (index == 0) listOf(dataRow(row.label, row.value))
            else listOf(hairline(), dataRow(row.label, row.value))
        }.toTypedArray(), gap = 0),
        padded = false
    )

    fun button(value: String, primary: Boolean = false, enabled: Boolean = true, action: () -> Unit): JButton =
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
                isEnabled = enabled
                border = EmptyBorder(DesktopSpace.xs, DesktopSpace.sm, DesktopSpace.xs, DesktopSpace.sm)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                preferredSize = Dimension(super.getPreferredSize().width, 42)
                maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
                addActionListener { action() }
            }
            override fun paintComponent(g: Graphics) {
                val brush = graphics(g)
                val pill = height - 1.0
                val bounds = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, pill, pill)
                when {
                    !isEnabled -> { brush.color = inset; brush.fill(bounds) }
                    primary -> {
                        brush.paint = if (model.isPressed) accent as java.awt.Paint
                            else GradientPaint(0f, 0f, accent, width.toFloat(), height.toFloat(), accentEnd)
                        brush.fill(bounds)
                    }
                    model.isRollover || hasFocus() -> { brush.color = inset; brush.fill(bounds) }
                    else -> paintGlass(brush, bounds, height, pill)
                }
                brush.color = when {
                    primary && isEnabled -> accent
                    hasFocus() -> accent
                    else -> line
                }
                brush.draw(bounds)
                if (primary && hasFocus()) {
                    brush.color = onAccent
                    brush.draw(RoundRectangle2D.Double(3.5, 3.5, width - 7.0, height - 7.0, pill - 7, pill - 7))
                }
                brush.dispose()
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
        override fun getIconWidth() = 40
        override fun getIconHeight() = 24
        override fun paintIcon(c: Component, g: Graphics, x: Int, y: Int) {
            val button = c as AbstractButton
            val on = button.isSelected
            val brush = graphics(g)
            brush.color = if (!button.isEnabled) inset else if (on) accent else inset
            brush.fillRoundRect(x, y, 40, 24, 24, 24)
            brush.color = if (on && button.isEnabled) accent else if (button.hasFocus()) accent else line
            brush.drawRoundRect(x, y, 39, 23, 24, 24)
            brush.color = if (on) onAccent else trace2
            brush.fillOval(if (on) x + 19 else x + 3, y + 3, 18, 18)
            brush.dispose()
        }
    }

    fun field(value: String = "", columns: Int = 20) = JTextField(value, columns).apply {
        applyFieldStyle(this)
        preferredSize = Dimension(preferredSize.width, 37)
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    fun password() = JPasswordField(20).apply {
        applyFieldStyle(this)
        preferredSize = Dimension(preferredSize.width, 37)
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
            LineBorder(line, 1, true), EmptyBorder(DesktopSpace.sm, DesktopSpace.md, DesktopSpace.sm, DesktopSpace.md)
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
            brush.color = line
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
    fun tab(value: String, active: Boolean, navigate: () -> Unit): JComponent = navButton(value, active, navigate) { brush, w, h ->
        val text = tr(value)
        brush.font = buttonFont.deriveFont(13f + bump)
        brush.drawString(text, (w - brush.fontMetrics.stringWidth(text)) / 2, (h + brush.fontMetrics.ascent - brush.fontMetrics.descent) / 2)
    }.apply { preferredSize = Dimension(96, 36) }

    /** Side-rail destination with a drawn icon, so it renders the same on Windows and Linux. */
    fun railItem(value: String, icon: DesktopIcon, active: Boolean, navigate: () -> Unit): JComponent =
        navButton(value, active, navigate) { brush, w, h ->
            val text = tr(value)
            brush.font = buttonFont.deriveFont(if (active) Font.BOLD else Font.PLAIN, 14f + bump)
            val baseline = (h + brush.fontMetrics.ascent - brush.fontMetrics.descent) / 2
            // Persian mirrors the row: icon on the right, label right-aligned before it.
            if (rtl) {
                drawIcon(brush, icon, w - 32, (h - 18) / 2)
                brush.drawString(text, w - 44 - brush.fontMetrics.stringWidth(text), baseline)
            } else {
                drawIcon(brush, icon, 14, (h - 18) / 2)
                brush.drawString(text, 44, baseline)
            }
        }.apply {
            preferredSize = Dimension(176, 44)
            maximumSize = Dimension(Int.MAX_VALUE, 44)
        }

    private fun navButton(value: String, active: Boolean, navigate: () -> Unit, paint: (Graphics2D, Int, Int) -> Unit) =
        object : JButton() {
            init {
                isContentAreaFilled = false
                isBorderPainted = false
                isFocusPainted = false
                isRolloverEnabled = true
                margin = Insets(0, 0, 0, 0)
                toolTipText = tr(value)
                getAccessibleContext().accessibleName = tr(value)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addActionListener { navigate() }
            }
            override fun paintComponent(g: Graphics) {
                val brush = graphics(g)
                val pill = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, height - 1.0, height - 1.0)
                if (active) {
                    brush.paint = GradientPaint(0f, 0f, accent, width.toFloat(), height.toFloat(), accentEnd)
                    brush.fill(pill)
                } else if (hasFocus() || model.isRollover) {
                    brush.color = inset
                    brush.fill(pill)
                }
                if (hasFocus()) {
                    brush.color = if (active) onAccent else accent
                    brush.draw(RoundRectangle2D.Double(2.5, 2.5, width - 5.0, height - 5.0, height - 5.0, height - 5.0))
                }
                brush.color = if (active) onAccent else trace2
                paint(brush, width, height)
                brush.dispose()
            }
        }

    /** The navigation rail: a glass column of destinations. */
    fun rail(vararg items: JComponent): JComponent = box(
        column(*items, gap = DesktopSpace.xs).apply { border = EmptyBorder(DesktopSpace.sm, 0, 0, 0) }.let {
            JPanel(BorderLayout()).apply { isOpaque = false; add(it, BorderLayout.NORTH) }
        },
        glass = true, padded = true
    )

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
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    }

    private companion object {
        private val installed by lazy {
            runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet() }
                .getOrDefault(emptySet())
        }
        private fun pick(vararg names: String, fallback: String) = names.firstOrNull { it in installed } ?: fallback

        // Segoe UI ships with Windows; the rest are common Linux desktop faces.
        val sans by lazy { pick("Segoe UI", "Inter", "Noto Sans", "Ubuntu", "Cantarell", "DejaVu Sans", fallback = Font.SANS_SERIF) }

        /** Bundled Vazirmatn, so Persian looks the same on every Windows and Linux machine. */
        val persian: String by lazy {
            val loaded = listOf("regular", "medium", "semibold", "bold").mapNotNull { weight ->
                runCatching {
                    DesktopStyle::class.java.getResourceAsStream("/font/vazirmatn_$weight.ttf")!!.use { stream ->
                        Font.createFont(Font.TRUETYPE_FONT, stream).also {
                            GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(it)
                        }
                    }
                }.getOrNull()
            }
            loaded.firstOrNull()?.family ?: sans
        }

        const val LTR = "whitegame.ltr"
        val monoFamily by lazy { pick("Cascadia Mono", "Consolas", "JetBrains Mono", "Ubuntu Mono", "DejaVu Sans Mono", fallback = Font.MONOSPACED) }
    }
}

internal enum class DesktopIcon { BOLT, LAYERS, TREND, GEAR }

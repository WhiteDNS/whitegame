package com.whitegame.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitegame.app.i18n.hasPersian
import com.whitegame.app.i18n.tr

// ---------------------------------------------------------------- text

/**
 * Text drawn in the family that can render it. [translate] runs English source strings through
 * the Persian catalog; data (names, addresses) passes `translate = false`.
 */
@Composable
internal fun UiText(
    text: String,
    style: TextStyle = UiType.body,
    color: Color = ui.foreground,
    modifier: Modifier = Modifier,
    translate: Boolean = true,
    monospace: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    align: TextAlign? = null,
) {
    val shown = if (translate) tr(text) else text
    // Addresses, keys and numbers read left to right even inside a Persian layout.
    val direction = if (!hasPersian(shown) && (monospace || !translate)) TextDirection.Ltr else TextDirection.Content
    BasicText(
        shown,
        modifier = modifier,
        style = style.copy(
            color = color,
            fontFamily = UiFonts.forText(shown, monospace),
            textDirection = direction,
            textAlign = align ?: TextAlign.Start,
            fontWeight = style.fontWeight,
        ),
        maxLines = maxLines,
        overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis
    )
}

/** Small uppercase section label, as on WhiteAesther's cards and sidebar. */
@Composable
internal fun Legend(text: String, color: Color = ui.mutedForeground, modifier: Modifier = Modifier) {
    val shown = tr(text)
    UiText(if (hasPersian(shown)) shown else shown.uppercase(), UiType.legend, color, modifier, translate = false)
}

// ---------------------------------------------------------------- surfaces

/** Raised surface: top-lit gradient, a faint highlight on the top edge and a soft drop shadow. */
internal fun Modifier.surface(colors: UiColors, radius: Dp = UiShape.lg, raised: Boolean = true): Modifier {
    val shape = RoundedCornerShape(radius)
    return this
        .then(if (raised && colors.dark) Modifier.shadow(10.dp, shape, ambientColor = Color.Black, spotColor = Color.Black) else Modifier)
        .clip(shape)
        .background(Brush.verticalGradient(listOf(colors.cardTop, colors.card)))
        .border(1.dp, colors.border, shape)
        .drawBehind {
            if (colors.dark) drawLine(
                Color.White.copy(alpha = 0.035f), Offset(radius.toPx(), 1f), Offset(size.width - radius.toPx(), 1f), 1f
            )
        }
}

@Composable
internal fun Card(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(20.dp),
    spacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier.fillMaxWidth().surface(ui).padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content
    )
}

/** Card heading: title plus an optional muted description and trailing actions. */
@Composable
internal fun CardHeader(title: String, description: String? = null, trailing: (@Composable RowScope.() -> Unit)? = null) {
    AdaptiveHeader(trailing, Alignment.CenterVertically) {
        UiText(title, UiType.cardTitle)
        if (description != null) UiText(description, UiType.small, ui.mutedForeground)
    }
}

/** Text beside its actions when there is room; in a narrow window the actions move below the text. */
@Composable
private fun AdaptiveHeader(
    actions: (@Composable RowScope.() -> Unit)?,
    align: Alignment.Vertical,
    text: @Composable ColumnScope.() -> Unit
) {
    if (actions == null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp), content = text)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 560.dp) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), content = text)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        } else Row(verticalAlignment = align, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp), content = text)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    }
}

@Composable
internal fun Divider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(ui.border))
}

// ---------------------------------------------------------------- buttons

internal enum class ButtonKind { Primary, Outline, Secondary, Ghost, Destructive }
internal enum class ButtonSize(val height: Dp, val padding: Dp) { Small(32.dp, 12.dp), Default(36.dp, 16.dp), Large(44.dp, 24.dp) }

@Composable
internal fun UiButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Outline,
    size: ButtonSize = ButtonSize.Default,
    enabled: Boolean = true,
    icon: Glyph? = null,
    description: String? = null,
    contentPadding: Dp = size.padding,
) {
    val colors = ui
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(UiShape.md)
    val (fill, content, edge) = when (kind) {
        ButtonKind.Primary -> Triple(colors.primary.copy(alpha = if (hovered || pressed) 0.9f else 1f), colors.primaryForeground, null)
        ButtonKind.Destructive -> Triple(colors.destructive.copy(alpha = if (hovered) 0.9f else 1f), Color.White, null)
        ButtonKind.Secondary -> Triple(if (hovered) colors.secondary.copy(alpha = 0.8f) else colors.secondary, colors.foreground, null)
        ButtonKind.Outline -> Triple(if (hovered || pressed) colors.muted else colors.background, colors.foreground, colors.border)
        ButtonKind.Ghost -> Triple(if (hovered || pressed) colors.muted else Color.Transparent, colors.foreground, null)
    }
    val label = tr(text)
    Row(
        modifier
            .defaultMinSize(minHeight = size.height)
            .height(size.height)
            .clip(shape)
            .background(if (enabled) fill else fill.copy(alpha = fill.alpha * 0.5f))
            .then(if (edge != null) Modifier.border(1.dp, edge, shape) else Modifier)
            .then(if (focused) Modifier.border(2.dp, colors.ring, shape) else Modifier)
            .hoverable(interaction, enabled)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description?.let(::tr) ?: label }
            .padding(horizontal = contentPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val tint = if (enabled) content else content.copy(alpha = 0.5f)
        if (icon != null) UiIcon(icon, tint, if (label.isEmpty()) 18.dp else 16.dp)
        if (label.isNotEmpty()) UiText(
            label, if (size == ButtonSize.Small) UiType.buttonSmall else UiType.button, tint,
            translate = false, maxLines = 1
        )
    }
}

/** Square icon-only button (toolbar actions). */
@Composable
internal fun IconButton(glyph: Glyph, description: String, onClick: () -> Unit, enabled: Boolean = true, kind: ButtonKind = ButtonKind.Ghost) {
    // Square, without the text padding, so the icon keeps its full size.
    UiButton("", onClick, Modifier.width(32.dp), kind, ButtonSize.Small, enabled, glyph, description, contentPadding = 0.dp)
}

// ---------------------------------------------------------------- switch and fields

@Composable
internal fun UiSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true, label: String? = null) {
    val colors = ui
    // On sits at the end edge, which the layout mirrors for Persian.
    Box(
        Modifier
            .size(36.dp, 20.dp)
            .clip(CircleShape)
            .background(if (checked) colors.primary.copy(alpha = if (enabled) 1f else 0.5f) else colors.border)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics { if (label != null) contentDescription = tr(label) }
            .padding(2.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(Modifier.size(16.dp).clip(CircleShape).background(if (checked) Color.White else colors.mutedForeground))
    }
}

/** A labelled setting row: title, optional help and a switch at the end. */
@Composable
internal fun SwitchRow(title: String, description: String?, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            UiText(title, UiType.bodyStrong, if (enabled) ui.foreground else ui.mutedForeground)
            if (description != null) UiText(description, UiType.small, ui.mutedForeground)
        }
        UiSwitch(checked, onChange, enabled, title)
    }
}

@Composable
internal fun UiField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String? = null,
    enabled: Boolean = true,
    monospace: Boolean = true,
    secret: Boolean = false,
    singleLine: Boolean = true,
    minHeight: Dp = 36.dp,
) {
    val colors = ui
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(UiShape.md)
    val style = (if (monospace) UiType.mono else UiType.body).copy(
        color = if (enabled) colors.foreground else colors.mutedForeground,
        fontFamily = UiFonts.forText(value, monospace),
        textDirection = if (monospace) TextDirection.Ltr else TextDirection.Content,
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) UiText(label, UiType.caption.copy(fontWeight = FontWeight.Medium), colors.mutedForeground)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            enabled = enabled,
            singleLine = singleLine,
            textStyle = style,
            cursorBrush = SolidColor(colors.primary),
            interactionSource = interaction,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions.Default,
            modifier = Modifier.fillMaxWidth().semantics { if (label != null) contentDescription = tr(label) },
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = minHeight)
                        .clip(shape)
                        .background(colors.background)
                        .border(1.dp, if (focused) colors.ring else colors.border, shape)
                        .padding(horizontal = 12.dp, vertical = if (singleLine) 0.dp else 10.dp),
                    contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        UiText(placeholder, style, colors.mutedForeground.copy(alpha = 0.7f), monospace = monospace)
                    }
                    inner()
                }
            }
        )
    }
}

// ---------------------------------------------------------------- data display

/** Rows of label and value inside a bordered list, like WhiteAesther's detail tables. */
@Composable
internal fun KeyValues(rows: List<DesktopField>, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(UiShape.md)
    Column(modifier.fillMaxWidth().clip(shape).border(1.dp, ui.border, shape)) {
        rows.forEachIndexed { index, row ->
            if (index > 0) Divider()
            Row(Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                UiText(row.label, UiType.small, ui.mutedForeground, Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                UiText(row.value, UiType.mono, ui.foreground, monospace = true, translate = !looksLikeData(row.value))
            }
        }
    }
}

/** Addresses, numbers and paths are data; everything else may be an English phrase to translate. */
internal fun looksLikeData(value: String) = value.any(Char::isDigit) || '\\' in value || '/' in value || ':' in value

/** Small stat block (WhiteAesther's CORE / TRANSPORT / EDGE / LATENCY tiles). */
@Composable
internal fun StatTile(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = ui.foreground, data: Boolean = false) {
    Column(modifier.surface(ui).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Legend(label)
        UiText(value, UiType.cardTitle, valueColor, translate = !data, maxLines = 1)
    }
}

@Composable
internal fun Badge(text: String, color: Color = ui.mutedForeground, translate: Boolean = true) {
    val shape = RoundedCornerShape(UiShape.sm)
    Box(Modifier.clip(shape).background(color.copy(alpha = 0.12f)).border(1.dp, color.copy(alpha = 0.3f), shape)
        .padding(horizontal = 8.dp, vertical = 2.dp)) {
        UiText(text, UiType.caption.copy(fontWeight = FontWeight.SemiBold), color, translate = translate, maxLines = 1)
    }
}

/** Two or more options in a track, the active one raised. */
@Composable
internal fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(UiShape.md)
    Row(Modifier.clip(shape).background(ui.muted).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEachIndexed { index, option ->
            val active = index == selected
            Box(
                Modifier.height(30.dp).clip(RoundedCornerShape(UiShape.sm))
                    .background(if (active) ui.background else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(index) }
                    .semantics { contentDescription = tr(option) }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) { UiText(option, UiType.buttonSmall, if (active) ui.foreground else ui.mutedForeground) }
        }
    }
}

/** Latency samples as a sparkline; gaps are probes that got no answer. */
@Composable
internal fun Sparkline(samples: List<Double?>, modifier: Modifier = Modifier) {
    val colors = ui
    Canvas(modifier) {
        val values = samples.takeLast(48)
        val measured = values.filterNotNull()
        val baseline = size.height - 1f
        drawLine(colors.border, Offset(0f, baseline), Offset(size.width, baseline), 1f)
        if (measured.isEmpty()) return@Canvas
        val top = maxOf(measured.max() * 1.2, 40.0)
        // Samples spread over the full width; the newest sits at the right edge.
        val step = size.width / maxOf(values.size - 1, 1)
        val offset = 0f
        var previous: Offset? = null
        val area = Path()
        values.forEachIndexed { index, value ->
            if (value == null) {
                previous?.let { area.lineTo(it.x, baseline) }
                previous = null
                return@forEachIndexed
            }
            val point = Offset(offset + index * step, (size.height - (value / top * size.height)).toFloat().coerceIn(2f, baseline))
            previous?.let { drawLine(colors.primary, it, point, 2f, StrokeCap.Round) }
            if (previous == null) { area.moveTo(point.x, baseline); area.lineTo(point.x, point.y) } else area.lineTo(point.x, point.y)
            previous = point
        }
        previous?.let { area.lineTo(it.x, baseline) }
        area.close()
        drawPath(area, Brush.verticalGradient(listOf(colors.primary.copy(alpha = 0.18f), Color.Transparent)))
        val last = values.indexOfLast { it != null }
        if (last >= 0) {
            val y = (size.height - (values[last]!! / top * size.height)).toFloat().coerceIn(2f, baseline)
            drawCircle(colors.primary, 3.5f, Offset(offset + last * step, y))
        }
    }
}

// ---------------------------------------------------------------- icons

/** Line icons on a 24-unit grid, drawn here so they match across Windows and Linux. */
internal enum class Glyph {
    Zap, Layers, Globe, Gamepad, Settings, Power, Sun, Moon, Back, Plus, Upload, Copy, Trash, Refresh, Check, Search, Shield, Close, Activity
}

@Composable
internal fun UiIcon(glyph: Glyph, tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) { drawGlyph(glyph, tint) }
    }
}

private fun DrawScope.drawGlyph(glyph: Glyph, tint: Color) {
    val stroke = Stroke(width = 1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun path(build: Path.() -> Unit) = drawPath(Path().apply(build), tint, style = stroke)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(tint, Offset(x1, y1), Offset(x2, y2), 1.9f, StrokeCap.Round)
    fun circle(cx: Float, cy: Float, r: Float) = drawCircle(tint, r, Offset(cx, cy), style = stroke)
    when (glyph) {
        Glyph.Zap -> path { moveTo(13f, 2f); lineTo(4f, 14f); lineTo(11f, 14f); lineTo(10f, 22f); lineTo(19f, 10f); lineTo(12f, 10f); close() }
        Glyph.Layers -> {
            path { moveTo(12f, 3f); lineTo(21f, 8f); lineTo(12f, 13f); lineTo(3f, 8f); close() }
            path { moveTo(3f, 13f); lineTo(12f, 18f); lineTo(21f, 13f) }
        }
        Glyph.Globe -> {
            circle(12f, 12f, 9f)
            drawOval(tint, Offset(8f, 3f), Size(8f, 18f), style = stroke)
            line(3f, 12f, 21f, 12f)
        }
        Glyph.Gamepad -> {
            drawRoundRect(tint, Offset(2f, 7f), Size(20f, 11f), CornerRadius(5f), style = stroke)
            line(7f, 10.5f, 7f, 14.5f); line(5f, 12.5f, 9f, 12.5f)
            drawCircle(tint, 1.2f, Offset(15.5f, 11.5f)); drawCircle(tint, 1.2f, Offset(18f, 14f))
        }
        Glyph.Settings -> {
            circle(12f, 12f, 3f)
            circle(12f, 12f, 7f)
            for (i in 0 until 8) {
                val a = Math.PI / 4 * i
                line(12f + 7f * Math.cos(a).toFloat(), 12f + 7f * Math.sin(a).toFloat(), 12f + 9.5f * Math.cos(a).toFloat(), 12f + 9.5f * Math.sin(a).toFloat())
            }
        }
        Glyph.Power -> {
            drawArc(tint, -60f, 300f, false, Offset(4f, 5f), Size(16f, 16f), style = stroke)
            line(12f, 2.5f, 12f, 11f)
        }
        Glyph.Sun -> {
            circle(12f, 12f, 4.5f)
            for (i in 0 until 8) {
                val a = Math.PI / 4 * i
                line(12f + 7.5f * Math.cos(a).toFloat(), 12f + 7.5f * Math.sin(a).toFloat(), 12f + 10.5f * Math.cos(a).toFloat(), 12f + 10.5f * Math.sin(a).toFloat())
            }
        }
        Glyph.Moon -> path { moveTo(20f, 14.5f); cubicTo(15f, 16f, 9f, 11f, 10.5f, 4f); cubicTo(6f, 5f, 3f, 9f, 3.5f, 13.5f); cubicTo(4f, 18f, 8f, 21f, 12.5f, 21f); cubicTo(16f, 21f, 19f, 18.5f, 20f, 14.5f); close() }
        Glyph.Back -> { line(19f, 12f, 5f, 12f); path { moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f) } }
        Glyph.Plus -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
        Glyph.Upload -> {
            path { moveTo(4f, 15f); lineTo(4f, 20f); lineTo(20f, 20f); lineTo(20f, 15f) }
            line(12f, 15f, 12f, 4f); path { moveTo(7f, 9f); lineTo(12f, 4f); lineTo(17f, 9f) }
        }
        Glyph.Copy -> {
            drawRoundRect(tint, Offset(8f, 8f), Size(13f, 13f), CornerRadius(2f), style = stroke)
            path { moveTo(5f, 15f); lineTo(4f, 15f); quadraticBezierTo(3f, 15f, 3f, 14f); lineTo(3f, 4f); quadraticBezierTo(3f, 3f, 4f, 3f); lineTo(14f, 3f); quadraticBezierTo(15f, 3f, 15f, 4f); lineTo(15f, 5f) }
        }
        Glyph.Trash -> {
            line(3f, 6f, 21f, 6f)
            path { moveTo(19f, 6f); lineTo(18f, 20f); quadraticBezierTo(18f, 21f, 17f, 21f); lineTo(7f, 21f); quadraticBezierTo(6f, 21f, 6f, 20f); lineTo(5f, 6f) }
            path { moveTo(9f, 6f); lineTo(9f, 3.5f); lineTo(15f, 3.5f); lineTo(15f, 6f) }
        }
        Glyph.Refresh -> {
            drawArc(tint, 20f, 290f, false, Offset(4f, 4f), Size(16f, 16f), style = stroke)
            path { moveTo(20f, 4f); lineTo(20f, 10f); lineTo(14f, 10f) }
        }
        Glyph.Check -> path { moveTo(4f, 12.5f); lineTo(9.5f, 18f); lineTo(20f, 6.5f) }
        Glyph.Search -> { circle(11f, 11f, 7f); line(16f, 16f, 21f, 21f) }
        Glyph.Shield -> path { moveTo(12f, 2.5f); lineTo(20f, 5.5f); lineTo(20f, 11.5f); cubicTo(20f, 16.5f, 16.5f, 20f, 12f, 21.5f); cubicTo(7.5f, 20f, 4f, 16.5f, 4f, 11.5f); lineTo(4f, 5.5f); close() }
        Glyph.Close -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
        Glyph.Activity -> path { moveTo(2f, 12f); lineTo(6f, 12f); lineTo(9f, 4f); lineTo(15f, 20f); lineTo(18f, 12f); lineTo(22f, 12f) }
    }
}

// ---------------------------------------------------------------- page scaffolding

/** Page title and muted description with optional actions, WhiteAesther's "Status" header. */
@Composable
internal fun PageHeader(title: String, description: String, actions: (@Composable RowScope.() -> Unit)? = null) {
    AdaptiveHeader(actions, Alignment.Top) {
        UiText(title, UiType.pageTitle)
        UiText(description, UiType.body, ui.mutedForeground)
    }
}

@Composable
internal fun Notice(text: String, translate: Boolean = true) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(UiShape.md)).background(ui.muted.copy(alpha = 0.5f)).padding(14.dp)) {
        UiText(text, UiType.small, ui.mutedForeground, translate = translate)
    }
}

internal fun Modifier.hoverRow(colors: UiColors, selected: Boolean, interaction: MutableInteractionSource, hovered: Boolean): Modifier =
    this.background(if (selected) colors.primary.copy(alpha = 0.10f) else if (hovered) colors.muted.copy(alpha = 0.6f) else Color.Transparent)
        .hoverable(interaction)

package com.whitegame.app.ui.components

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.style.TextDirection
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.hasPersian
import com.whitegame.app.i18n.tr

/**
 * Material Text that shows the current language. Screens import this instead of material3.Text,
 * so every literal is translated on display; data without a translation passes through as is.
 */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    style: TextStyle = LocalTextStyle.current
) {
    val shown = tr(text)
    // Latin data in a Persian layout (names like "403.online", hosts) keeps its own reading order.
    val shaped = if (Tr.isRtl && !hasPersian(shown)) style.copy(textDirection = TextDirection.Ltr) else style
    androidx.compose.material3.Text(
        shown, modifier, color = color, fontSize = fontSize, fontWeight = fontWeight,
        textAlign = textAlign, overflow = overflow, softWrap = softWrap, maxLines = maxLines, style = shaped
    )
}

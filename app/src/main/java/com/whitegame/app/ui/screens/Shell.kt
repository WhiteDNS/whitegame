package com.whitegame.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Translate
import android.app.Activity
import com.whitegame.app.i18n.Language
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.tr
import com.whitegame.app.ui.theme.LanguageMode
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import com.whitegame.app.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whitegame.app.ui.components.IconAction
import com.whitegame.app.ui.components.glass
import com.whitegame.app.ui.theme.AccentBrush
import com.whitegame.app.ui.theme.Glow
import com.whitegame.app.ui.theme.Ink
import com.whitegame.app.ui.theme.OnAccent
import com.whitegame.app.ui.theme.ThemeMode
import com.whitegame.app.ui.theme.Trace
import com.whitegame.app.ui.theme.Trace2
import com.whitegame.app.ui.theme.Trace3

private enum class Destination(val label: String, val icon: ImageVector) {
    Connect("Connect", Icons.Outlined.Bolt),
    Tunnels("Tunnels", Icons.Outlined.Layers),
    Network("Network", Icons.Outlined.Insights),
    Device("Device", Icons.Outlined.PhoneAndroid)
}

@Composable
fun Root() {
    var destination by rememberSaveable { mutableStateOf(Destination.Connect.name) }
    val current = runCatching { Destination.valueOf(destination) }.getOrDefault(Destination.Connect)

    // Only the status bar is inset here (screens must not add it again); the nav handles its own.
    Scaffold(
        modifier = Modifier.background(Ink).drawBehind {
            drawRect(Brush.radialGradient(listOf(Glow, Color.Transparent),
                center = Offset(size.width / 2f, size.height * 0.12f), radius = size.width * 0.9f))
        },
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.statusBars,
        bottomBar = { NavBar(current) { destination = it.name } }
    ) { padding ->
        // Content runs under the glass nav; scroll containers end with this much space instead.
        CompositionLocalProvider(LocalNavClearance provides padding.calculateBottomPadding() + 16.dp) {
        Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            AnimatedContent(
                targetState = current,
                transitionSpec = {
                    (fadeIn(tween(160)) + slideInVertically { it / 24 }) togetherWith
                        fadeOut(tween(110))
                },
                label = "destination"
            ) { screen ->
                when (screen) {
                    Destination.Connect -> ConnectScreen(
                        onOpenTunnels = { destination = Destination.Tunnels.name }
                    )
                    Destination.Tunnels -> TunnelsScreen()
                    Destination.Network -> NetworkScreen()
                    Destination.Device -> DeviceScreen()
                }
            }
        }
        }
    }
}

/** Bottom space a scrolling screen needs so its last item clears the floating nav. */
val LocalNavClearance = compositionLocalOf { 120.dp }

/** Floating glass pill; the active destination is filled emerald. */
@Composable
private fun NavBar(current: Destination, onSelect: (Destination) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp)
            .height(64.dp)
            .glass(CircleShape, overText = true)
            .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Destination.values().forEach { d ->
            NavItem(d, d == current) { onSelect(d) }
        }
    }
}

@Composable
private fun RowScope.NavItem(destination: Destination, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) OnAccent else Trace2
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(CircleShape)
            .then(if (selected) Modifier.background(AccentBrush) else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
                onClick = onClick
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(destination.icon, null, Modifier.size(20.dp), tint = tint)
        Spacer(Modifier.height(2.dp))
        Text(
            tr(destination.label), color = tint, maxLines = 1,
            style = com.whitegame.app.ui.theme.Type.small.copy(
                fontSize = 11.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            )
        )
    }
}

/** Shared page frame: a title block over scrollable content, with the app's edge margin. */
@Composable
fun ScreenHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr(title), color = Trace, style = com.whitegame.app.ui.theme.Type.display)
            Spacer(Modifier.height(4.dp))
            Text(tr(subtitle), color = Trace3, style = com.whitegame.app.ui.theme.Type.small)
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
        val context = LocalContext.current
        IconAction(
            Icons.Outlined.Translate,
            if (Tr.language == Language.PERSIAN) "Switch to English" else "Switch to Persian",
            onClick = { (context as? Activity)?.let(LanguageMode::toggle) }
        )
        IconAction(
            if (ThemeMode.dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
            if (ThemeMode.dark) "Switch to day mode" else "Switch to dark mode",
            onClick = { ThemeMode.toggle(context) }
        )
    }
}

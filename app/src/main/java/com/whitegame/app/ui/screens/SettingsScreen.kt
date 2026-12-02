package com.whitegame.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whitegame.app.i18n.Language
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.tr
import com.whitegame.app.connection.PingTarget
import com.whitegame.app.log.EventLog
import com.whitegame.app.log.LogEntry
import com.whitegame.app.log.LogLevel
import com.whitegame.app.ui.components.DataRow
import com.whitegame.app.ui.components.EmptyState
import com.whitegame.app.ui.components.Field
import com.whitegame.app.ui.components.Hairline
import com.whitegame.app.ui.components.Quality
import com.whitegame.app.ui.components.RowGroup
import com.whitegame.app.ui.components.SecondaryButton
import com.whitegame.app.ui.components.SectionHeader
import com.whitegame.app.ui.components.StatusPill
import com.whitegame.app.ui.components.Text
import com.whitegame.app.ui.components.ToggleRow
import com.whitegame.app.ui.components.VSpace
import com.whitegame.app.ui.theme.LanguageMode
import com.whitegame.app.ui.theme.Space
import com.whitegame.app.ui.theme.ThemeMode
import com.whitegame.app.ui.theme.Trace
import com.whitegame.app.ui.theme.Trace2
import com.whitegame.app.ui.theme.Trace3
import com.whitegame.app.ui.theme.Type
import com.whitegame.app.viewmodel.ConnectionViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Connection behaviour, appearance and the event log; replaces the old Device tab. */
@Composable
fun SettingsScreen(vm: ConnectionViewModel = hiltViewModel()) {
    val log by EventLog.entries.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val selectedApps by vm.selectedApps.collectAsStateWithLifecycle()
    var choosingApps by remember { mutableStateOf(false) }
    if (choosingApps) SelectedAppsDialog(selectedApps, onDismiss = { choosingApps = false }) { apps ->
        vm.updateSelectedApps(apps)
        choosingApps = false
    }
    // Re-read on every resume: the answer comes back from a system screen.
    var unrestricted by remember { mutableStateOf(ignoresBatteryLimits(context)) }
    LifecycleResumeEffect(Unit) {
        unrestricted = ignoresBatteryLimits(context)
        onPauseOrDispose { }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Space.edge, end = Space.edge, bottom = LocalNavClearance.current),
        verticalArrangement = Arrangement.spacedBy(Space.sm)
    ) {
        item {
            VSpace(Space.sm)
            ScreenHeader(title = "Settings", subtitle = "Connection behaviour, language and the event log")
            VSpace(Space.md)
            SectionHeader("Connection", "Applies to the next connection")
        }
        item {
            RowGroup {
                DataRow(
                    "Apps using the tunnel",
                    selectedApps?.let { tr("%s selected", it.size) } ?: tr("Profile routing"),
                    onClick = { choosingApps = true }
                )
                Hairline()
                ToggleRow(
                    title = "Switch on timeout",
                    description = "Moves to the next fastest saved tunnel the moment the current one times out or stops answering",
                    checked = vm.failover,
                    onCheckedChange = vm::updateFailover
                )
                Hairline()
                ToggleRow(
                    title = "Competitive mode",
                    description = "Only your games use the tunnel, with faster drop detection and a 15 s keepalive",
                    checked = vm.competitive,
                    onCheckedChange = vm::updateCompetitive
                )
                Hairline()
                ToggleRow(
                    title = "Bypass SNI filtering",
                    description = "Splits the first TLS packet of Xray configs so filters cannot read the server name (TLS fragment)",
                    checked = vm.tlsFragment,
                    onCheckedChange = vm::updateTlsFragment
                )
                Hairline()
                ToggleRow(
                    title = "Reconnect automatically",
                    description = "Retries up to 3 times when the handshake goes stale",
                    checked = vm.autoReconnect,
                    onCheckedChange = vm::updateAutoReconnect
                )
                Hairline()
                ToggleRow(
                    title = "Block unused IP families",
                    description = "WireGuard and AmneziaWG block unused IPv4 or IPv6 while the tunnel is active.",
                    checked = vm.killSwitch,
                    onCheckedChange = vm::updateKillSwitch
                )
                Hairline()
                ToggleRow(
                    title = "Ignore battery restrictions",
                    description = "Stops Android from pausing the tunnel, live ping and console sharing when the screen is off",
                    checked = unrestricted,
                    onCheckedChange = { openBatterySettings(context, ask = it) }
                )
            }
        }
        item {
            VSpace(Space.sm)
            SectionHeader("Live ping", "Shown in the notification while you play")
        }
        item {
            RowGroup {
                DataRow("Follows", tr(vm.pingTarget.name), valueStyle = Type.body)
                Hairline()
                Text(
                    "Pick your game with Follow in match under Network › Games. The ping samples that game's servers through the tunnel every 2 s.",
                    color = Trace3, style = Type.small,
                    modifier = Modifier.padding(horizontal = Space.lg, vertical = 10.dp)
                )
                if (vm.pingTarget != PingTarget.DEFAULT) {
                    Hairline()
                    DataRow("Reset to Cloudflare", "", onClick = vm::resetPingTarget)
                }
            }
        }
        item {
            VSpace(Space.sm)
            SectionHeader("Share with console", "PlayStation and other consoles with a proxy setting")
        }
        item {
            RowGroup {
                ToggleRow(
                    title = "Share tunnel over Wi-Fi",
                    description = "Runs an HTTP proxy on this phone while a WireGuard tunnel is connected. Only devices on your local network can use it.",
                    checked = vm.share,
                    onCheckedChange = vm::updateShare
                )
                val info = vm.shareInfo
                if (info?.error != null) {
                    Hairline()
                    Text(tr(info.error), color = Trace2, style = Type.small,
                        modifier = Modifier.padding(horizontal = Space.lg, vertical = 10.dp))
                } else if (info != null) {
                    // One row per reachable address, ready to copy into a PC, console or router.
                    if (info.addresses.isEmpty()) {
                        Hairline()
                        DataRow("Proxy server", tr("Join Wi-Fi or turn on hotspot"))
                    }
                    info.addresses.forEach { address ->
                        Hairline()
                        DataRow(
                            "Proxy server", "$address:${info.port}",
                            onClick = { copyToClipboard(context, "Proxy", "$address:${info.port}") },
                            trailing = { Icon(Icons.Outlined.ContentCopy, tr("Copy proxy address"), Modifier.size(16.dp), tint = Trace3) }
                        )
                    }
                    Hairline()
                    DataRow("Devices using it", info.clients.toString())
                } else if (vm.share) {
                    Hairline()
                    Text("Starts when a WireGuard or AmneziaWG tunnel connects.", color = Trace2, style = Type.small,
                        modifier = Modifier.padding(horizontal = Space.lg, vertical = 10.dp))
                }
                if (vm.share) {
                    Hairline()
                    Text(
                        "Enter one address above as the proxy on the device. PC (Windows): Settings › Network & internet › Proxy › Manual proxy setup. PlayStation: Settings › Network › Set Up Internet Connection › your network › Advanced Settings › Proxy Server › Use. Xbox has no proxy setting: use the desktop app's sharing. Router: only models with an HTTP proxy option can use it. Store, login, chat and downloads go through the tunnel; game traffic over UDP does not.",
                        color = Trace3, style = Type.small,
                        modifier = Modifier.padding(horizontal = Space.lg, vertical = 10.dp)
                    )
                }
            }
        }
        item {
            VSpace(Space.sm)
            SectionHeader("Appearance")
        }
        item {
            RowGroup {
                DataRow(
                    "Language",
                    if (Tr.language == Language.PERSIAN) Language.PERSIAN.nativeName else Language.ENGLISH.nativeName,
                    valueStyle = Type.body,
                    onClick = { (context as? Activity)?.let(LanguageMode::toggle) }
                )
                Hairline()
                DataRow(
                    "Theme", if (ThemeMode.dark) "Dark" else "Light", valueStyle = Type.body,
                    onClick = { ThemeMode.toggle(context) }
                )
                Hairline()
                // Stamped by the release pipeline, so it always matches the published release.
                DataRow("App version", remember {
                    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
                })
            }
        }
        item {
            VSpace(Space.sm)
            SectionHeader("Log", "Connections, drops, switches and DNS changes since the app opened")
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                SecondaryButton(
                    "Copy log", onClick = { clipboard.setText(AnnotatedString(EventLog.export())) },
                    icon = Icons.Outlined.ContentCopy, enabled = log.isNotEmpty(),
                    modifier = Modifier.weight(1f), height = 44.dp
                )
                SecondaryButton(
                    "Clear", onClick = EventLog::clear, icon = Icons.Outlined.DeleteSweep,
                    enabled = log.isNotEmpty(), modifier = Modifier.weight(1f), height = 44.dp
                )
            }
        }
        if (log.isEmpty()) {
            item { RowGroup { EmptyState("No events yet", "Connect a tunnel or apply a DNS and events appear here.") } }
        } else {
            item {
                RowGroup {
                    log.forEachIndexed { i, entry ->
                        if (i > 0) Hairline()
                        LogRow(entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedAppsDialog(current: Set<String>?, onDismiss: () -> Unit, onSave: (Set<String>?) -> Unit) {
    val context = LocalContext.current
    var installed by remember { mutableStateOf<Map<String, String>?>(null) }
    var selected by remember { mutableStateOf(current.orEmpty()) }
    var search by remember { mutableStateOf("") }
    LaunchedEffect(context) {
        installed = withContext(Dispatchers.IO) {
            val packages = context.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            packages.queryIntentActivities(launcher, 0).asSequence()
                .filter { it.activityInfo.packageName != context.packageName }
                .distinctBy { it.activityInfo.packageName }
                .associate { it.activityInfo.packageName to it.loadLabel(packages).toString() }
        }
    }
    val apps = installed.orEmpty()
    val rows = (apps.keys + current.orEmpty()).map { it to (apps[it] ?: it) }
        .filter { (id, label) -> label.contains(search.trim(), ignoreCase = true) || id.contains(search.trim(), ignoreCase = true) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { androidx.compose.material3.Text(tr("Apps using the tunnel")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text(tr("Only selected apps use the tunnel. Changes apply on the next connection."), color = Trace3, style = Type.small)
                Field("Search apps", search, { search = it }, placeholder = "Search apps")
                if (rows.isEmpty()) Text(tr(if (installed == null) "Loading apps…" else "No matching apps"), color = Trace3, style = Type.small)
                LazyColumn(Modifier.heightIn(max = 290.dp)) {
                    items(rows, key = { it.first }) { (id, label) ->
                        val checked = id in selected
                        Row(
                            Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) { enabled ->
                                selected = if (enabled) selected + id else selected - id
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Space.sm)
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            Text(label, style = Type.body)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(selected) }, enabled = selected.isNotEmpty() && selected.all(apps::containsKey)) {
                androidx.compose.material3.Text(tr("Save"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { androidx.compose.material3.Text(tr("Cancel")) }
            if (current != null) TextButton(onClick = { onSave(null) }) { androidx.compose.material3.Text(tr("Use profile routing")) }
        }
    )
}

private fun ignoresBatteryLimits(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

/**
 * Asking shows Android's own allow dialog. An app cannot restore the restriction itself, so
 * turning it back on opens the system list where the user changes it.
 */
private fun openBatterySettings(context: Context, ask: Boolean) {
    val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.packageName))
    val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    for (intent in if (ask) listOf(request, list) else listOf(list)) {
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Space.md)
    ) {
        Column(horizontalAlignment = Alignment.Start) {
            Text(EventLog.time(entry.at), color = Trace3, style = Type.monoSm)
            VSpace(4.dp)
            when (entry.level) {
                LogLevel.INFO -> StatusPill("Info", Quality.Good)
                LogLevel.WARN -> StatusPill("Switch", Quality.Caution)
                LogLevel.ERROR -> StatusPill("Error", Quality.Bad)
            }
        }
        Text(entry.text, color = Trace, style = Type.small, modifier = Modifier.weight(1f))
    }
}

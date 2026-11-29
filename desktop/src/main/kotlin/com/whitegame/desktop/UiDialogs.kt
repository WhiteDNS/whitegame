package com.whitegame.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import com.google.zxing.WriterException
import com.whitegame.app.connection.AwgConfig
import com.whitegame.app.connection.ConfigException
import com.whitegame.app.connection.Keys
import com.whitegame.app.connection.RelayPath
import com.whitegame.app.connection.encodeTunnelQr
import com.whitegame.app.connection.tunnelConfigFileName
import com.whitegame.app.i18n.tr
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI
import java.nio.file.Files

internal sealed interface DialogSpec {
    data class Message(val title: String, val text: String) : DialogSpec
    data class Confirm(val title: String, val text: String, val action: String, val onConfirm: () -> Unit) : DialogSpec
    data class EditDnsResolver(val resolver: DesktopDnsResolver?, val copy: Boolean) : DialogSpec
    data class EditRelay(val profile: DesktopProfile, val current: String) : DialogSpec
    data class EditProfile(val profile: DesktopProfile?) : DialogSpec
    data class ChooseProfile(val profiles: List<DesktopProfile>, val title: String, val choose: (DesktopProfile) -> Unit) : DialogSpec
    data object Enroll : DialogSpec
    data object Warp : DialogSpec
    data class Export(val profile: DesktopProfile) : DialogSpec
    data class Qr(val profile: DesktopProfile) : DialogSpec
}

/** Modal dialogs drawn inside the window, stacked so a confirmation can sit over an editor. */
internal class DialogHost(private val dispatch: (DesktopAction) -> Unit) {
    val stack = mutableStateListOf<DialogSpec>()
    var frame: Frame? = null

    fun show(spec: DialogSpec) { stack += spec }
    fun close() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    fun message(text: String, title: String) = show(DialogSpec.Message(title, text))
    fun confirm(text: String, title: String, action: String = "Delete", onConfirm: () -> Unit) =
        show(DialogSpec.Confirm(title, text, action, onConfirm))

    fun copy(value: String) {
        runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(value), null) }
            .onFailure { message("The clipboard is temporarily unavailable.", "Copy") }
    }

    /** The system's own open dialog; [read] gets the file name without extension and its text. */
    fun openConfig(read: (String, String) -> Unit) {
        val picker = FileDialog(frame, tr("Open tunnel config"), FileDialog.LOAD).apply {
            setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in setOf("conf", "json", "txt") }
            isVisible = true
        }
        val file = picker.file?.let { File(picker.directory, it) } ?: return
        val text = runCatching { Files.readString(file.toPath()) }.getOrElse {
            message("Could not read the selected file as UTF-8 text.", "Open config")
            return
        }
        read(file.nameWithoutExtension, text)
    }

    fun saveConfig(profile: DesktopProfile) {
        val picker = FileDialog(frame, tr("Save tunnel config"), FileDialog.SAVE).apply {
            file = tunnelConfigFileName(profile.name)
            isVisible = true
        }
        val chosen = picker.file?.let { File(picker.directory, it) } ?: return
        val destination = if (chosen.name.endsWith(".conf", ignoreCase = true)) chosen else File(chosen.parentFile, chosen.name + ".conf")
        // The system dialog already asked before replacing a file it showed; this covers the added extension.
        fun write() = runCatching { Files.writeString(destination.toPath(), profile.config) }
            .onFailure { message("Could not save the selected file.", "Export config") }
        if (destination != chosen && destination.exists()) confirm(tr("Replace %s?", destination.name), "Save config", "Replace") { write() }
        else write()
    }

    internal fun submit(action: DesktopAction) = dispatch(action)
}

@Composable
internal fun DialogLayer(host: DialogHost, state: DesktopState) {
    host.stack.forEachIndexed { index, spec ->
        val top = index == host.stack.lastIndex
        Box(
            Modifier.fillMaxSize().background(ui.background.copy(alpha = if (index == 0) 0.78f else 0.5f))
                .clickable(remember { MutableInteractionSource() }, indication = null) { if (top) host.close() },
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.padding(24.dp).widthIn(max = if (spec is DialogSpec.EditProfile) 680.dp else 480.dp).fillMaxWidth()
                    .surface(ui).clickable(remember { MutableInteractionSource() }, indication = null) {}
            ) { DialogContent(spec, host, state) }
        }
    }
}

/** Shared frame: title with a close button, a scrolling body, and the action row. */
@Composable
private fun DialogFrame(
    title: String,
    host: DialogHost,
    error: String? = null,
    primary: Pair<String, () -> Unit>? = null,
    primaryEnabled: Boolean = true,
    destructive: Boolean = false,
    body: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            UiText(title, UiType.cardTitle, modifier = Modifier.weight(1f), translate = false)
            IconButton(Glyph.Close, "Close", host::close)
        }
        Column(
            Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = body
        )
        if (error != null) UiText(error, UiType.small, ui.destructive)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
            UiButton(if (primary == null) "Close" else "Cancel", host::close, kind = if (primary == null) ButtonKind.Primary else ButtonKind.Outline)
            if (primary != null) UiButton(
                primary.first, primary.second, kind = if (destructive) ButtonKind.Destructive else ButtonKind.Primary, enabled = primaryEnabled
            )
        }
    }
}

@Composable
private fun DialogContent(spec: DialogSpec, host: DialogHost, state: DesktopState) {
    when (spec) {
        is DialogSpec.Message -> DialogFrame(tr(spec.title), host) { UiText(spec.text, UiType.body, ui.mutedForeground) }
        is DialogSpec.Confirm -> DialogFrame(tr(spec.title), host, primary = spec.action to {
            host.close()
            spec.onConfirm()
        }, destructive = spec.action == "Delete" || spec.action == "Remove") { UiText(spec.text, UiType.body, ui.mutedForeground) }
        is DialogSpec.EditDnsResolver -> EditDnsResolverDialog(spec, host)
        is DialogSpec.EditRelay -> EditRelayDialog(spec, host)
        is DialogSpec.EditProfile -> EditProfileDialog(spec, host)
        is DialogSpec.ChooseProfile -> DialogFrame(tr(spec.title), host) {
            Legend("Saved profiles")
            spec.profiles.forEach { profile ->
                ProfilePickRow(profile, profile.id == state.selectedId) {
                    host.close()
                    spec.choose(profile)
                }
            }
        }
        DialogSpec.Enroll -> EnrollDialog(host)
        DialogSpec.Warp -> WarpDialog(host)
        is DialogSpec.Export -> DialogFrame(tr("Export %s", spec.profile.name), host) {
            UiText("The exported file and QR code contain this tunnel’s private key.", UiType.body, ui.mutedForeground)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiButton("Save .conf", { host.saveConfig(spec.profile) }, kind = ButtonKind.Primary)
                UiButton("Show QR code", { host.show(DialogSpec.Qr(spec.profile)) })
            }
        }
        is DialogSpec.Qr -> QrDialog(spec.profile, host)
    }
}

@Composable
private fun ProfilePickRow(profile: DesktopProfile, current: Boolean, pick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().surface(ui, raised = false).clickable(onClick = pick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            UiText(profile.name, UiType.bodyStrong, translate = false)
            UiText("${profile.kind} · ${profile.endpoint.ifBlank { tr("No endpoint") }}", UiType.mono, ui.mutedForeground, translate = false, monospace = true)
        }
        if (current) UiIcon(Glyph.Check, ui.primary)
    }
}

@Composable
private fun EditDnsResolverDialog(spec: DialogSpec.EditDnsResolver, host: DialogHost) {
    var name by remember { mutableStateOf(spec.resolver?.name.orEmpty()) }
    var address by remember { mutableStateOf(spec.resolver?.address.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val id = spec.resolver?.takeUnless { spec.copy }?.id
    DialogFrame(tr(if (id == null) "Add DNS resolver" else "Edit DNS resolver"), host, error, "Save" to {
        val failure = runCatching { customDnsResolver(name, address) }.exceptionOrNull()
        if (failure == null) {
            host.submit(DesktopAction.SaveDnsResolver(name, address, id))
            host.close()
        } else error = tr(failure.message.orEmpty())
    }) {
        UiField(name, { name = it }, label = "Provider name", monospace = false)
        UiField(address, { address = it }, label = "IPv4 or IPv6 address", placeholder = "1.1.1.1")
    }
}

@Composable
private fun EditRelayDialog(spec: DialogSpec.EditRelay, host: DialogHost) {
    var address by remember { mutableStateOf(spec.current) }
    var error by remember { mutableStateOf<String?>(null) }
    DialogFrame(tr("Relay for %s", spec.profile.name), host, error, "Save" to {
        val failure = runCatching {
            if (address.isNotBlank()) RelayPath.apply(AwgConfig.parse(spec.profile.config), address)
        }.exceptionOrNull()
        if (failure == null) {
            host.submit(DesktopAction.SetRelay(spec.profile.id, address.trim()))
            host.close()
        } else error = tr(failure.message.orEmpty())
    }) {
        UiText("Run server/relay.py on a host with a better route, then enter its host:port. Leave blank to connect directly.", UiType.body, ui.mutedForeground)
        UiField(address, { address = it }, label = "Relay", placeholder = "relay.example.com:51820")
    }
}

@Composable
private fun EditProfileDialog(spec: DialogSpec.EditProfile, host: DialogHost) {
    val profile = spec.profile
    var name by remember { mutableStateOf(profile?.name.orEmpty()) }
    val draft = remember { ConfigDraft(profile?.config.orEmpty(), profile != null && profile.kind != "Xray") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    DialogFrame(
        if (profile == null) tr("New tunnel") else tr("Edit %s", profile.name), host, error,
        "Save" to save@{
            if (saving) return@save
            val text = try { draft.text() } catch (e: ConfigException) {
                error = tr(e.message ?: "Could not read the config draft.")
                return@save
            }
            saving = true
            host.submit(DesktopAction.SaveProfile(name, text, profile?.id) { message ->
                saving = false
                if (message == null) host.close() else error = tr(message)
            })
        }, primaryEnabled = !saving
    ) {
        UiField(name, { name = it }, label = "Profile name", monospace = false)
        Segmented(listOf("WireGuard fields", "Config text"), if (draft.fieldsMode) 0 else 1) { index ->
            error = (if (index == 0) draft.showFields() else draft.showText())?.let(::tr)
        }
        if (draft.fieldsMode) {
            draft.sections.forEachIndexed { sectionIndex, section ->
                Column(Modifier.fillMaxWidth().surface(ui, raised = false).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    UiText(section.title, UiType.bodyStrong, translate = false)
                    section.fields.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { field ->
                                UiField(
                                    draft.values[sectionIndex][field.key].orEmpty(),
                                    { draft.values[sectionIndex][field.key] = it },
                                    Modifier.weight(1f), label = field.key, secret = field.secret
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            UiField(draft.raw, { draft.raw = it }, singleLine = false, minHeight = 280.dp,
                placeholder = "[Interface] …", label = "Config text")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UiButton("WireGuard template", {
                fun fill() = draft.replace("[Interface]\nPrivateKey = ${Keys.generatePrivateKey()}\nAddress = 10.8.0.2/32\n\n" +
                    "[Peer]\nPublicKey = SERVER_PUBLIC_KEY\nAllowedIPs = 0.0.0.0/0, ::/0\n" +
                    "Endpoint = vpn.example.com:51820\nPersistentKeepalive = 25\n")
                if (draft.hasDraft()) host.confirm(tr("Replace the config text in this editor?"), "Replace text", "Replace") { fill() } else fill()
            }, size = ButtonSize.Small)
            UiButton("Open file", { host.openConfig { _, text -> draft.replace(text) } }, size = ButtonSize.Small, icon = Glyph.Upload)
            UiButton("Copy public key", {
                val text = try { draft.text() } catch (e: ConfigException) {
                    host.message(tr(e.message ?: "Check the WireGuard fields first."), "Public key")
                    return@UiButton
                }
                val key = runCatching { AwgConfig.parse(text).publicKey }.getOrElse {
                    privateKeyLine.find(text)?.groupValues?.get(1)?.let { runCatching { Keys.publicKeyOf(it) }.getOrNull() }
                }
                if (key == null) host.message(tr("Add or generate a WireGuard private key first."), "Public key") else host.copy(key)
            }, size = ButtonSize.Small, icon = Glyph.Copy)
        }
    }
}

private val privateKeyLine = Regex("(?im)^\\s*PrivateKey\\s*=\\s*([^\\s#]+)")

@Composable
private fun EnrollDialog(host: DialogHost) {
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("Self-hosted WireGuard") }
    DialogFrame(tr("Self-hosted WireGuard setup"), host, primary = "Create / refresh profile" to {
        host.submit(DesktopAction.Enroll(url.trim(), token.trim(), name.trim()))
        token = ""
        host.close()
    }) {
        UiText("Register this PC with your WireGuard provisioning server. The private key stays on this PC.", UiType.body, ui.mutedForeground)
        UiField(url, { url = it }, label = "Provisioning URL", placeholder = "https://provision.example.com")
        UiField(token, { token = it }, label = "Enrollment token", secret = true)
        UiField(name, { name = it }, label = "Profile name", monospace = false)
    }
}

@Composable
private fun WarpDialog(host: DialogHost) {
    var terms by remember { mutableStateOf(false) }
    var endpointTests by remember { mutableStateOf(true) }
    DialogFrame(tr("WARP setup"), host, primary = "Create WARP profile" to {
        host.submit(DesktopAction.CreateWarp(endpointTests))
        host.close()
    }, primaryEnabled = terms) {
        UiText("WARP registration sends the public key to Cloudflare. The private key stays on this PC.", UiType.body, ui.mutedForeground)
        UiButton("Read Cloudflare terms", {
            runCatching { Desktop.getDesktop().browse(URI("https://www.cloudflare.com/application/terms/")) }
                .onFailure { host.message(tr("Could not open the browser."), "Cloudflare terms") }
        }, size = ButtonSize.Small)
        SwitchRow("I accept Cloudflare’s terms", null, terms, { terms = it })
        SwitchRow("Test Cloudflare’s endpoints during setup", null, endpointTests, { endpointTests = it })
    }
}

@Composable
private fun QrDialog(profile: DesktopProfile, host: DialogHost) {
    val image = remember(profile.config) {
        try {
            val matrix = encodeTunnelQr(profile.config)
            BufferedImage(matrix.width, matrix.height, BufferedImage.TYPE_INT_RGB).apply {
                for (y in 0 until matrix.height) for (x in 0 until matrix.width) setRGB(x, y, if (matrix[x, y]) 0x000000 else 0xFFFFFF)
            }.toComposeImageBitmap()
        } catch (_: WriterException) {
            null
        }
    }
    DialogFrame(tr("%s QR code", profile.name), host) {
        if (image == null) UiText("This config is too large for a QR code. Save the .conf file instead.", UiType.body, ui.mutedForeground)
        else Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Image(image, tr("Tunnel configuration QR code"), Modifier.size(320.dp), filterQuality = FilterQuality.None)
        }
    }
}

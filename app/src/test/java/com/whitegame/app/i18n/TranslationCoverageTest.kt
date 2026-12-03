package com.whitegame.app.i18n

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keeps the Persian table complete for both apps: every prose literal and every tr() template in
 * the Android, desktop and shared sources needs an entry, and translations keep their placeholders.
 */
class TranslationCoverageTest {
    @After fun reset() { Tr.language = Language.ENGLISH }

    private val sources = listOf("src/main/java/com/whitegame/app", "../desktop/src/main/kotlin/com/whitegame/desktop")
        .map(::File).filter(File::isDirectory)

    @Test
    fun placeholdersSurviveTranslation() {
        val placeholder = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[sdfx%]")
        val broken = PERSIAN.filter { (en, fa) ->
            placeholder.findAll(en).map { it.value }.sorted().toList() != placeholder.findAll(fa).map { it.value }.sorted().toList()
        }
        assertTrue("Placeholders differ: ${broken.keys}", broken.isEmpty())
    }

    @Test
    fun everyUserFacingStringHasPersian() {
        assertTrue("Source folders not found from ${File(".").absolutePath}", sources.size == 2)
        val missing = sourceStrings().filter { it !in PERSIAN && it !in STAYS_ENGLISH }.sorted()
        assertTrue("Add Persian for:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    @Test
    fun persianFormatsWithLatinDigits() {
        Tr.language = Language.PERSIAN
        assertEquals("%s ثانیه پیش".replace("%s", "12"), tr("%ss ago", 12))
        assertEquals("Frankfurt WG", tr("Frankfurt WG"))
        Tr.language = Language.ENGLISH
        assertEquals("12s ago", tr("%ss ago", 12))
    }

    private fun sourceStrings(): Set<String> {
        val literal = Regex("(?<!\")\"((?:[^\"\\\\\\n]|\\\\.)*)\"(?!\")")
        val skipLine = Regex(
            "^\\s*(import |package |//|\\*|/\\*)|Log\\.[a-z]\\(|appendLine\\(|Regex\\(|\\.put\\(\"|optString\\(|getString\\(|" +
                "optJSONArray|optJSONObject|optInt|optLong|optBoolean|has\\(\"|getJSON|putExtra|setRequestProperty|System\\.getenv|" +
                "getProperty|startsWith\\(|endsWith\\(|contains\\(\"|substringAfter|substringBefore|split\\(|replace\\(|psLiteral|" +
                "ProcessBuilder|\"--|-NoProfile|equals\\(\""
        )
        val found = mutableSetOf<String>()
        for (root in sources) root.walkTopDown().filter { it.extension == "kt" && it.parentFile.name != "i18n" }.forEach { file ->
            val text = file.readText().replace(Regex("\"\"\"[\\s\\S]*?\"\"\"")) { "\n".repeat(it.value.count { c -> c == '\n' }) }
            for (line in text.lines()) {
                if (skipLine.containsMatchIn(line)) continue
                for (match in literal.findAll(line)) {
                    val raw = match.groupValues[1]
                    if (isProse(raw)) found += unescape(raw)
                }
            }
        }
        return found
    }

    private fun isProse(s: String): Boolean {
        if (s.length < 2 || !Regex("[A-Za-z]{2}").containsMatchIn(s)) return false
        if (Regex("^(https?|wss?|udp|tcp|vless|vmess|trojan|ss|hy2|hysteria2|tuic|wireguard|wg)://").containsMatchIn(s)) return false
        if (s.startsWith("/") || s.startsWith("%0") || s.startsWith("\\u")) return false
        if (Regex("[a-z0-9_.\\-:/#@+]+").matches(s) || Regex("[A-Z0-9_]+").matches(s)) return false
        if (Regex("[A-Za-z][A-Za-z0-9]*").matches(s) && s[0].isLowerCase()) return false
        if (Regex("\\$\\{|\\$[a-zA-Z]").containsMatchIn(s)) return false
        return s[0].isUpperCase() || ' ' in s.trim() || s.startsWith(" ·") || s.startsWith("\\n") || s.startsWith(" /")
    }

    private fun unescape(s: String) = s.replace("\\\"", "\"").replace("\\n", "\n").replace("\\t", "\t")
        .replace("\\$", "$").replace("\\\\", "\\")

    private companion object {
        /** Product, protocol, font and config-syntax names, unit formats and internal ids stay as written. */
        val STAYS_ENGLISH = setOf(
            "WireGuard", "AmneziaWG", "Xray", "Jc", "Jmin", "Jmax", "HeaderProtectionKey", "ContentPaddingAddition",
            "RekeyAfterTime", "RekeyTimeout", "RejectAfterTime", "KeepaliveTimeout", "MaxHandshakeAttempts",
            "RandomTrailers", "DisableCookies", "PublicKey", "AllowedIPs", "PersistentKeepalive", "PrivateKey", "HH:mm:ss",
            "400 Bad Request", "403 Forbidden", "502 Bad Gateway", "Wintun", "Ctrl", "Enter", "Proxy", "Shecan, 1.1.1.1…", "\" --service", "D:P(A;;GA;;;SY)(A;;GA;;;BA)(A;;GRGW;;;IU)", "DisplayName=", "WhiteGame.exe", "WhiteGameNetwork", "WhiteGame Network",
            "PresharedKey", "Interface", "ListenPort", "Reserved", "IncludedApplications", "ExcludedApplications",
            "DnsForwarder", "DNS ", "WhiteGameVpn", "XrayVpn", "%.1f GB", "%.1f MB", "%.0f KB", "%.1f MiB", "%.1f KiB",
            "ForceIPv4v6", "ForceIPv4", "ForceIPv6", "Shecan", "Cloudflare", "Google", "Mobile Legends", "Free Fire",
            " - Apps on Google Play", "HTTP ", "Cache-Control", "no-cache, no-store", "Accept-Encoding", "Server-Timing", "Proxy-Authorization",
            "Custom-UDP", "VLESS://", "VMESS://", "VMess", "TROJAN://", "Trojan", "SS://", "Shadowsocks", "Hysteria2",
            "TUIC://", "DNS-Endpoint", "DNS-Tunnel", "UTF-8", "yyyy-MM-dd HH:mm", "d MMM · HH:mm", "Mbps", "White²",
            "WireGuard | AmneziaWG | Xray", "WireGuard · AmneziaWG", "Android", "API ", "[Interface] …", "vless://… vmess://… trojan://… ss://…", "Jc / Jmin / Jmax",
            "WireGuard HTTPS", "Google Play", "VLESS ", "Trojan ", "VMess ", "Shadowsocks ", "Hysteria2 ",
            "[Peer]\nPublicKey = SERVER_PUBLIC_KEY\nAllowedIPs = 0.0.0.0/0, ::/0\n",
            "Endpoint = vpn.example.com:51820\nPersistentKeepalive = 25\n",
            "Cloudflare Security", "Cloudflare Family", "Google Public DNS", "Quad9", "Quad9 Unfiltered", "Quad9 ECS",
            "Linux", "Windows", "Segoe UI", "Inter", "Noto Sans", "Ubuntu", "Cantarell", "DejaVu Sans", "Cascadia Mono",
            "Consolas", "JetBrains Mono", "Ubuntu Mono", "DejaVu Sans Mono", "alt LEFT", "ProgramFiles(x86)",
            "ProgramFiles", "ProgramW6432", "Epic/EpicGamesLauncher/Data/Manifests", "Steam", "Epic Games",
            "AmneziaVPN", "SHA-256", "WhiteGame"
        )
    }
}

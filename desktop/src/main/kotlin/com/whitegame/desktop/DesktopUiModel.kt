package com.whitegame.desktop

import com.whitegame.app.i18n.Language
import com.whitegame.app.i18n.Tr
import com.whitegame.app.connection.PingStats
import com.whitegame.app.connection.PingTarget
import com.whitegame.app.connection.RelayPath
import com.whitegame.app.connection.ShareInfo
import com.whitegame.app.log.LogEntry
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.text.NumberFormat

internal fun interface DesktopActions {
    fun dispatch(action: DesktopAction)
}

internal sealed interface DesktopAction {
    data class Theme(val dark: Boolean) : DesktopAction
    data class SetLanguage(val language: Language) : DesktopAction
    data class SelectProfile(val id: String) : DesktopAction
    data class SaveProfile @JvmOverloads constructor(
        val name: String,
        val config: String,
        val id: String? = null,
        val complete: ((String?) -> Unit)? = null
    ) : DesktopAction
    data class ImportProfiles(val config: String, val name: String = "") : DesktopAction
    data class DeleteProfile(val id: String) : DesktopAction
    data object Connect : DesktopAction
    data object Disconnect : DesktopAction
    data class AutoReconnect(val enabled: Boolean) : DesktopAction
    data class KillSwitch(val enabled: Boolean) : DesktopAction
    data class Failover(val enabled: Boolean) : DesktopAction
    data class Competitive(val enabled: Boolean) : DesktopAction
    data class TlsFragment(val enabled: Boolean) : DesktopAction
    data class ConnectionMode(val mode: WindowsConnectionMode) : DesktopAction
    data object ClearLog : DesktopAction
    data class FollowGame(val id: String?) : DesktopAction
    data class SetRelay(val id: String, val address: String) : DesktopAction
    data class TestPaths(val id: String) : DesktopAction
    data class ShareThrough(val adapter: String?) : DesktopAction
    data object RefreshShareAdapters : DesktopAction
    data object CheckPublicIp : DesktopAction
    data class LanProxy(val enabled: Boolean) : DesktopAction
    data object AnalyzeNetwork : DesktopAction
    data class TestDns(val extraResolvers: String = "", val resolverId: String? = null) : DesktopAction
    data class SaveDnsResolver(val name: String, val address: String, val id: String? = null) : DesktopAction
    data class DeleteDnsResolver(val id: String) : DesktopAction
    data class ApplyDns(val address: String?) : DesktopAction
    data object DiscoverGames : DesktopAction
    data class TestGame(val id: String) : DesktopAction
    data class CompareGame(val id: String) : DesktopAction
    data class FindGameRoute(val id: String) : DesktopAction
    data class UpdateCatalog(val url: String) : DesktopAction
    data object RemoveNetworkService : DesktopAction
    data class AddGame(val name: String, val address: String) : DesktopAction
    data class RemoveGame(val id: String) : DesktopAction
    data class CreateWarp(val testEndpoints: Boolean) : DesktopAction
    data class ScanEndpoints(val endpoints: String) : DesktopAction
    data class UseEndpoint(val endpoint: String) : DesktopAction
    data class Enroll(val url: String, val token: String, val name: String) : DesktopAction
    data class LoadSubscription(val url: String) : DesktopAction
    data object RankSubscription : DesktopAction
    data class AddSubscriptionProfile(val id: String) : DesktopAction
    data object AddAllSubscriptionProfiles : DesktopAction
    data object Stop : DesktopAction
    data object Close : DesktopAction
}

internal enum class DesktopPhase(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    RECONNECTING("Reconnecting"),
    DISCONNECTING("Disconnecting"),
    FAILED("Failed");

    val isLive: Boolean get() = this == CONNECTING || this == CONNECTED || this == RECONNECTING
}

internal data class DesktopField(val label: String, val value: String)

/** A tunnel's Host Relay Path: the relay address and the measured round trip of each path. */
internal data class DesktopRelay(val address: String, val directMs: Long? = null, val relayMs: Long? = null) {
    val preferred: String get() = RelayPath.preferred(directMs, relayMs)
}

internal data class DesktopProfile(
    val id: String,
    val name: String,
    val kind: String,
    val endpoint: String,
    val config: String,
    val ipv4Default: Boolean,
    val ipv6Default: Boolean
) {
    val fullTunnel: Boolean get() = ipv4Default || ipv6Default
    val routeLabel: String get() = when {
        ipv4Default && ipv6Default -> "All traffic"
        ipv4Default -> "IPv4 default route"
        ipv6Default -> "IPv6 default route"
        else -> "Split by AllowedIPs"
    }

    fun probeHost(target: PingTarget): String? = when {
        !fullTunnel -> null
        target == PingTarget.DEFAULT && !ipv4Default -> "2606:4700:4700::1111"
        else -> target.hosts.firstOrNull()
    }

    fun routesProbeAddress(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> ipv4Default
        is Inet6Address -> ipv6Default
        else -> false
    }
}

internal data class DesktopMeasurement(
    val id: String,
    val name: String,
    val endpoint: String = "",
    val protocol: String = "",
    val latencyMs: Double? = null,
    val jitterMs: Double? = null,
    val lossPercent: Double? = null,
    val downloadMbps: Double? = null,
    val uploadMbps: Double? = null,
    val detail: String = "",
    val status: String = "",
    val canAdd: Boolean = false
)

internal fun measurementValue(value: Double?, unit: String, unavailable: String = "—"): String {
    if (value == null || !value.isFinite()) return unavailable
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
    val formatted = if (value > 0 && value < 0.01) "<${number.format(0.01)}" else number.format(value)
    return if (unit == "%") "$formatted%" else "$formatted $unit"
}

internal data class DesktopGame(
    val id: String,
    val title: String,
    val detail: String = "",
    val installed: Boolean = false,
    val canTest: Boolean = true,
    /** Added by the user, so it can be removed. */
    val custom: Boolean = false
)

internal data class DesktopState(
    val dark: Boolean = true,
    val language: Language = Tr.language,
    val profiles: List<DesktopProfile> = emptyList(),
    val selectedId: String? = null,
    val activeId: String? = null,
    val phase: DesktopPhase = DesktopPhase.DISCONNECTED,
    val connectionMessage: String = "Not connected",
    val recoveryRequired: Boolean = false,
    val busy: String? = null,
    val notice: String = "",
    val connectionSince: Long? = null,
    val latencyHistory: List<Double?> = emptyList(),
    val session: List<DesktopField> = emptyList(),
    val engineSummary: String = "",
    val autoReconnect: Boolean = true,
    val killSwitch: Boolean = false,
    val failover: Boolean = true,
    val competitive: Boolean = false,
    /** Splits the TLS ClientHello of Xray configs so SNI filtering cannot read the server name. */
    val tlsFragment: Boolean = true,
    val connectionMode: WindowsConnectionMode = WindowsConnectionMode.TUN,
    val activeConnectionMode: WindowsConnectionMode = WindowsConnectionMode.TUN,
    val proxyPort: Int? = null,
    val systemProxyApplied: Boolean? = null,
    val log: List<LogEntry> = emptyList(),
    val pingTarget: String = "Cloudflare",
    val pingProbe: String? = null,
    val pingStats: PingStats? = null,
    val relays: Map<String, DesktopRelay> = emptyMap(),
    val activePath: String? = null,
    val shareAdapter: String? = null,
    val shareAdapters: List<DesktopField> = emptyList(),
    val shareStatus: String? = null,
    /** Last public IP seen by Cloudflare, for DNS services that only answer registered IPs. */
    val publicIp: String? = null,
    val lanProxy: Boolean = false,
    val lanProxyInfo: ShareInfo? = null,
    val preferredDns: String? = null,
    val effectiveDns: List<String> = emptyList(),
    val systemDnsSession: Boolean = false,
    val optimizer: DesktopMeasurement? = null,
    val suggestedDns: DesktopMeasurement? = null,
    val resolvers: List<DesktopDnsResolver> = emptyList(),
    val dns: List<DesktopMeasurement> = emptyList(),
    val games: List<DesktopGame> = emptyList(),
    val gamesScanned: Boolean = false,
    val gameTests: List<DesktopMeasurement> = emptyList(),
    val gameRouteStatus: String? = null,
    val endpointTests: List<DesktopMeasurement> = emptyList(),
    val subscription: List<DesktopMeasurement> = emptyList(),
    val subscriptionUrl: String = "",
    val catalogUrl: String = "",
    val engines: List<DesktopField> = emptyList(),
    /** Windows only: whether the WhiteGame network service is installed and running. */
    val networkService: String? = null,
    /** The public IP and country Cloudflare saw for WhiteGame's request. */
    val exit: com.whitegame.app.network.PublicIp.Exit? = null,
    val proxyExit: com.whitegame.app.network.PublicIp.Exit? = null,
    val cloudflareIpv4OnTunnel: Boolean? = null,
    /** Whether this network answers DNS queries itself, so no DNS setting can take effect; null until checked. */
    val dnsInterception: com.whitegame.app.network.DnsInterception.Result? = null
) {
    val routeCheck: String?
        get() = pingProbe?.let {
            when {
                latencyHistory.isEmpty() -> "Waiting for route check"
                latencyHistory.last() == null -> "No response"
                else -> "Responded"
            }
        }

    val connectionLabel: String
        get() = if (phase == DesktopPhase.CONNECTED && (routeCheck != "Responded" || cloudflareBypassesTunnel)) {
            if (activeConnectionMode.usesTun) "Tunnel running" else "Proxy running"
        } else phase.label

    private val hasTunnelIpv4: Boolean
        get() = phase == DesktopPhase.CONNECTED && activeConnectionMode.usesTun &&
            profiles.any { it.id == activeId && it.ipv4Default }

    val cloudflareBypassesTunnel: Boolean
        get() = hasTunnelIpv4 && cloudflareIpv4OnTunnel == false

    val showsObservedIp: Boolean
        get() = hasTunnelIpv4 && (cloudflareIpv4OnTunnel == true || DesktopPlatform.linux && cloudflareIpv4OnTunnel == null)

    val showsProxyIp: Boolean
        get() = phase == DesktopPhase.CONNECTED && proxyPort != null

    fun modeFor(profile: DesktopProfile): WindowsConnectionMode = when {
        profile.kind != "Xray" -> WindowsConnectionMode.TUN
        DesktopPlatform.linux -> WindowsConnectionMode.PROXY
        else -> connectionMode
    }

    val appliedDns: String?
        get() = dnsAddressList(preferredDns)?.takeIf { dnsSelectionMatches(it, effectiveDns) }?.firstOrNull()
}

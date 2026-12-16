package com.whitegame.app.xray

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.whitegame.app.MainActivity
import com.whitegame.app.R
import com.whitegame.app.connection.selectedVpnPackages
import com.whitegame.app.network.PublicIp
import com.whitegame.app.network.RouteProbe
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.UUID
import com.whitegame.app.i18n.tr

/**
 * Full-device tunnel through the bundled Xray core.
 *
 * Runs in the `:xray` process. The AmneziaWG engine is a Go shared library too, and two Go
 * runtimes in one process is unsupported territory (signal handlers, thread state), so the
 * Xray core never loads next to it. State goes back to the app as broadcasts, which
 * [XrayBridge] turns into the same TunnelBus events the WireGuard service emits.
 */
class XrayVpnService : VpnService() {

    // One thread for lifecycle, so connect / disconnect / revoke never interleave.
    private val lifecycle = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val monitor = java.util.concurrent.ScheduledThreadPoolExecutor(2)
    private val monitorTasks = mutableListOf<ScheduledFuture<*>>()

    private var controller: CoreController? = null
    private var tun: ParcelFileDescriptor? = null
    private val statusBinder = Binder()
    private var session: String? = null
    @Volatile private var latestStartId = 0

    override fun onBind(intent: Intent): IBinder? =
        if (intent.action == ACTION_WATCH) statusBinder.takeIf { session != null } else super.onBind(intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_CONNECT -> {
                val connectSession = intent.getStringExtra(XrayBridge.EXTRA_SESSION)
                session = connectSession
                val id = intent.getStringExtra(EXTRA_ID).orEmpty()
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "Xray" }
                val config = intent.getStringExtra(EXTRA_CONFIG).orEmpty()
                val dns = intent.getStringArrayListExtra(EXTRA_DNS).orEmpty()
                val selectedApps = intent.getStringArrayListExtra(EXTRA_SELECTED_APPS)
                startForeground(NOTIF_ID, notification(name, "Connecting…"))
                lifecycle.execute { bringUp(startId, id, name, config, dns, selectedApps, connectSession) }
            }
            ACTION_DISCONNECT -> {
                if (session == null) session = intent.getStringExtra(XrayBridge.EXTRA_SESSION)
                stop(startId, user = intent.getBooleanExtra(EXTRA_USER, true))
            }
            else -> stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    private fun bringUp(
        startId: Int, id: String, name: String, config: String, dns: List<String>,
        selectedApps: List<String>?, connectSession: String?
    ) {
        if (latestStartId != startId) return
        bringDown()
        if (latestStartId != startId) return

        val core = try {
            Libv2ray.initCoreEnv(filesDir.absolutePath, "")
            Libv2ray.newCoreController(Callbacks)
        } catch (t: Throwable) {
            return fail(startId, tr("Xray core unavailable on this device: %s", tr(t.message ?: t.javaClass.simpleName)))
        }

        val appliedDns = arrayListOf<String>()
        val pfd = try {
            Builder().apply {
                setSession(name)
                setMtu(MTU)
                addAddress("172.19.0.1", 30)
                addRoute("0.0.0.0", 0)
                addAddress("fdfe:dcba:9876::1", 126)
                addRoute("::", 0)
                for (server in dns.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }) {
                    if (runCatching { addDnsServer(server) }.isSuccess) appliedDns += server
                }
                // The core's own sockets must leave outside the tunnel. Excluding the app does
                // that for every one of them without protecting sockets one by one.
                if (selectedApps == null) addDisallowedApplication(packageName)
                else selectedVpnPackages(selectedApps, packageName, includeOwn = false).forEach { addAllowedApplication(it) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setMetered(false)
                setConfigureIntent(openApp())
            }.establish()
        } catch (e: Exception) {
            return fail(startId, tr("VPN establish failed: %s", tr(e.message ?: e.javaClass.simpleName)))
        } ?: return fail(startId, "VPN permission is not granted")

        val exitPort = runCatching { RouteProbe.freePort() }.getOrNull()
        var exitProbe = exitPort?.let { XrayExitProbe(it, UUID.randomUUID().toString()) }
        var udpProbePort = connectSession?.let { runCatching { RouteProbe.freePort() }.getOrNull() }
            ?.takeUnless { it == exitPort }
        try {
            try {
                val withExit = exitProbe?.attach(config) ?: config
                val withProbes = udpProbePort?.let { XrayConfig.withUdpProbe(withExit, it, requireNotNull(connectSession)) }
                core.startLoop(withProbes ?: withExit, pfd.fd)
            } catch (error: Exception) {
                // An optional probe port must not prevent the tunnel from starting.
                if ((exitProbe == null && udpProbePort == null) ||
                    error.message?.contains("address already in use", ignoreCase = true) != true
                ) throw error
                runCatching { core.stopLoop() }
                exitProbe = null
                udpProbePort = null
                core.startLoop(config, pfd.fd)
            }
        } catch (t: Throwable) {
            runCatching { pfd.close() }
            return fail(startId, tr("Xray rejected the config: %s", tr(t.message ?: t.javaClass.simpleName)))
        }
        controller = core
        tun = pfd
        Log.i(TAG, "up: $name")
        publish(startId) {
            emit(XrayBridge.EVENT_CONNECTED) {
                putExtra(XrayBridge.EXTRA_ID, id)
                putStringArrayListExtra(XrayBridge.EXTRA_DNS_SERVERS, appliedDns)
                udpProbePort?.let { putExtra(XrayBridge.EXTRA_UDP_PROBE_PORT, it) }
            }
            updateNotification(name, "Checking the path…")
        }
        startMonitoring(startId, core, id, name, appliedDns, exitProbe, udpProbePort)
    }

    /**
     * Counters every 2s; a real HTTPS round trip through the core every 5s. That round trip is
     * the "handshake" the controller waits for: Xray has no handshake of its own to read.
     */
    private fun startMonitoring(
        startId: Int, core: CoreController, id: String, name: String, dns: ArrayList<String>,
        exitProbe: XrayExitProbe?, udpProbePort: Int?
    ) {
        var rx = 0L
        var tx = 0L
        var lastOkSec = 0L
        var latency = -1L
        var exit: PublicIp.Exit? = null
        var probeHost: String? = null
        monitorTasks += monitor.scheduleWithFixedDelay({
            val counters = runCatching { core.queryAllOutboundTrafficStats() }.getOrDefault("")
            publish(startId) {
                counters.split(';').forEach { entry ->
                    val parts = entry.split(',')
                    if (parts.size == 3 && parts[0] == "proxy") {
                        val v = parts[2].trim().toLongOrNull() ?: 0L
                        if (parts[1] == "downlink") rx += v else if (parts[1] == "uplink") tx += v
                    }
                }
                emit(XrayBridge.EVENT_STATS) {
                    putExtra(XrayBridge.EXTRA_ID, id)
                    putStringArrayListExtra(XrayBridge.EXTRA_DNS_SERVERS, dns)
                    udpProbePort?.let { putExtra(XrayBridge.EXTRA_UDP_PROBE_PORT, it) }
                    putExtra(XrayBridge.EXTRA_RX, rx)
                    putExtra(XrayBridge.EXTRA_TX, tx)
                    putExtra(XrayBridge.EXTRA_HANDSHAKE, lastOkSec)
                    putExtra(XrayBridge.EXTRA_LATENCY, latency)
                    putExtra(XrayBridge.EXTRA_PROBE_HOST, probeHost)
                    putExtra(XrayBridge.EXTRA_EXIT_IP, exit?.ip)
                    putExtra(XrayBridge.EXTRA_EXIT_COUNTRY, exit?.country)
                }
            }
        }, 1, 2, TimeUnit.SECONDS)

        monitorTasks += monitor.scheduleWithFixedDelay({
            val trace = runCatching { exitProbe?.measure() }.getOrNull()
            val result = if (trace != null) Result.success(trace.first) else runCatching {
                core.measureDelay(XrayConfig.DELAY_URL).also { check(it >= 0) { "timeout" } }
            }
            publish(startId) {
                latency = result.getOrDefault(-1L)
                exit = trace?.second
                probeHost = if (trace != null) PublicIp.IPV4 else if (result.isSuccess) "www.gstatic.com" else null
                result.onSuccess {
                    lastOkSec = System.currentTimeMillis() / 1000
                    updateNotification(name, tr("Connected · %sms", latency))
                }.onFailure { error ->
                    emit(XrayBridge.EVENT_PROBLEM) { putExtra(XrayBridge.EXTRA_MESSAGE, tr("No response through the server: %s", tr(error.message ?: "timeout"))) }
                    if (lastOkSec == 0L) updateNotification(name, "Waiting for the server…")
                }
            }
        }, 0, 5, TimeUnit.SECONDS)
    }

    private fun publish(startId: Int, action: () -> Unit) {
        // A late health probe must not recreate a removed notification.
        main.post { if (latestStartId == startId) action() }
    }

    private fun bringDown() {
        monitorTasks.forEach { it.cancel(false) }
        monitorTasks.clear()
        controller?.let { runCatching { it.stopLoop() } }
        controller = null
        // Close the descriptor only after the core let go of it.
        tun?.let { runCatching { it.close() } }
        tun = null
    }

    private fun fail(startId: Int, message: String) {
        Log.e(TAG, message)
        bringDown()
        finish(startId, XrayBridge.EVENT_FAILED) { putExtra(XrayBridge.EXTRA_MESSAGE, message) }
    }

    private fun stop(startId: Int, user: Boolean) {
        lifecycle.execute {
            bringDown()
            finish(startId, XrayBridge.EVENT_DISCONNECTED) { putExtra(XrayBridge.EXTRA_USER, user) }
        }
    }

    private fun finish(startId: Int, event: String, extras: Intent.() -> Unit) {
        publish(startId) {
            if (!stopSelfResult(startId)) return@publish
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            emit(event, extras)
            session = null
        }
    }

    override fun onRevoke() {
        val startId = latestStartId
        main.post { if (startId != 0 && latestStartId == startId) stop(startId, user = false) }
    }

    override fun onDestroy() {
        latestStartId = 0
        lifecycle.execute {
            bringDown()
            monitor.shutdownNow()
        }
        lifecycle.shutdown()
        super.onDestroy()
    }

    private fun emit(event: String, extras: Intent.() -> Unit = {}) {
        sendBroadcast(Intent(XrayBridge.ACTION_EVENT).setPackage(packageName)
            .putExtra(XrayBridge.EXTRA_EVENT, event)
            .putExtra(XrayBridge.EXTRA_SESSION, session).apply(extras))
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun notification(title: String, text: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Tunnel status", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
            )
        }
        val stop = PendingIntent.getService(
            this, 2, Intent(this, XrayVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentIntent(openApp())
            .addAction(0, "Disconnect", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(title: String, text: String) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(title, text)) }
    }

    /** The core reports lifecycle through this; the service already tracks all of it. */
    private object Callbacks : CoreCallbackHandler {
        override fun onEmitStatus(p0: Long, p1: String?): Long = 0
        override fun shutdown(): Long = 0
        override fun startup(): Long = 0
    }

    companion object {
        private const val TAG = "XrayVpn"
        private const val MTU = 1500
        const val ACTION_CONNECT = "com.whitegame.app.XRAY_CONNECT"
        const val ACTION_DISCONNECT = "com.whitegame.app.XRAY_DISCONNECT"
        const val ACTION_WATCH = "com.whitegame.app.XRAY_WATCH"
        const val EXTRA_ID = "id"
        const val EXTRA_NAME = "name"
        const val EXTRA_CONFIG = "config"
        const val EXTRA_DNS = "dns"
        private const val EXTRA_SELECTED_APPS = "selected_apps"
        const val EXTRA_USER = "user"
        private const val CHANNEL_ID = "whitegame_tunnel"
        private const val NOTIF_ID = 43

        fun connectIntent(
            ctx: Context, id: String, name: String, config: String, dns: List<String>, selectedApps: Set<String>?, session: String
        ): Intent =
            Intent(ctx, XrayVpnService::class.java).setAction(ACTION_CONNECT)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_NAME, name).putExtra(EXTRA_CONFIG, config)
                .putExtra(XrayBridge.EXTRA_SESSION, session)
                .putStringArrayListExtra(EXTRA_DNS, ArrayList(dns))
                .apply { selectedApps?.let { putStringArrayListExtra(EXTRA_SELECTED_APPS, ArrayList(it)) } }

        fun disconnectIntent(ctx: Context, user: Boolean, session: String?): Intent =
            Intent(ctx, XrayVpnService::class.java).setAction(ACTION_DISCONNECT).putExtra(EXTRA_USER, user)
                .putExtra(XrayBridge.EXTRA_SESSION, session)
    }
}

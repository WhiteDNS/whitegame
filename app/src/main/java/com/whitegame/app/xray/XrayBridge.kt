package com.whitegame.app.xray

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.core.content.ContextCompat
import com.whitegame.app.connection.TunnelBus
import com.whitegame.app.connection.TunnelStats
import com.whitegame.app.i18n.tr
import com.whitegame.app.network.RouteProbe
import com.whitegame.app.network.PublicIp
import com.whitegame.app.network.UdpRouteProbe
import com.whitegame.app.network.UdpRouteRanking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The app's side of the `:xray` process. Turns [XrayVpnService] broadcasts into the same
 * [TunnelBus] events the WireGuard service emits, so one controller drives both, and gives
 * suspend access to [XrayTestService].
 */
object XrayBridge {
    const val ACTION_EVENT = "com.whitegame.app.XRAY_EVENT"
    const val EXTRA_EVENT = "event"
    const val EXTRA_SESSION = "session"
    const val EVENT_CONNECTED = "connected"
    const val EVENT_DISCONNECTED = "disconnected"
    const val EVENT_FAILED = "failed"
    const val EVENT_STATS = "stats"
    const val EVENT_PROBLEM = "problem"
    const val EXTRA_ID = "id"
    const val EXTRA_USER = "user"
    const val EXTRA_MESSAGE = "message"
    const val EXTRA_RX = "rx"
    const val EXTRA_TX = "tx"
    const val EXTRA_HANDSHAKE = "handshake"
    const val EXTRA_LATENCY = "latency"
    const val EXTRA_PROBE_HOST = "probe_host"
    const val EXTRA_EXIT_IP = "exit_ip"
    const val EXTRA_EXIT_COUNTRY = "exit_country"
    const val EXTRA_DNS_SERVERS = "dns_servers"
    const val EXTRA_UDP_PROBE_PORT = "udp_probe_port"

    /** The bundled core targets Android 7.0+. */
    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= 24

    const val UNSUPPORTED = "Xray needs Android 7.0 or newer"

    @Volatile var isRunning = false
        private set
    @Volatile var latencyMs: Long? = null
        private set
    var probeHost: String? = null
        private set
    var observedExit: PublicIp.Exit? = null
        private set
    @Volatile var lastError = ""
        private set

    private var registered = false
    private var canRecover = true
    private var session: String? = null
    private var udpProbePort: Int? = null
    private var stopPending: Boolean? = null
    private var serviceWatcher: ServiceConnection? = null
    private var lastRx = 0L
    private var lastTx = 0L
    private var lastAt = 0L

    fun register(context: Context) {
        if (registered) return
        registered = true
        ContextCompat.registerReceiver(
            context.applicationContext,
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) = onEvent(ctx.applicationContext, intent)
            },
            IntentFilter(ACTION_EVENT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun onEvent(context: Context, intent: Intent) {
        val event = intent.getStringExtra(EXTRA_EVENT)
        val reportedSession = intent.getStringExtra(EXTRA_SESSION)
        val user = intent.getBooleanExtra(EXTRA_USER, false)
        val recovering = canRecover && (event == EVENT_CONNECTED || event == EVENT_STATS) &&
            !intent.getStringExtra(EXTRA_ID).isNullOrBlank()
        if (!acceptsXrayEvent(session, reportedSession, recovering) &&
            !(session == null && event == EVENT_DISCONNECTED && (stopPending != null || (canRecover && user)))) return
        when (event) {
            EVENT_CONNECTED -> {
                if (stopPending == null) reportConnected(context, intent, recovered = recovering)
            }
            EVENT_DISCONNECTED -> {
                clearSession(context)
                TunnelBus.emit(TunnelBus.Event.Disconnected("Disconnected", user, xray = true))
            }
            EVENT_FAILED -> {
                if (stopPending != null) return
                clearSession(context)
                lastError = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
                TunnelBus.emit(TunnelBus.Event.Failed(lastError, xray = true))
            }
            EVENT_PROBLEM -> if (stopPending == null) lastError = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
            EVENT_STATS -> {
                if (stopPending != null) return
                if (!isRunning) {
                    if (!recovering) return
                    reportConnected(context, intent, recovered = true)
                }
                val rx = intent.getLongExtra(EXTRA_RX, 0)
                val tx = intent.getLongExtra(EXTRA_TX, 0)
                val now = System.currentTimeMillis()
                val dt = ((now - lastAt).coerceAtLeast(1)) / 1000.0
                val rates = lastAt != 0L
                val stats = TunnelStats(
                    rxBytes = rx,
                    txBytes = tx,
                    lastHandshakeSec = intent.getLongExtra(EXTRA_HANDSHAKE, 0),
                    rxBps = if (rates) ((rx - lastRx).coerceAtLeast(0) / dt).toLong() else 0,
                    txBps = if (rates) ((tx - lastTx).coerceAtLeast(0) / dt).toLong() else 0
                )
                lastRx = rx; lastTx = tx; lastAt = now
                latencyMs = intent.getLongExtra(EXTRA_LATENCY, -1).takeIf { it >= 0 }
                probeHost = intent.getStringExtra(EXTRA_PROBE_HOST)
                observedExit = intent.getStringExtra(EXTRA_EXIT_IP)?.let { PublicIp.Exit(it, intent.getStringExtra(EXTRA_EXIT_COUNTRY)) }
                TunnelBus.emit(TunnelBus.Event.Stats(stats, xray = true))
            }
        }
    }

    private fun reportConnected(context: Context, intent: Intent, recovered: Boolean) {
        session = intent.getStringExtra(EXTRA_SESSION)
        udpProbePort = intent.getIntExtra(EXTRA_UDP_PROBE_PORT, 0).takeIf { it in 1..65535 }
        canRecover = false
        isRunning = true
        lastError = ""
        lastRx = 0; lastTx = 0; lastAt = 0
        TunnelBus.emit(TunnelBus.Event.Connected(intent.getStringExtra(EXTRA_ID).orEmpty(), "", xray = true,
            dnsServers = intent.getStringArrayListExtra(EXTRA_DNS_SERVERS).orEmpty(), recovered = recovered))
        watchService(context)
    }

    private fun watchService(context: Context) {
        if (serviceWatcher != null) return
        val watcher = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) = Unit
            override fun onServiceDisconnected(name: ComponentName?) = serviceLost()
            override fun onBindingDied(name: ComponentName?) = serviceLost()
            override fun onNullBinding(name: ComponentName?) = serviceLost()

            private fun serviceLost() {
                if (serviceWatcher !== this) return
                val stoppedBy = stopPending
                clearSession(context)
                // A crashed foreground service can still have a restart record and notification.
                runCatching { context.stopService(Intent(context, XrayVpnService::class.java)) }
                if (stoppedBy != null) {
                    TunnelBus.emit(TunnelBus.Event.Disconnected("Disconnected", stoppedBy, xray = true))
                } else {
                    lastError = tr("Xray process stopped")
                    TunnelBus.emit(TunnelBus.Event.Failed(lastError, xray = true))
                }
            }
        }
        serviceWatcher = watcher
        val intent = Intent(context, XrayVpnService::class.java).setAction(XrayVpnService.ACTION_WATCH)
        if (!runCatching { context.bindService(intent, watcher, Context.BIND_AUTO_CREATE) }.getOrDefault(false)) {
            stopWatching(context)
        }
    }

    private fun stopWatching(context: Context) {
        val watcher = serviceWatcher ?: return
        serviceWatcher = null
        runCatching { context.unbindService(watcher) }
    }

    private fun clearSession(context: Context) {
        stopWatching(context)
        session = null
        udpProbePort = null
        canRecover = false
        stopPending = null
        isRunning = false
        latencyMs = null
        probeHost = null
        observedExit = null
    }

    fun connect(
        context: Context, id: String, name: String, parsed: XrayConfig.Parsed, dns: List<String>,
        fragment: Boolean = false, selectedApps: Set<String>? = null
    ) {
        register(context)
        if (!isSupported) {
            lastError = UNSUPPORTED
            TunnelBus.emit(TunnelBus.Event.Failed(UNSUPPORTED, xray = true))
            return
        }
        val nextSession = UUID.randomUUID().toString()
        val intent = XrayVpnService.connectIntent(context, id, name, XrayConfig.tunConfig(parsed, dns, fragment = fragment),
            dns, selectedApps, nextSession)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
        else context.startService(intent)
        clearSession(context.applicationContext)
        lastError = ""
        session = nextSession
    }

    internal suspend fun measureUdp(target: InetSocketAddress): UdpRouteProbe.Result? {
        val probeSession = session ?: return null
        val port = udpProbePort ?: return null
        if (!isRunning || stopPending != null) return null
        val result = UdpRouteProbe.measure(target, proxyPort = port,
            proxyAuth = XrayConfig.UDP_PROBE_USER to probeSession)
        if (session != probeSession || stopPending != null) throw IOException()
        return result
    }

    internal suspend fun compareUdp(
        context: Context, parsed: XrayConfig.Parsed, target: InetSocketAddress, fragment: Boolean
    ): List<UdpRouteProbe.Result> {
        check(isSupported) { UNSUPPORTED }
        val port = withContext(Dispatchers.IO) { RouteProbe.freePort() }
        val password = UUID.randomUUID().toString()
        val config = XrayConfig.isolatedUdpConfig(parsed, target, port, password, fragment)
        return withSocksConfig(context, config) { error ->
            check(error == null) { error.orEmpty() }
            List(UdpRouteRanking.ROUNDS) {
                UdpRouteProbe.measure(target, proxyPort = port, proxyAuth = XrayConfig.UDP_PROBE_USER to password)
            }
        }
    }

    fun disconnect(context: Context, user: Boolean) {
        canRecover = false
        stopPending = user
        try {
            checkNotNull(context.startService(XrayVpnService.disconnectIntent(context, user, session)))
        } catch (e: Exception) {
            stopPending = null
            throw e
        }
    }

    // ------------------------------------------------------------------ tests

    private var messenger: Messenger? = null
    private var binding: CompletableDeferred<Messenger?>? = null
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<Bundle>>()
    private val ids = AtomicLong()

    private val replies = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val data = msg.data ?: return
            pending.remove(data.getLong(XrayTestService.KEY_REQUEST))?.complete(data)
        }
    })

    private suspend fun service(context: Context): Messenger? {
        messenger?.let { return it }
        val wait = binding ?: CompletableDeferred<Messenger?>().also { d ->
            binding = d
            val ok = context.applicationContext.bindService(
                Intent(context, XrayTestService::class.java),
                object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        messenger = binder?.let(::Messenger)
                        d.complete(messenger)
                    }
                    override fun onServiceDisconnected(name: ComponentName?) {
                        // The :xray process died; the next call binds again.
                        messenger = null
                        binding = null
                        pending.values.forEach { it.complete(Bundle().apply { putString(XrayTestService.KEY_ERROR, "Xray process stopped") }) }
                        pending.clear()
                    }
                },
                Context.BIND_AUTO_CREATE
            )
            if (!ok) {
                binding = null
                d.complete(null)
            }
        }
        return withTimeoutOrNull(8000) { wait.await() }
    }

    private suspend fun call(context: Context, what: Int, config: String, timeoutMs: Long): Bundle {
        if (!isSupported) return Bundle().apply { putString(XrayTestService.KEY_ERROR, UNSUPPORTED) }
        val m = service(context) ?: return Bundle().apply { putString(XrayTestService.KEY_ERROR, "Xray test service unavailable") }
        val id = ids.incrementAndGet()
        val reply = CompletableDeferred<Bundle>()
        pending[id] = reply
        val msg = Message.obtain(null, what).apply {
            data = Bundle().apply {
                putLong(XrayTestService.KEY_REQUEST, id)
                putString(XrayTestService.KEY_CONFIG, config)
            }
            replyTo = replies
        }
        try {
            m.send(msg)
        } catch (e: Exception) {
            pending.remove(id)
            messenger = null
            binding = null
            return Bundle().apply { putString(XrayTestService.KEY_ERROR, "Xray process not reachable") }
        }
        return try {
            withTimeoutOrNull(timeoutMs) { reply.await() }
                ?: Bundle().apply { putString(XrayTestService.KEY_ERROR, "timed out") }
        } finally { pending.remove(id) }
    }

    private const val TEST_BUSY = "Another config test or game comparison is using the test engine"
    private val testGate = Mutex()
    private val delayGate = Mutex()

    /** Real HTTPS round trip through [parsed]. Failure carries the core's reason. */
    suspend fun delay(context: Context, parsed: XrayConfig.Parsed): Result<Long> = delayGate.withLock {
        if (!testGate.tryLock()) return@withLock Result.failure(IllegalStateException(TEST_BUSY))
        // Native tests run on one executor and cannot be interrupted by coroutine cancellation.
        // Wait for its reply before allowing another caller to enqueue a measurement.
        val r = try {
            withContext(NonCancellable) {
                call(context, XrayTestService.MSG_DELAY, XrayConfig.delayConfig(parsed), 45_000)
            }
        } finally {
            testGate.unlock()
        }
        val error = r.getString(XrayTestService.KEY_ERROR)
        if (error == null && r.getLong(XrayTestService.KEY_MS, -1) >= 0) Result.success(r.getLong(XrayTestService.KEY_MS))
        else Result.failure(IllegalStateException(error ?: "no response"))
    }

    /** Game comparisons can still measure their other routes if the proxy session fails. */
    suspend fun <T> withSocks(
        context: Context,
        proxies: List<Pair<Int, XrayConfig.Parsed>>,
        compare: suspend (proxyError: String?) -> T
    ): T {
        if (proxies.isEmpty()) return compare(null)
        return withSocksConfig(context, XrayConfig.socksConfig(proxies), compare)
    }

    /** Runs the speed test only while its single outbound is active on the local SOCKS port. */
    suspend fun <T> withTestSocks(
        context: Context,
        parsed: XrayConfig.Parsed,
        test: suspend (port: Int) -> T
    ): T {
        check(isSupported) { "Config testing needs Android 7.0 or newer" }
        check(parsed.protocol.lowercase() !in setOf("freedom", "blackhole", "dns", "loopback")) {
            "This config does not contain a proxy outbound"
        }
        val port = withContext(Dispatchers.IO) { RouteProbe.freePort() }
        return withSocksConfig(context, XrayConfig.speedSocksConfig(port, parsed)) { error ->
            check(error == null) { error.orEmpty() }
            test(port)
        }
    }

    private suspend fun <T> withSocksConfig(
        context: Context,
        config: String,
        run: suspend (proxyError: String?) -> T
    ): T {
        if (!testGate.tryLock()) return run(TEST_BUSY)
        try {
            val reply = withContext(NonCancellable) {
                call(context, XrayTestService.MSG_SOCKS_START, config, 15_000)
            }
            currentCoroutineContext().ensureActive()
            return run(reply.getString(XrayTestService.KEY_ERROR))
        } finally {
            try {
                withContext(NonCancellable) {
                    if (messenger != null) call(context, XrayTestService.MSG_SOCKS_STOP, "", 5_000)
                }
            } finally {
                testGate.unlock()
            }
        }
    }
}

internal fun acceptsXrayEvent(expected: String?, received: String?, recovering: Boolean): Boolean =
    if (expected == null) recovering && !received.isNullOrBlank() else expected == received

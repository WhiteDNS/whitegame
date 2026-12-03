package com.whitegame.app.xray

import com.whitegame.app.network.PublicIp
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Xray excludes the app UID from its VPN, so this probe must enter the running core explicitly. */
internal class XrayExitProbe(port: Int, password: String) {
    private companion object {
        const val TAG = "exit-probe"
        const val USER = "probe"
        const val LOOPBACK = "127.0.0.1"
    }

    private val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(LOOPBACK, port))
    private val auth = Credentials.basic(USER, password)
    private val client = OkHttpClient.Builder().proxy(proxy).proxyAuthenticator { _, response ->
        if (response.request.header("Proxy-Authorization") != null) null
        else response.request.newBuilder().header("Proxy-Authorization", auth).build()
    }.callTimeout(2500, TimeUnit.MILLISECONDS).followRedirects(false).retryOnConnectionFailure(false).build()
    private val request = Request.Builder().url(PublicIp.traceUrl()).header("Connection", "close").build()
    private val listener = JSONObject().put("tag", TAG).put("listen", LOOPBACK).put("port", port).put("protocol", "http")
        .put("settings", JSONObject().put("accounts", JSONArray().put(JSONObject().put("user", USER).put("pass", password))))

    fun attach(config: String): String {
        val root = JSONObject(config)
        root.getJSONArray("inbounds").put(listener)
        val routing = root.getJSONObject("routing")
        val original = routing.getJSONArray("rules")
        val rules = JSONArray()
            .put(JSONObject().put("type", "field").put("inboundTag", JSONArray().put(TAG))
                .put("ip", JSONArray().put(PublicIp.IPV4)).put("port", 443).put("network", "tcp").put("outboundTag", "proxy"))
            .put(JSONObject().put("type", "field").put("inboundTag", JSONArray().put(TAG)).put("outboundTag", "block"))
        for (i in 0 until original.length()) rules.put(original.get(i))
        routing.put("rules", rules)
        return root.toString()
    }

    fun measure(): Pair<Long, PublicIp.Exit>? {
        val started = System.nanoTime()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.peekBody(4096).string()
            val exit = PublicIp.parseExit(body) ?: return null
            ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(1) to exit
        }
    }
}

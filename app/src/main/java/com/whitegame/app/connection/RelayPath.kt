package com.whitegame.app.connection

/**
 * Host Relay Path: a UDP relay (server/relay.py) forwards a WireGuard or AmneziaWG tunnel to
 * its real endpoint, so the phone or PC only talks to the relay. Encryption is unchanged; the
 * relay sees ciphertext only.
 */
object RelayPath {
    const val DIRECT = "direct"
    const val RELAY = "relay"

    /** Validates "host:port" or "[v6]:port"; returns it trimmed, or throws [ConfigException]. */
    fun normalize(address: String): String {
        val text = address.trim()
        val (host, port) = runCatching { AwgConfig.splitHostPort(text) }.getOrNull()
            ?: throw ConfigException("Enter the relay as host:port")
        if (host.isBlank() || port !in 1..65535) throw ConfigException("Enter the relay as host:port")
        return text
    }

    /** The config with its single peer pointed at the relay. Multi-peer configs cannot be relayed. */
    fun apply(config: AwgConfig, relay: String): AwgConfig {
        val peer = config.peers.singleOrNull() ?: throw ConfigException("A relay needs a config with exactly one peer")
        return config.copy(peers = listOf(peer.copy(endpoint = normalize(relay))))
    }

    /** The path to try first: the one that measured faster, else the relay the user set up. */
    fun preferred(directMs: Long?, relayMs: Long?): String = when {
        directMs != null && (relayMs == null || directMs < relayMs) -> DIRECT
        else -> RELAY
    }

    fun other(path: String) = if (path == RELAY) DIRECT else RELAY
}

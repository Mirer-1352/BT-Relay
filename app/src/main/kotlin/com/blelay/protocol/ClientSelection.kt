package com.blelay.protocol

/** Only ordinary package names are accepted. This selection stays on the simulator.
 * The temporary diagnostic client is deliberately not reused on the next start. */
data class ClientSelection(val name: String) {
    val probe get() = name == GattAccess.PROBE
    val active get() = name.isNotEmpty()
    val label get() = when (name) {
        "" -> "未选择应用"
        GattAccess.PROBE -> "隔离验证"
        else -> name
    }
    init { require(name.isEmpty() || GattAccess.client(name)) }
    companion object {
        val None = ClientSelection("")
        val Probe = ClientSelection(GattAccess.PROBE)
    }
}

data class Endpoint(val host: String, val port: Int) {
    init {
        require(ScanWire.localIPv4(host))
        require(port in 1024..65535)
    }
    val sharedAddress: Boolean get() = host.startsWith("100.")
    val text: String get() = "$host:$port"

    fun remember(previous: List<Endpoint>): List<Endpoint> =
        (listOf(this) + previous).distinct().take(4)

    companion object {
        fun parse(input: String, fallbackPort: Int): Endpoint? {
            val parts = input.trim().split(':')
            if (parts.size !in 1..2) return null
            val port = if (parts.size == 1) fallbackPort else parts[1].trim().toIntOrNull() ?: return null
            return runCatching { Endpoint(parts.first().trim(), port) }.getOrNull()
        }
    }
}

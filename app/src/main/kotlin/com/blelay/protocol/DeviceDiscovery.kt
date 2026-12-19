package com.blelay.protocol

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.blelay.diagnostics.RelayLog
import java.io.Closeable
import java.net.Inet4Address
import kotlinx.coroutines.flow.MutableStateFlow

/** NSD offers candidate addresses only. Selection and TLS trust are separate. */
class DeviceDiscovery(private val context: Context) : Closeable {
    companion object {
        private const val TYPE = "_bluesim._tcp."
        fun addresses(context: Context): List<String> {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            return cm.allNetworks.filter { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
            }.flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }
                .mapNotNull { (it.address as? Inet4Address)?.hostAddress }
                .filter(ScanWire::localIPv4).distinct()
        }
    }
    data class Endpoint(val host: String, val port: Int)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val callbacks = mutableMapOf<String, NsdManager.ServiceInfoCallback>()
    private val found = mutableMapOf<String, Endpoint>()
    private var closed = false
    private var registered = false
    private var scanning = false
    val devices = MutableStateFlow<List<Endpoint>>(emptyList())
    val error = MutableStateFlow("")
    private val reg = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) { RelayLog.i("局域网", "已发布监听端地址") }
        override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { RelayLog.w("局域网", "地址发布失败 $code，可使用手动地址") }
        override fun onServiceUnregistered(info: NsdServiceInfo) {}
        override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
    }
    fun register(port: Int) {
        try {
            nsd.registerService(NsdServiceInfo().apply {
                serviceType = TYPE
                serviceName = "BT Relay-监听端"
                setPort(port)
            }, NsdManager.PROTOCOL_DNS_SD, reg)
            registered = true
        } catch (e: Exception) { RelayLog.w("局域网", "未发布地址，可手动输入", e) }
    }

    private fun drop(name: String) {
        callbacks.remove(name)?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        found.remove(name)
        devices.value = found.values.distinct()
    }
    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) {}
        override fun onDiscoveryStopped(type: String) {}
        override fun onStartDiscoveryFailed(type: String, code: Int) { error.value = "搜索失败 $code，请输入监听端地址" }
        override fun onStopDiscoveryFailed(type: String, code: Int) {}
        override fun onServiceLost(info: NsdServiceInfo) { drop(info.serviceName) }
        override fun onServiceFound(info: NsdServiceInfo) {
            val name = info.serviceName
            if (closed || name in callbacks || callbacks.size >= 12) return
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceUpdated(current: NsdServiceInfo) {
                    if (closed || callbacks[name] !== this) return
                    val ip = current.hostAddresses.filterIsInstance<Inet4Address>()
                        .mapNotNull { it.hostAddress }.firstOrNull(ScanWire::localIPv4) ?: return
                    if (current.port !in 1024..65535) return
                    found[name] = Endpoint(ip, current.port)
                    devices.value = found.values.distinct()
                }
                override fun onServiceLost() { if (callbacks[name] === this) drop(name) }
                override fun onServiceInfoCallbackRegistrationFailed(code: Int) { callbacks.remove(name, this) }
                override fun onServiceInfoCallbackUnregistered() {}
            }
            callbacks[name] = callback
            runCatching { nsd.registerServiceInfoCallback(info, context.mainExecutor, callback) }
                .onFailure { callbacks.remove(name) }
        }
    }
    fun search() {
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, null, context.mainExecutor, discovery)
            scanning = true
        } catch (e: Exception) { error.value = "无法自动搜索，请手动输入地址" }
    }
    override fun close() {
        closed = true
        if (registered) runCatching { nsd.unregisterService(reg) }
        if (scanning) runCatching { nsd.stopServiceDiscovery(discovery) }
        callbacks.keys.toList().forEach(::drop)
    }
}

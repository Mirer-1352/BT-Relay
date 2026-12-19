package com.blelay.diagnostics

import com.blelay.protocol.ScanSample
import com.blelay.protocol.ScanWire
import com.blelay.protocol.RemoteSession
import kotlinx.coroutines.flow.MutableStateFlow

enum class Role(val title: String) { A("监听端"), B("模拟端") }

data class Snapshot(
    val role: Role? = null,
    val startedAt: Long = 0,
    val lastDataAt: Long = 0,
    val gattPending: Boolean = false,
    val message: String = "尚未启动",
    val peer: String? = null,
    val takeover: Int = 0,
    val search: RemoteSession = RemoteSession(),
    val found: Int = 0,
    val waitingForSlot: Boolean = false,
    val registered: Boolean = false,
    val bluetoothOff: Boolean = false,
    val restorable: Boolean = true,
    val target: String = "",
    val sample: ScanSample? = null,
    val lastAt: Long = 0,
    val packets: Long = 0,
    val forwarded: Long = 0,
    val system: Long = 0,
    val discovery: Long = 0,
    val discoveryError: String? = null,
    val observed: Long = 0,
    val relayProof: Boolean = false,
    val direct: Long? = null,
    val verifying: Boolean = false,
    val module: String = "等待系统蓝牙",
    val ready: Boolean = false,
    val check: String = "",
    val error: String? = null,
    val remote: ScanWire.Progress? = null,
    val latency: Long? = null,
    val fastWifi: Boolean = false,
    val access: Int = 0,
    val client: String = "",
    val physical: String = "",
    val gattStatus: String = "",
    val gattActive: Boolean = false,
    val stats: GattStats = GattStats()
) {
    val running get() = role != null
    fun feedback() = ScanWire.Progress(ready, system, observed, discovery)
    fun resetTarget() = copy(target = "", sample = null, lastAt = 0, lastDataAt = 0, physical = "",
        packets = 0, forwarded = 0, system = 0, discovery = 0, discoveryError = null, observed = 0,
        relayProof = false, direct = null, verifying = false, check = "", remote = null, latency = null,
        search = RemoteSession(), found = 0, waitingForSlot = false, gattActive = false, gattPending = false,
        stats = GattStats(), gattStatus = "")
}

object RelayState {
    val live = MutableStateFlow(Snapshot())
    val last = MutableStateFlow<SessionReport?>(null)
}

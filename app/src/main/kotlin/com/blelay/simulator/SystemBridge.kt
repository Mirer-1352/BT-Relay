package com.blelay.simulator

import android.app.BroadcastOptions
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.*
import com.blelay.diagnostics.RelayLog
import com.blelay.diagnostics.RelayState.live
import com.blelay.protocol.BridgeContract as Wire
import com.blelay.protocol.ScanSample
import com.blelay.protocol.ScanProof
import com.blelay.protocol.GattFrame
import com.blelay.protocol.GattOp
import java.io.Closeable
import java.util.UUID
import kotlinx.coroutines.flow.update

/** Unprivileged app side. No exported service, open socket or application hooks. */
internal class SystemBridge(
    private val app: Context,
    private val request: (GattFrame) -> Boolean,
    private val onScanned: (ScanProof.Receipt) -> Unit
) : Closeable {
    private var routeId = 1
    private var connection = 0
    private val token = UUID.randomUUID().toString()
    private val handler = Handler(Looper.getMainLooper())
    private var remote: Messenger? = null
    private var seen = 0L
    private var next = 0
    private var closed = false
    private var lastScanned = 0
    private var lastDiscovery = 0
    private var lastCheck = 0L
    private val inFlight = linkedMapOf<Int, ScanSample>()
    private val incoming = Messenger(Handler(handler.looper) { msg ->
        if (closed || msg.sendingUid != 1002 || msg.data.getString(Wire.TOKEN) != token) return@Handler true
        val detail = msg.data.getString(Wire.DETAIL).orEmpty()
        seen = SystemClock.elapsedRealtime()
        when (msg.what) {
            Wire.HELLO -> {
                if (msg.arg1 != Wire.VERSION || msg.replyTo == null) {
                    offline("系统模块版本不一致，请重新加载蓝牙进程")
                } else {
                    remote = msg.replyTo
                    if (!live.value.ready) RelayLog.i("系统", "系统蓝牙已接入，$detail")
                    live.update { it.copy(module = detail, ready = true) }
                }
            }
            Wire.SCANNED -> if (msg.arg1 in (lastScanned + 1)..next) {
                lastScanned = msg.arg1
                if (live.value.system == 0L) RelayLog.i("系统", "ScanController 已处理第 $lastScanned 帧")
                live.update { it.copy(system = it.system + 1) }
                inFlight.remove(msg.arg1)?.let {
                    onScanned(ScanProof.Receipt(msg.arg1, it, msg.data.getLong(Wire.START_NS), msg.data.getLong(Wire.END_NS)))
                }
            }
            Wire.DISCOVERED -> if (msg.arg1 in (lastDiscovery + 1)..next) {
                lastDiscovery = msg.arg1
                if (live.value.discovery == 0L) RelayLog.i("系统", "已提交发现记录 #$lastDiscovery")
                live.update { it.copy(discovery = it.discovery + 1, discoveryError = null) }
                if (lastCheck == 0L || seen - lastCheck >= 30_000L) {
                    lastCheck = seen
                    readDiscoveryMetadata()
                }
            }
            Wire.DISCOVERY_ERROR -> {
                if (live.value.discoveryError != detail) RelayLog.w("发现页", detail)
                live.update { it.copy(discoveryError = detail) }
            }
            Wire.FAILURE -> offline(detail)
            Wire.GATT_REQUEST -> if (msg.data.getInt(Wire.ROUTE) == routeId && live.value.access != 0) {
                val frame = runCatching {
                    GattFrame.decode(checkNotNull(msg.data.getByteArray(Wire.BODY)), true)
                }.getOrNull() ?: return@Handler true
                if (frame.op == GattOp.CONNECT) {
                    connection = frame.id
                    live.update { it.copy(gattPending = true) }
                }
                if (frame.id == connection) {
                    if (!request(frame)) result(GattFrame(frame.id, GattOp.CLOSE, status = 8))
                    if (frame.op == GattOp.CLOSE) connection = 0
                }
            }
            Wire.GATT_STATUS -> if (msg.data.getInt(Wire.ROUTE) == routeId) {
                RelayLog.i("GATT", detail)
                live.update { it.copy(gattStatus = detail, gattActive = msg.arg1 != 0, gattPending = false) }
            }
            Wire.PONG -> Unit
        }
        true
    })

    private val heartbeat = object : Runnable {
        override fun run() {
            if (closed) return
            try {
                if (remote != null && SystemClock.elapsedRealtime() - seen > 8200) offline("蓝牙进程已断开，等待重新接入")
                if (remote == null) {
                    val i = Intent(Wire.ACTION).setPackage(Wire.PACKAGE)
                        .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
                        .putExtra(Wire.REPLY, incoming).putExtra(Wire.TOKEN, token)
                    app.sendBroadcast(i, "android.permission.BLUETOOTH_STACK",
                        BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
                } else send(Wire.PING)
            } catch (e: Exception) { offline("系统通信失败 · ${e.message}") }
            handler.postDelayed(this, 3000)
        }
    }
    fun start() { heartbeat.run() }
    private fun disconnect() {
        if (connection != 0) request(GattFrame(connection, GattOp.CLOSE))
        connection = 0
        live.update { it.copy(gattActive = false, gattPending = false) }
    }
    fun clearTarget() {
        disconnect()
        routeId++
        lastScanned = next
        lastDiscovery = next
        lastCheck = 0
        inFlight.clear()
        send(Wire.CLEAR)
    }
    /** A separate public API lookup. Neither receipt nor lookup proves visibility in Settings. */
    private fun readDiscoveryMetadata() {
        val ad = live.value.sample ?: return
        try {
            val device = app.getSystemService(BluetoothManager::class.java).adapter
                ?.getRemoteLeDevice(ad.mac, ad.addressType) ?: return
            val name = device.name
            val type = when (device.type) {
                BluetoothDevice.DEVICE_TYPE_CLASSIC -> "经典"
                BluetoothDevice.DEVICE_TYPE_DUAL -> "双模"
                BluetoothDevice.DEVICE_TYPE_LE -> "BLE"
                else -> "未知"
            }
            val title = when {
                name.isNullOrBlank() -> "缺少名称"
                name == ad.name -> "名称一致"
                else -> "名称与广播不同"
            }
            RelayLog.i("系统查询", "${ad.mac} · $title · $type")
        } catch (_: SecurityException) {
            RelayLog.w("系统查询", "缺少附近设备权限，无法读取系统设备信息")
        } catch (e: Exception) {
            RelayLog.w("系统查询", "无法读取系统设备信息", e)
        }
    }
    fun forward(ad: ScanSample) {
        if (remote == null || closed) return
        send(Wire.SAMPLE, ad)
    }
    fun result(frame: GattFrame): Boolean {
        if (connection != frame.id || closed || remote == null) return false
        send(Wire.GATT_RESULT, frame = frame)
        if (frame.op == GattOp.CLOSE || (frame.op == GattOp.CONNECT && frame.status != 0)) connection = 0
        return remote != null
    }
    private fun send(type: Int, ad: ScanSample? = null, frame: GattFrame? = null) {
        try {
            remote?.send(Message.obtain(null, type).apply {
                if (ad != null) {
                    arg1 = ++next
                    if (inFlight.size >= 32) inFlight.remove(inFlight.keys.first())
                    inFlight[next] = ad
                }
                data = Bundle().apply {
                    putString(Wire.TOKEN, token)
                    putInt(Wire.ROUTE, routeId)
                    if (frame != null) putByteArray(Wire.BODY, frame.encode(false))
                    if (ad != null) {
                        putLong(Wire.SENT_AT, SystemClock.elapsedRealtime())
                        putInt(Wire.ACCESS, live.value.access)
                        putString(Wire.CLIENT, live.value.client)
                        putByteArray(Wire.BODY, ad.encode())
                    }
                }
            })
        } catch (_: RemoteException) { offline("蓝牙进程已断开，等待重新接入") }
    }
    private fun offline(detail: String) {
        if (remote != null) routeId++
        disconnect()
        inFlight.clear()
        remote = null
        if (live.value.module != detail) RelayLog.w("系统", detail)
        live.update { it.copy(ready = false, module = detail) }
    }
    override fun close() {
        disconnect()
        closed = true
        handler.removeCallbacks(heartbeat)
        send(Wire.CLOSE)
        remote = null
    }
}

package com.blelay.listener

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.blelay.protocol.*
import java.io.Closeable

/** A single physical link owned by one authenticated TLS session. All state
 * transitions and platform callbacks happen on main. Android performs normal
 * Bluetooth permission, authentication and pairing checks. */
@SuppressLint("MissingPermission")
internal class SourceGatt(
    private val app: Context,
    private val target: String,
    private val access: Int,
    private val fresh: () -> ScanSample?,
    private val emit: (GattFrame) -> Boolean,
    private val report: (String, Boolean) -> Unit
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var id = 0
    private var connected = false
    val busy: Boolean get() = id != 0
    private var active: GattFrame? = null
    private val queue = ArrayDeque<GattFrame>()
    private val chars = mutableMapOf<Int, BluetoothGattCharacteristic>()
    private val descs = mutableMapOf<Int, BluetoothGattDescriptor>()
    private val timeout = Runnable { end(8, "等待${active?.op?.label}超时") }
    private var finished = false

    fun accept(f: GattFrame) {
        if (finished || access == GattAccess.SCAN) return
        if (f.op == GattOp.CONNECT) {
            if (id != 0) {
                if (f.id != id) emit(f.result(132))
                return
            }
            val ad = fresh()
            if (ad == null || ad.demo || ad.mac != target || ad.eventType and 1 == 0) {
                report("目标已过期或不可连接，请等新广播", false)
                emit(f.result(133))
                return
            }
            id = f.id
            active = f
            report("正在连接实物 $target", false)
            main.postDelayed(timeout, 20_000L)
            try {
                val adapter = checkNotNull(app.getSystemService(BluetoothManager::class.java).adapter)
                val remote = adapter.getRemoteLeDevice(target, ad.addressType)
                @Suppress("DEPRECATION")
                gatt = if (Build.VERSION.SDK_INT >= 37) {
                    val options = BluetoothGattConnectionSettings.Builder()
                        .setTransport(BluetoothDevice.TRANSPORT_LE).setAutoConnectEnabled(false)
                        .setAutomaticMtuEnabled(false).build()
                    remote.connectGatt(options, app.mainExecutor, callbacks)
                } else remote.connectGatt(app, false, callbacks, BluetoothDevice.TRANSPORT_LE,
                    BluetoothDevice.PHY_LE_1M_MASK, main)
                if (gatt == null) end(133, "系统未启动连接")
            } catch (e: Exception) { end(133, "连接异常 · ${e.javaClass.simpleName}") }
            return
        }
        if (f.id != id) return
        if (f.op == GattOp.CLOSE) { end(0, "模拟端已断开"); return }
        if (!connected || queue.size >= 24) { end(132, "操作过多或连接未就绪"); return }
        queue.addLast(f)
        runNext()
    }

    private fun runNext() {
        val link = gatt ?: return
        if (active != null || queue.isEmpty()) return
        val f = queue.removeFirst()
        active = f
        main.postDelayed(timeout, 15_000)
        try {
            if (!GattAccess.permits(access, f.op))
                return complete(f.op, BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
            val c = chars[f.handle]
            val d = descs[f.handle]
            val ok = when (f.op) {
                GattOp.DISCOVER -> link.discoverServices()
                GattOp.SIGNAL -> link.readRemoteRssi()
                GattOp.MTU -> link.requestMtu(f.arg)
                GattOp.READ -> c != null && link.readCharacteristic(c)
                GattOp.READ_DESC -> d != null && link.readDescriptor(d)
                GattOp.WRITE -> c != null && link.writeCharacteristic(c, f.data, f.arg) == BluetoothStatusCodes.SUCCESS
                GattOp.WRITE_DESC -> d != null && link.writeDescriptor(d, f.data) == BluetoothStatusCodes.SUCCESS
                GattOp.SUBSCRIBE -> {
                    val registered = c != null && link.setCharacteristicNotification(c, f.arg == 1)
                    return complete(f.op, if (registered) 0 else 6)
                }
                else -> false
            }
            if (!ok) complete(f.op, 6)
        } catch (_: Exception) { complete(f.op, GattFrame.FAILURE) }
    }

    private fun complete(op: GattOp, status: Int, bytes: ByteArray = byteArrayOf(), arg: Int? = null) {
        val f = active?.takeIf { it.op == op } ?: return
        main.removeCallbacks(timeout)
        active = null
        val detail = when {
            status != 0 -> "失败 · 状态 $status"
            op == GattOp.DISCOVER -> "${gatt?.services?.size} 个服务 · ${chars.size} 个特征 · ${descs.size} 个描述符"
            op == GattOp.SIGNAL -> "$arg dBm"
            op == GattOp.READ || op == GattOp.READ_DESC -> "${bytes.size} 字节"
            else -> "完成"
        }
        report("${op.label} · $detail", connected)
        val sent = runCatching { emit(f.result(status, bytes, arg ?: f.arg)) }.getOrDefault(false)
        if (!sent) close() else main.post(::runNext)
    }

    private fun database(link: BluetoothGatt): ByteArray {
        val rows = mutableListOf<GattRow>()
        chars.clear()
        descs.clear()
        for (service in link.services) {
            rows += GattRow(service.type, service.uuid)
            for (c in service.characteristics) {
                rows += GattRow(GattTable.CHARACTERISTIC, c.uuid, c.properties)
                chars[rows.size] = c
                for (d in c.descriptors) {
                    rows += GattRow(GattTable.DESCRIPTOR, d.uuid)
                    descs[rows.size] = d
                }
            }
        }
        return GattTable.encode(rows)
    }

    private val callbacks = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (g !== gatt) return
            if (status != 0 || state == BluetoothProfile.STATE_DISCONNECTED)
                return end(if (status == 0 && !connected) 133 else status, "实物连接结束")
            if (state == BluetoothProfile.STATE_CONNECTED && !connected) {
                connected = true
                complete(GattOp.CONNECT, 0)
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt || active?.op != GattOp.DISCOVER) return
            if (status != 0) return complete(GattOp.DISCOVER, status)
            val db = runCatching { database(g) }.getOrNull()
                ?: return end(133, "服务表为空或超过上限")
            complete(GattOp.DISCOVER, 0, db)
        }
        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (g === gatt) complete(GattOp.SIGNAL, status, arg = rssi.coerceIn(-128, 127))
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (g === gatt) complete(GattOp.MTU, status, arg = mtu.coerceIn(23, 517))
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (g === gatt && chars[active?.handle] === c) complete(GattOp.READ, status, value)
        }
        override fun onDescriptorRead(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int, value: ByteArray) {
            if (g === gatt && descs[active?.handle] === d) complete(GattOp.READ_DESC, status, value)
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (g === gatt && chars[active?.handle] === c) complete(GattOp.WRITE, status)
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (g === gatt && descs[active?.handle] === d) complete(GattOp.WRITE_DESC, status)
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (g !== gatt || !connected || value.size > 512) return
            val handle = chars.entries.firstOrNull { it.value === c }?.key ?: return
            if (!emit(GattFrame(id, GattOp.NOTIFY, handle, data = value))) close()
        }
        override fun onServiceChanged(g: BluetoothGatt) {
            if (g !== gatt || !connected) return
            if (active != null || queue.isNotEmpty()) return end(133, "服务发生变化，请重新连接")
            chars.clear()
            descs.clear()
            if (!emit(GattFrame(id, GattOp.CHANGED))) close()
        }
    }

    private fun end(status: Int, reason: String, reply: Boolean = true) {
        if (id == 0) return
        val message = GattFrame(id, if (!connected && status != 0) GattOp.CONNECT else GattOp.CLOSE,
            status = GattFrame.normalizedStatus(status))
        main.removeCallbacks(timeout)
        active = null
        connected = false
        id = 0
        queue.clear()
        chars.clear()
        descs.clear()
        val previous = gatt
        gatt = null
        runCatching { previous?.disconnect() }
        runCatching { previous?.close() }
        report("$reason · 状态 $status", false)
        if (reply) emit(message)
    }

    fun bluetoothOff() = end(133, "监听端蓝牙已关闭")

    override fun close() {
        finished = true
        end(0, "中继已停止", false)
    }
}

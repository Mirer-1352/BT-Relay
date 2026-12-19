package com.blelay.hook

import android.bluetooth.BluetoothDevice
import com.blelay.BuildConfig
import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import com.blelay.protocol.*
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Method
import java.util.UUID

/** A per-registration LE transport. Hooks run below GattService's permission
 * and client checks. Results re-enter its ordinary callback and database paths.
 * No client process, bond, crypto, or access-control method is modified. */
internal class GattRuntime(
    app: Context, loader: ClassLoader, private val main: Handler,
    private val request: (GattFrame) -> Unit, private val status: (String, Boolean) -> Unit
) {
    private val os = GattPlatform(app, loader)
    private class Route(
        val owner: Any, val radio: Any, val mac: String, val device: BluetoothDevice,
        val client: String, val access: Int, @Volatile var last: Long
    )
    private class Link(val route: Route, val registration: Any, val clientIf: Int, val id: Int) {
        var connected = false
        val pending = ArrayDeque<GattFrame>()
        var table: List<GattRow> = emptyList()
    }

    @Volatile private var route: Route? = null
    @Volatile private var link: Link? = null
    private var next = 0x61000000
    private val responseTimeout = Runnable { link?.let { end(it, 8, "等待监听端响应超时") } }

    private val byAddress = setOf(
        "Disconnect", "ReadPhy", "ReadRemoteRssi", "Refresh", "RegisterForNotifications", "SetPreferredPhy",
        "ConnectionParameterUpdate", "SubrateModeRequest", "SubrateRequest"
    )
    private val byConnection = setOf(
        "ConfigureMTU", "DiscoverServiceByUuid", "ExecuteWrite", "ReadCharacteristic", "ReadDescriptor",
        "ReadUsingCharacteristicUuid", "SearchService", "WriteCharacteristic", "WriteDescriptor",
        "OffloadCharacteristics", "UnoffloadCharacteristics"
    )
    init {
        val required = byAddress + byConnection + setOf("Connect", "UnregisterApp")
        val methods = os.nativeType.declaredMethods.filter { it.name.startsWith("gatt") && it.name.endsWith("Native") }
            .associateBy { it.name.removePrefix("gatt").removePrefix("Client").removeSuffix("Native") }
        val optional = setOf("OffloadCharacteristics", "UnoffloadCharacteristics", "SubrateModeRequest", "SubrateRequest")
        for (name in required - optional) check(methods.containsKey(name)) { "缺少 GATT 接口 $name" }
        val installed = mutableListOf<XC_MethodHook.Unhook>()
        try {
            for (name in required) {
                val method = methods[name] ?: continue
                installed.add(XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (route == null && link == null) return
                        try { intercept(name, param) }
                        catch (t: Throwable) { errorLog("匹配 $name", t) }
                    }
                }))
            }
        } catch (t: Throwable) {
            installed.forEach { runCatching { it.unhook() } }
            throw t
        }
    }

    fun activate(ad: ScanSample, client: String, access: Int) {
        require(!ad.demo && GattAccess.client(client) && access in 1..2)
        val current = route
        val now = SystemClock.elapsedRealtime()
        val owner = os.current()
        if (current != null && current.owner === owner && current.client == client &&
            current.mac == ad.mac && current.access == access) {
            if (ad.eventType and 1 != 0) current.last = now
            return
        }
        clear()
        if (ad.eventType and 1 == 0) return
        route = Route(owner, os.radio(owner), ad.mac, os.device(ad.mac, ad.addressType), client, access, now)
        report("等待 $client 连接", false)
    }

    fun clear() {
        route = null
        link?.let { end(it, 8, "中继已停止") }
    }

    private fun intercept(name: String, p: XC_MethodHook.MethodHookParam) {
        val args = p.args
        val key = args.firstOrNull() as? Int ?: return
        val selected = route
        if (name == "Connect") {
            if (selected == null || p.thisObject !== selected.radio || args[1] != selected.mac) return
            val registration = os.registered(selected.owner, key) ?: return
            if (!os.allowed(registration, selected.client)) return
            p.result = null
            main.post { guarded {
                if (os.registered(selected.owner, key) !== registration) return@guarded
                val id = ++next
                val busy = link != null
                if (route !== selected || busy || SystemClock.elapsedRealtime() - selected.last !in 0..15000) {
                    os.connected.invoke(selected.owner, key, id, 2, if (busy) 132 else 133, selected.device)
                    report(if (busy) "已有连接" else "缺少新鲜广播", link?.connected == true)
                    return@guarded
                }
                val active = Link(selected, registration, key, id)
                link = active
                report("${selected.client} 正在经监听端连接", false)
                submit(active, GattFrame(id, GattOp.CONNECT))
            } }
            return
        }
        val active = link ?: return
        if (active.route.radio !== p.thisObject) return
        if (name == "UnregisterApp") {
            if (key == active.clientIf) main.post { guarded {
                if (link === active) end(active, 0, "客户端已释放", callback = false)
            } }
            return // Android still owns client registration and must always release it.
        }
        if (name in byAddress) {
            if (key != active.clientIf || args[1] != active.route.mac) return
        } else if (key != active.id) return
        p.result = if ((p.method as Method).returnType == Integer.TYPE) 6 else null
        val snapshot = args.map { if (it is ByteArray) it.copyOf() else it }
        main.post { guarded {
            if (link === active) command(active, name, snapshot)
        } }
    }

    private fun command(l: Link, name: String, a: List<Any?>) {
        val id = l.id
        val owner = l.route.owner
        fun n(i: Int) = a[i] as Int
        val f = when (name) {
            "Disconnect" -> return end(l, 0, "应用已断开")
            "SearchService", "DiscoverServiceByUuid" -> GattFrame(id, GattOp.DISCOVER)
            "ReadRemoteRssi" -> GattFrame(id, GattOp.SIGNAL)
            "ConfigureMTU" -> GattFrame(id, GattOp.MTU, arg = n(1))
            "ReadCharacteristic" -> GattFrame(id, GattOp.READ, n(1))
            "ReadDescriptor" -> GattFrame(id, GattOp.READ_DESC, n(1))
            "WriteCharacteristic" -> GattFrame(id, GattOp.WRITE, n(1), n(2), data = a[4] as ByteArray)
            "WriteDescriptor" -> GattFrame(id, GattOp.WRITE_DESC, n(1), data = a[3] as ByteArray)
            "RegisterForNotifications" -> GattFrame(id, GattOp.SUBSCRIBE, n(2), if (a[3] == true) 1 else 0)
            "ReadUsingCharacteristicUuid" -> {
                val id1 = UUID(a[1] as Long, a[2] as Long)
                val handle = l.table.indices.firstOrNull {
                    it + 1 in n(3)..n(4) && l.table[it].kind == GattTable.CHARACTERISTIC && l.table[it].uuid == id1
                }?.plus(1)
                if (handle == null) {
                    os.read.invoke(owner, id, 10, n(3), byteArrayOf())
                    return
                }
                GattFrame(id, GattOp.READ, handle)
            }
            else -> {
                when (name) {
                    "ExecuteWrite" -> os.execute.invoke(owner, id, 6)
                    "ReadPhy" -> os.phyRead.invoke(owner, l.clientIf, l.route.device, 0, 0, 6)
                    "SetPreferredPhy" -> os.phyUpdate.invoke(owner, id, 0, 0, 6)
                    "ConnectionParameterUpdate" -> os.interval.invoke(owner, id, 0, 0, 0, 6)
                }
                return
            }
        }
        if (f.op == GattOp.WRITE || f.op == GattOp.WRITE_DESC) {
            if (!GattAccess.permits(l.route.access, f.op) || f.data.size > 512 ||
                (f.op == GattOp.WRITE && f.arg !in 1..2)) {
                val method = if (f.op == GattOp.WRITE) os.write else os.writeDesc
                method.invoke(owner, l.id, 3, f.handle, f.data)
                report("当前模式不允许此次写入", l.connected)
                return
            }
        }
        submit(l, f)
    }

    private fun submit(l: Link, f: GattFrame) {
        if (l.pending.size >= 24) return end(l, 132, "请求过多")
        f.checked(true)
        if (l.pending.isEmpty()) main.postDelayed(responseTimeout, 26_000)
        l.pending.addLast(f)
        request(f)
    }

    fun result(f: GattFrame) {
        val active = link?.takeIf { it.id == f.id } ?: return
        val owner = active.route.owner
        guarded { os.dispatch(owner, Runnable { guarded callback@{
            if (link !== active) return@callback
            if (os.registered(owner, active.clientIf) !== active.registration)
                return@callback end(active, 0, "客户端已释放", callback = false)
            deliver(active, f)
        } }) }
    }

    private fun deliver(l: Link, f: GattFrame) {
        val owner = l.route.owner
        val id = l.id
        val device = l.route.device
        val s = f.status
        when (f.op) {
            GattOp.CLOSE -> return end(l, s, "外设已断开", cancel = false)
            GattOp.NOTIFY -> {
                if (l.connected && l.table.getOrNull(f.handle - 1)?.kind == GattTable.CHARACTERISTIC)
                    os.notifyClient.invoke(owner, id, device, f.handle, true, f.data)
                return
            }
            GattOp.CHANGED -> {
                l.table = emptyList()
                os.changed.invoke(owner, id)
                return
            }
            else -> Unit
        }
        val original = l.pending.removeFirstOrNull()
        if (original == null || f.op != original.op || f.handle != original.handle)
            return end(l, 133, "响应与请求不符")
        main.removeCallbacks(responseTimeout)
        if (l.pending.isNotEmpty()) main.postDelayed(responseTimeout, 26_000)
        when (f.op) {
            GattOp.CONNECT -> {
                if (s != 0) return end(l, s, "实物连接失败", cancel = false)
                l.connected = true
                os.connected.invoke(owner, l.clientIf, id, BluetoothDevice.TRANSPORT_LE, 0, device)
            }
            GattOp.DISCOVER -> {
                if (s != 0) return end(l, s, "服务发现失败")
                l.table = GattTable.decode(f.data)
                os.database.invoke(owner, id, os.table(l.table))
            }
            GattOp.READ -> os.read.invoke(owner, id, s, f.handle, f.data)
            GattOp.READ_DESC -> os.readDesc.invoke(owner, id, s, f.handle, f.data)
            GattOp.WRITE -> os.write.invoke(owner, id, s, f.handle, original.data)
            GattOp.WRITE_DESC -> os.writeDesc.invoke(owner, id, s, f.handle, original.data)
            GattOp.SUBSCRIBE -> os.subscribe.invoke(owner, id, s, f.arg, f.handle)
            GattOp.SIGNAL -> os.signal.invoke(owner, l.clientIf, device, f.arg, s)
            GattOp.MTU -> os.mtu.invoke(owner, id, s, f.arg)
            else -> return
        }
        val detail = when {
            s != 0 -> "状态 $s"
            f.op == GattOp.DISCOVER -> "${l.table.count { it.kind <= 1 }} 个服务"
            f.op == GattOp.SIGNAL -> "${f.arg} dBm"
            f.op == GattOp.READ || f.op == GattOp.READ_DESC -> "${f.data.size} 字节"
            else -> "成功"
        }
        report("${f.op.label} · $detail", l.connected)
    }

    private fun end(l: Link, code: Int, reason: String, cancel: Boolean = true, callback: Boolean = true) {
        if (link !== l) return
        link = null
        main.removeCallbacks(responseTimeout)
        if (cancel) runCatching { request(GattFrame(l.id, GattOp.CLOSE)) }
        if (callback) try {
            if (os.registered(l.route.owner, l.clientIf) === l.registration) {
                val method = if (l.connected) os.disconnected else os.connected
                val status = if (!l.connected && code == 0) 133 else code
                method.invoke(l.route.owner, l.clientIf, l.id, BluetoothDevice.TRANSPORT_LE, status, l.route.device)
            }
        } catch (t: Throwable) { errorLog("断开", t) }
        report("$reason · 状态 $code", false)
    }
    private fun guarded(block: () -> Unit) {
        try { block() }
        catch (t: Throwable) {
            errorLog("GATT", t)
            link?.let { end(it, 133, "系统回调异常") }
        }
    }
    private fun report(text: String, connected: Boolean) {
        if (BuildConfig.DEBUG) Log.i(HookEntry.TAG, "GATT · $text")
        status(text, connected)
    }
    private fun errorLog(op: String, t: Throwable) {
        val cause = t.cause ?: t
        Log.w(HookEntry.TAG, "GATT $op · ${cause.javaClass.simpleName} · ${cause.message.orEmpty().take(120)}")
    }
}

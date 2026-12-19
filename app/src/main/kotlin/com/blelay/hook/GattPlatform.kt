package com.blelay.hook

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import com.blelay.protocol.GattRow
import com.blelay.protocol.GattTable
import java.util.Optional

/** Android 17 GattService adapter. Resolve the complete callback ABI before
 * routing even a single connect. Unsupported ROMs retain their normal stack. */
internal class GattPlatform(private val app: Context, private val loader: ClassLoader) {
    private fun cls(name: String) = Class.forName("com.android.bluetooth.$name", false, loader)
    private fun Class<*>.fn(name: String, vararg t: Class<*>) =
        getDeclaredMethod(name, *t).apply { isAccessible = true }
    private val i = Integer.TYPE
    private val b = Boolean::class.javaPrimitiveType!!
    private val device = BluetoothDevice::class.java
    private val adapter = cls("btservice.AdapterService")
    private val instance = adapter.fn("deprecatedGetAdapterService")
    private val gatt = adapter.fn("getGattService")
    private val service = cls("gatt.GattService")
    val nativeType = cls("gatt.GattNativeInterface")
    private val native = service.fn("getNativeInterface")
    private val clients = service.fn("getClientMap")
    private val byId = cls("gatt.ContextMap").fn("getById", i)
    private val getUid = cls("gatt.ContextApp").fn("getUid")
    private val schedule = service.fn("doOnGattThread", Runnable::class.java)
    private val rowType = cls("gatt.GattDbElement")
    private val create = rowType.getDeclaredConstructor().apply { isAccessible = true }
    private val fields = listOf("type", "uuid", "id", "attributeHandle", "startHandle", "endHandle",
        "permissions", "properties").associateWith { rowType.getDeclaredField(it).apply { isAccessible = true } }

    val connected = service.fn("onConnectedFromNative", i, i, i, i, device)
    val disconnected = service.fn("onDisconnectedFromNative", i, i, i, i, device)
    val database = service.fn("onGetGattDbFromNative", i, List::class.java)
    val mtu = service.fn("onConfigureMTUFromNative", i, i, i)
    val signal = service.fn("onReadRemoteRssiFromNative", i, device, i, i)
    val read = service.fn("onReadCharacteristicFromNative", i, i, i, ByteArray::class.java)
    val readDesc = service.fn("onReadDescriptorFromNative", i, i, i, ByteArray::class.java)
    val write = service.fn("onWriteCharacteristicFromNative", i, i, i, ByteArray::class.java)
    val writeDesc = service.fn("onWriteDescriptorFromNative", i, i, i, ByteArray::class.java)
    val changed = service.fn("onServiceChangedFromNative", i)
    val notifyClient = service.fn("onNotifyFromNative", i, device, i, b, ByteArray::class.java)
    val subscribe = service.fn("onRegisterForNotificationsFromNative", i, i, i, i)
    val execute = service.fn("onExecuteCompletedFromNative", i, i)
    val phyRead = service.fn("onClientPhyReadFromNative", i, device, i, i, i)
    val phyUpdate = service.fn("onClientPhyUpdateFromNative", i, i, i, i)
    val interval = service.fn("onClientConnUpdateFromNative", i, i, i, i, i)

    fun current(): Any {
        val a = checkNotNull(instance.invoke(null)) { "AdapterService 未就绪" }
        val optional = gatt.invoke(a) as Optional<*>
        return checkNotNull(optional.orElse(null)) { "GattService 未就绪" }
    }
    fun radio(owner: Any): Any = checkNotNull(native.invoke(owner))
    fun registered(owner: Any, client: Int): Any? = byId.invoke(clients.invoke(owner), client)
    fun allowed(registration: Any, pkg: String): Boolean {
        val uid = getUid.invoke(registration) as Int
        // Do not authorize a shared UID or an application selected by the network peer.
        return uid >= 10000 && app.packageManager.getPackagesForUid(uid)?.singleOrNull() == pkg
    }
    fun device(mac: String, type: Int) =
        checkNotNull(app.getSystemService(BluetoothManager::class.java).adapter).getRemoteLeDevice(mac, type)
    fun dispatch(owner: Any, task: Runnable) { schedule.invoke(owner, task) }

    fun table(rows: List<GattRow>): ArrayList<Any> {
        var end = rows.size
        val result = arrayOfNulls<Any>(end)
        for (idx in rows.indices.reversed()) {
            val r = rows[idx]
            val serviceRow = r.kind == GattTable.PRIMARY || r.kind == GattTable.SECONDARY
            val handle = idx + 1
            val item = create.newInstance()
            fun assign(name: String, value: Any) = fields.getValue(name).set(item, value)
            assign("type", r.kind)
            assign("id", handle)
            assign("attributeHandle", handle)
            assign("startHandle", handle)
            assign("endHandle", if (serviceRow) end else handle)
            assign("uuid", r.uuid)
            assign("properties", r.properties)
            assign("permissions", 0)
            result[idx] = item
            if (serviceRow) end = idx
        }
        return result.filterNotNullTo(ArrayList(rows.size))
    }
}

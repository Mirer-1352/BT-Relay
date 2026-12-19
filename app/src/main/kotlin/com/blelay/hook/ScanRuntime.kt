package com.blelay.hook

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.AttributionSource
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import com.blelay.protocol.DiscoveryLabel
import com.blelay.protocol.DiscoveryRead
import com.blelay.protocol.RawAdvertisement
import com.blelay.protocol.ScanSample
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge

/**
 * Android API 37. Resolve the exact types at runtime. Reacquire the
 * controller on every submit, since toggling Bluetooth replaces the instance.
 */
internal class ScanRuntime(private val loader: ClassLoader) {
    private fun clazz(name: String) = Class.forName("com.android.bluetooth.$name", false, loader)
    private fun Class<*>.method(name: String, vararg types: Class<*>) =
        getDeclaredMethod(name, *types).apply { isAccessible = true }
    private val intType = Integer.TYPE
    private val str = String::class.java
    private val serviceType = clazz("btservice.AdapterService")
    private val controllerType = clazz("le_scan.ScanController")
    private val getService = serviceType.method("deprecatedGetAdapterService")
    private val getController = serviceType.method("getBluetoothScanController")
    private val schedule = controllerType.method("doOnScanThread", Runnable::class.java)
    private val report = controllerType.method(
        "onScanResult", intType, intType, str, intType, intType, intType,
        intType, intType, intType, ByteArray::class.java, str
    )
    private fun service() = checkNotNull(getService.invoke(null)) { "蓝牙尚未开启" }
    private fun controller() = checkNotNull(getController.invoke(service())) { "蓝牙扫描线程未就绪" }
    fun checkReady() { controller() }

    fun onScannerThread(sample: ScanSample, stillValid: () -> Boolean, after: (Throwable?, Long, Long) -> Unit) {
        val target = controller()
        schedule.invoke(target, Runnable {
            try {
                if (!stillValid() || target !== controller()) return@Runnable
                val start = SystemClock.elapsedRealtimeNanos()
                with(sample) {
                    report.invoke(target, eventType, addressType, mac, primaryPhy, secondaryPhy,
                        sid, txPower, rssi, interval, raw, mac)
                }
                after(null, start, SystemClock.elapsedRealtimeNanos())
            } catch (t: Throwable) { after(t, 0, 0) }
        })
    }

    // Optional second route. Construct a temporary LE discovery record, never
    // modify real DeviceProperties or the remote device/bond database.
    private val discovering by lazy { serviceType.method("isDiscovering") }
    private val discovery by lazy { Discovery() }
    private val label = DiscoveryLabel()
    private val queries = DiscoveryRead<Any>()
    fun clearDiscovery() {
        queries.clear()
        label.clear()
    }

    // Settings re-queries BluetoothDevice.getName() after receiving ACTION_FOUND.
    // Binder callbacks delimit only the synchronous name/type read. They never
    // edit a binder argument, return value, exception or permission decision.
    // Only a missing record *inside* that read may use the temporary object.
    private val nameSupport by lazy {
        runCatching {
            val binder = clazz("btservice.AdapterServiceBinder")
            val queriesToWatch = listOf("getRemoteName", "getRemoteType").map {
                binder.method(it, BluetoothDevice::class.java, AttributionSource::class.java)
            }
            val properties = discovery.remoteType.method("getDeviceProperties", BluetoothDevice::class.java)
            val scope = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val device = param.args.firstOrNull() as? BluetoothDevice ?: return
                    queries.begin(device.address, SystemClock.elapsedRealtime())
                }
                override fun afterHookedMethod(param: MethodHookParam) { queries.end() }
            }
            queriesToWatch.forEach { XposedBridge.hookMethod(it, scope) }
            XposedBridge.hookMethod(properties, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || param.result != null) return
                    val device = param.args.firstOrNull() as? BluetoothDevice ?: return
                    val info = queries.missing(device.address, SystemClock.elapsedRealtime()) ?: return
                    param.result = info
                }
            })
            Log.i(HookEntry.TAG, "已启用临时设备名称和类型查询")
            true
        }.onFailure { Log.w(HookEntry.TAG, "当前系统不支持补充发现信息", it) }.getOrDefault(false)
    }
    private inner class Discovery {
        val remoteType = clazz("btservice.RemoteDevices")
        val props = clazz("btservice.RemoteDevices\$DeviceProperties")
        val remote = serviceType.method("getRemoteDevices")
        val create = props.getDeclaredConstructor(remoteType).apply { isAccessible = true }
        val device = props.method("setDevice", BluetoothDevice::class.java)
        // Some builds prepare the device classification helper after setDevice.
        // AOSP builds without that vendor extension do not need this step.
        val initializeType = props.declaredMethods.firstOrNull {
            it.name == "initRemoteDeviceType" && it.parameterCount == 0
        }?.apply { isAccessible = true }
        val type = props.method("setDeviceType", intType)
        val resultType = props.method("setDiscoveryResultType", intType)
        val name = props.method("setName", str)
        val rssi = props.method("setRssi", java.lang.Short.TYPE)
        val uuids = props.method("setUuidsFromLeAdvertisingData", Array<ParcelUuid>::class.java)
        val publish = serviceType.method("discoveryResultHandler", props)
    }

    fun offerToDiscovery(context: Context, ad: ScanSample): Boolean {
        val adapterService = service()
        if (discovering.invoke(adapterService) != true) { clearDiscovery(); return false }
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter ?: return false
        val device = adapter.getRemoteLeDevice(ad.mac, ad.addressType)
        try {
            if (device.bondState != BluetoothDevice.BOND_NONE) { clearDiscovery(); return false }
        } catch (_: SecurityException) { clearDiscovery(); return false }
        with(discovery) {
            val info = create.newInstance(remote.invoke(adapterService) ?: return false)
            this.device.invoke(info, device)
            initializeType?.invoke(info)
            type.invoke(info, BluetoothDevice.DEVICE_TYPE_LE)
            resultType.invoke(info, BluetoothDevice.DEVICE_TYPE_LE)
            val at = SystemClock.elapsedRealtime()
            label.publish(ad, at)
            val title = label.lookup(ad.mac, at).orEmpty()
            name.invoke(info, title)
            rssi.invoke(info, ad.rssi.toShort())
            uuids.invoke(info, RawAdvertisement.services(ad.raw).map(::ParcelUuid).toTypedArray() as Any)
            if (title.isNotBlank() && nameSupport) queries.publish(ad.mac, at, info) else queries.clear()
            publish.invoke(adapterService, info)
        }
        return true
    }
}

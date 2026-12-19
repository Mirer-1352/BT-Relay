package com.blelay.listener

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import com.blelay.protocol.ScanSample

object Permissions {
    fun required(scan: Boolean, network: Boolean = true) = buildList {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        if (scan) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (network && Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    fun granted(context: Context, list: List<String>) = list.all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }
    @SuppressLint("MissingPermission")
    fun issue(context: Context, scan: Boolean, network: Boolean = true,
              waitForBluetooth: Boolean = false): String? {
        if (!granted(context, required(scan, network))) return "请在应用权限中允许附近设备" +
            (if (scan) "和精确位置" else "") + (if (network && Build.VERSION.SDK_INT >= 37) "，并允许局域网访问" else "")
        try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: return "系统未提供蓝牙适配器"
            if (!waitForBluetooth && !adapter.isEnabled) return "请先开启系统蓝牙"
            if (scan && context.getSystemService(LocationManager::class.java)?.isLocationEnabled != true)
                return "请打开定位开关以接收完整的 BLE 扫描结果"
        } catch (_: SecurityException) { return "请在应用权限中允许附近设备和位置访问" }
        return null
    }
    @SuppressLint("MissingPermission")
    fun bluetoothEnabled(context: Context) = runCatching {
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    }.getOrDefault(false)
}

/** All scans, including the simulator verification, use the public scanner API. */
@SuppressLint("MissingPermission")
internal class BleScan(private val context: Context, private val target: String? = null,
              private val failed: (String) -> Unit, private val receive: (ScanSample, Long) -> Unit) : ScanRadio {
    private var scanner: BluetoothLeScanner? = null
    private val callback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) { consume(result) }
        override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach(::consume) }
        override fun onScanFailed(code: Int) {
            if (scanner != null) failed("扫描失败 $code · " + when (code) {
                SCAN_FAILED_ALREADY_STARTED -> "已有扫描任务"
                SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "系统注册失败，请稍后再试"
                SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES -> "蓝牙扫描资源不足"
                SCAN_FAILED_SCANNING_TOO_FREQUENTLY -> "启动过于频繁，请等待 30 秒"
                else -> "检查蓝牙开关和权限"
            })
        }
    }

    private fun consume(result: ScanResult) {
        if (scanner == null) return
        try {
            val mac = result.device.address
            if (target != null && target != mac) return
            val record = result.scanRecord ?: return
            val type = result.device.addressType
            val ad = ScanSample(mac, if (type == 1) 1 else 0,
                (record.deviceName ?: result.device.name)?.takeIf { it.toByteArray().size <= 255 },
                record.bytes.copyOf(), result.rssi,
                (if (result.isLegacy) 16 else 0) or (if (result.isConnectable) 1 else 0) or (result.dataStatus shl 5),
                result.primaryPhy, result.secondaryPhy, result.advertisingSid, result.txPower,
                result.periodicAdvertisingInterval)
            receive(ad, result.timestampNanos)
        } catch (_: SecurityException) { failed("蓝牙或位置权限已撤销") }
        catch (_: IllegalArgumentException) { /* Unusable, anonymous or malformed advertisement. */ }
    }

    override fun start() {
        if (scanner != null) return
        try {
            Permissions.issue(context, true, false)?.let { return failed(it) }
            val service = context.getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
                ?: return failed("系统未提供 BLE 扫描器")
            // Android suspends an unfiltered scan when the display is off.
            // A discovery request uses actual GAP-type filters (OR). A known
            // peripheral uses a single, precise hardware address filter.
            val filters = if (target != null) listOf(ScanFilter.Builder().setDeviceAddress(target).build())
            else discoveryFilters()
            val settings = ScanSettings.Builder().setLegacy(false).setReportDelay(0)
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner = service
            service.startScan(filters, settings, callback)
        } catch (e: Exception) { close(); failed("无法启动扫描 · ${e.message}") }
    }
    companion object {
        fun discoveryFilters() = listOf(
            ScanRecord.DATA_TYPE_FLAGS, ScanRecord.DATA_TYPE_LOCAL_NAME_COMPLETE,
            ScanRecord.DATA_TYPE_LOCAL_NAME_SHORT, ScanRecord.DATA_TYPE_MANUFACTURER_SPECIFIC_DATA,
            ScanRecord.DATA_TYPE_SERVICE_DATA_16_BIT, ScanRecord.DATA_TYPE_SERVICE_DATA_32_BIT,
            ScanRecord.DATA_TYPE_SERVICE_DATA_128_BIT, ScanRecord.DATA_TYPE_SERVICE_UUIDS_16_BIT_COMPLETE,
            ScanRecord.DATA_TYPE_SERVICE_UUIDS_16_BIT_PARTIAL, ScanRecord.DATA_TYPE_SERVICE_UUIDS_32_BIT_COMPLETE,
            ScanRecord.DATA_TYPE_SERVICE_UUIDS_32_BIT_PARTIAL, ScanRecord.DATA_TYPE_SERVICE_UUIDS_128_BIT_COMPLETE,
            ScanRecord.DATA_TYPE_SERVICE_UUIDS_128_BIT_PARTIAL, ScanRecord.DATA_TYPE_TX_POWER_LEVEL
        ).map {
            // Type-only filters have null pattern data on some Android builds.
            // Match any first octet while retaining a real GAP type for screen-off scans.
            ScanFilter.Builder().setAdvertisingDataTypeWithData(it, byteArrayOf(0), byteArrayOf(0)).build()
        }
    }

    override fun close() {
        val current = scanner
        scanner = null
        runCatching { current?.stopScan(callback) }
    }
}

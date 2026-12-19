package com.blelay.probe

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.*
import android.text.InputType
import android.util.Log
import android.view.View
import android.widget.*
import java.util.Locale

/** No network permission, no BT Relay IPC, no framework modules, only Android public BLE calls. */
@SuppressLint("MissingPermission")
class MainActivity : Activity() {
    private val permissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
    private val handler = Handler(Looper.getMainLooper())
    private val adapter by lazy { getSystemService(BluetoothManager::class.java).adapter }
    private lateinit var field: EditText
    private lateinit var log: TextView
    private lateinit var button: Button
    private var scan: ScanCallback? = null
    private var link: BluetoothGatt? = null
    private var stage = 0
    private var started = 0L
    private var requested = false
    private var generation = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val density = resources.displayMetrics.density
        fun dp(x: Int) = (x * density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(56), dp(22), dp(30))
            setBackgroundColor(Color.rgb(240, 246, 247))
        }
        fun label(text: String, size: Float) = TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.rgb(13, 66, 70))
            setPadding(0, dp(8), 0, dp(10))
            column.addView(this)
        }
        label("独立 BLE 验证", 25f)
        label("仅使用 Android 蓝牙接口。输入手机中继页显示的临时测试地址，验证发现、连接、服务和标准只读特征。结束后自动断开。", 15f)
        field = EditText(this).apply {
            hint = "C2:… 临时地址"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            isSingleLine = true
            val supplied = intent.getStringExtra("address") ?: getPreferences(MODE_PRIVATE).getString("address", "")
            setText(supplied.orEmpty().take(17))
            column.addView(this)
        }
        button = Button(this).apply {
            text = "开始独立验证"
            setOnClickListener { if (stage == 0) request() else finishRun("已取消") }
            column.addView(this)
        }
        log = label("等待验证", 15f).apply { setTextIsSelectable(true) }
        setContentView(ScrollView(this).apply { addView(column); isFillViewport = true })
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        column.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun request() {
        if (permissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            if (requested) { log.text = "请在系统设置中允许附近设备和精确位置"; return }
            requested = true
            requestPermissions(permissions, 2)
        } else startTest()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 2) request()
    }

    private fun line(text: String) {
        val row = "${SystemClock.elapsedRealtime() - started} ms  $text"
        log.append(row + "\n")
        Log.i("BTRelay-Probe", row)
    }

    private fun startTest() {
        val mac = field.text.toString().trim().uppercase(Locale.ROOT)
        if (!BluetoothAdapter.checkBluetoothAddress(mac) || !mac.startsWith("C2:")) {
            log.text = "请先在 B 端启用隔离验证，然后输入 C2 开头的临时测试地址。"
            return
        }
        getPreferences(MODE_PRIVATE).edit().putString("address", mac).apply()
        val epoch = ++generation
        started = SystemClock.elapsedRealtime()
        stage = 1
        button.text = "停止验证"
        log.text = ""
        line("扫描 $mac")
        handler.postDelayed({ if (generation == epoch) finishRun("超时，最后阶段 $stage") }, 45_000)
        val callback = object : ScanCallback() {
            override fun onScanFailed(errorCode: Int) {
                if (scan === this) finishRun("扫描失败 $errorCode")
            }
            override fun onScanResult(type: Int, result: ScanResult) {
                if (scan !== this || result.device.address != mac || stage != 1) return
                stopScan()
                stage = 2
                line("已发现 ${result.scanRecord?.deviceName.orEmpty()} · ${result.scanRecord?.bytes?.size} 字节")
                try {
                    val settings = BluetoothGattConnectionSettings.Builder()
                        .setTransport(BluetoothDevice.TRANSPORT_LE).setAutoConnectEnabled(false)
                        .setAutomaticMtuEnabled(false).build()
                    link = result.device.connectGatt(settings, mainExecutor, callbacks)
                    if (link == null) finishRun("连接未启动")
                } catch (e: Exception) { finishRun("连接异常 ${e.javaClass.simpleName}") }
            }
        }
        try {
            val ble = adapter?.bluetoothLeScanner ?: return finishRun("请启用蓝牙")
            scan = callback
            ble.startScan(listOf(ScanFilter.Builder().setDeviceAddress(mac).build()),
                ScanSettings.Builder().setLegacy(false).setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        } catch (e: Exception) { finishRun("扫描异常 ${e.javaClass.simpleName}") }
    }

    private val callbacks = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (link !== g) return
            if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                finishRun("连接结束 · 状态 $status")
            } else if (state == BluetoothProfile.STATE_CONNECTED && stage == 2) {
                stage = 3
                line("已建立 GATT 连接")
                if (!g.discoverServices()) finishRun("服务发现未启动")
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (link !== g || stage != 3) return
            if (status != 0 || g.services.isEmpty()) return finishRun("服务发现失败 · $status")
            val chars = g.services.flatMap { it.characteristics }
            val ids = g.services.map { it.uuid.toString().take(8) }
            line("发现 ${ids.size} 个服务，${chars.size} 个特征")
            line("服务前缀 ${ids.take(10).joinToString(" ")}")
            stage = 4
            if (!g.readRemoteRssi()) readStandard(g)
        }
        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (link !== g || stage != 4) return
            line(if (status == 0) "外设连接信号 $rssi dBm" else "RSSI 状态 $status")
            readStandard(g)
        }
        override fun onCharacteristicRead(g: BluetoothGatt, char: BluetoothGattCharacteristic, bytes: ByteArray, status: Int) {
            if (link !== g || stage != 5) return
            line("读取 ${char.uuid.toString().substring(4,8)} · 状态 $status · ${bytes.size} 字节")
            finishRun(if (status == 0) "连接、服务发现和读取通过" else "服务发现通过，读取未通过")
        }
    }

    private fun readStandard(g: BluetoothGatt) {
        stage = 5
        val readable = g.services.flatMap { it.characteristics }
            .filter { it.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0 }
        val candidate = listOf("2a19", "2a24", "2a29", "2a00", "2a01").firstNotNullOfOrNull { uuid ->
            readable.firstOrNull { it.uuid.toString() == "0000$uuid-0000-1000-8000-00805f9b34fb" }
        }
        if (candidate == null) return finishRun("连接与服务发现通过，无可测试的标准只读项")
        if (!g.readCharacteristic(candidate)) finishRun("连接与服务发现通过，读取未启动")
    }

    private fun stopScan() {
        val current = scan ?: return
        scan = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(current) }
    }
    private fun finishRun(reason: String) {
        if (stage == 0) return
        generation++
        line(reason)
        stage = 0
        stopScan()
        link?.let { g ->
            link = null
            runCatching { g.disconnect() }
            handler.postDelayed({ runCatching { g.close() } }, 600)
        }
        button.text = "开始独立验证"
    }
    override fun onDestroy() {
        finishRun("验证结束")
        super.onDestroy()
    }
}

package com.blelay

import android.Manifest
import android.app.*
import android.bluetooth.BluetoothAdapter
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.*
import com.blelay.diagnostics.*
import com.blelay.diagnostics.RelayState.live
import com.blelay.listener.*
import com.blelay.protocol.*
import com.blelay.simulator.SystemBridge
import com.blelay.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

/** One foreground owner for both roles. All state changes and BLE work run on main. */
class RelayService : Service() {
    companion object {
        private const val ID = 1801
        private const val STOP = "stop"
        const val ACCEPT = "accept"
        const val DECLINE = "decline"
        const val SEARCH = "search"
        const val PAUSE = "pause"
        const val CHOOSE = "choose"
        const val VERIFY = "verify"
        const val WIFI = "wifi"
        fun start(context: Context, role: Role, code: String, client: String = "") {
            if (live.value.running) return
            try {
                val token = StartSecret.issue(code)
                context.startForegroundService(Intent(context, RelayService::class.java)
                    .setAction("start").putExtra("role", role.name).putExtra("token", token)
                    .putExtra("client", client))
            } catch (e: Exception) {
                StartSecret.clear()
                live.value = Snapshot(error = "启动失败，请检查蓝牙、权限与系统后台限制")
            }
        }
        fun action(context: Context, action: String, round: Int = 0, mac: String = "") {
            if (live.value.running) runCatching {
                context.startService(Intent(context, RelayService::class.java).setAction(action)
                    .putExtra("round", round).putExtra("mac", mac))
            }.onFailure { error -> live.update { it.copy(error = error.message) } }
        }
        fun stop(context: Context) { context.stopService(Intent(context, RelayService::class.java)) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings get() = (application as BleRelayApp).settings
    private var channel = BleRelayApp.CHANNEL_SCAN
    private val lease by lazy { ListenerLease(this) }
    private val budget = ScanBudget()
    private var listener: ListenerSession? = null
    private val resume = ResumeSelection()
    private var total = GattStats()
    private var frames = 0L
    private var source = false
    private var wakeRenew: Job? = null
    private var verifier: BleScan? = null
    private var timeout: Job? = null
    private var pauseInjection = false
    private val proof = ScanProof()
    private var link: ScanLink? = null
    private var bridge: SystemBridge? = null
    private var stream: RelayStream? = null
    private var alias: String? = null
    private var discovery: DeviceDiscovery? = null
    private var stopping = false
    private var wifiLock: WifiManager.WifiLock? = null
    private var listenerLock: PowerManager.WakeLock? = null
    private var hasReceiver = false
    private var lastNote = ""
    private var summaryAt = 0L
    private val timings = ArrayDeque<Long>()
    private val bluetoothState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (stopping || intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
            if (state != BluetoothAdapter.STATE_OFF && state != BluetoothAdapter.STATE_ON) return
            val on = state == BluetoothAdapter.STATE_ON
            if (!source) {
                if (!on) fail("系统蓝牙已关闭，请开启后重新启动")
                return
            }
            live.update { it.copy(bluetoothOff = !on) }
            listener?.bluetooth(on)
            updateStatus(if (!on) "蓝牙已关闭，继续监听网络"
                else if (stream == null) "正在监听，等待模拟端" else "蓝牙已恢复，模拟端已接入")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (stopping) return START_NOT_STICKY
        when (intent?.action) {
            STOP -> { stopping = true; stopSelf(); return START_NOT_STICKY }
            VERIFY -> if (live.value.running) verify() else stopSelf()
            WIFI -> if (live.value.running) toggleWifi() else stopSelf()
            ACCEPT, DECLINE -> {
                if (!live.value.running) stopSelf()
                else if (!source) link?.decide(intent.getIntExtra("round", 0), intent.action == ACCEPT)
            }
            SEARCH, PAUSE, CHOOSE -> {
                if (!live.value.running) stopSelf()
                else if (!source) {
                    val id = intent.getIntExtra("round", 0)
                    if (id == live.value.search.round) when (intent.action) {
                        SEARCH -> browse(false)
                        PAUSE -> if (id > 0 && live.value.search.scanning) stream?.control(RemoteScan.Pause(id))
                        CHOOSE -> select(intent.getStringExtra("mac").orEmpty())
                    }
                }
            }
            "start", null -> if (!live.value.running) {
                // Only Android's sticky service recreation supplies a null Intent.
                try {
                    if (intent == null) begin(Role.A, null)
                    else begin(Role.valueOf(intent.getStringExtra("role")!!), intent)
                } catch (e: Exception) { fail("启动失败，请检查系统权限和前台服务限制") }
            }
            else -> stopSelf()
        }
        return if (source && !stopping) START_STICKY else START_NOT_STICKY
    }

    private fun begin(role: Role, intent: Intent?) {
        source = role == Role.A
        val port = settings.port
        val host = settings.address
        channel = if (source) BleRelayApp.CHANNEL_SCAN else BleRelayApp.CHANNEL_SIM
        // Complete BLE discovery uses fine location while the visible, user-started
        // listener moves to the background. No location provider is queried.
        val connectedType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val mode = if (source) connectedType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else connectedType
        val note = notification(if (source) "准备监听" else "准备连接")
        try { startForeground(ID, note, mode) }
        catch (e: SecurityException) {
            if (!source || intent != null) throw e
            startForeground(ID, note, connectedType)
            RelayLog.w("恢复", "系统限制后台位置访问，部分广播可能无法接收")
        }
        Permissions.issue(this, source, waitForBluetooth = source && intent == null)?.let { return fail(it) }
        require(port in 1024..65535 && (source || ScanWire.localIPv4(host)))
        val client = if (source) "" else intent?.getStringExtra("client").orEmpty()
        if (!source) require(GattAccess.client(client))
        if (client == GattAccess.PROBE) alias = ScanSample.demo().mac
        val code = if (intent == null) null else StartSecret.take(intent.getStringExtra("token"))
            ?: return fail("配对码已失效，请重新输入")
        live.value = Snapshot(role = role, message = if (intent == null) "正在恢复监听" else "正在准备",
            access = GattAccess.WRITE, client = client, startedAt = SystemClock.elapsedRealtime())
        RelayLog.i("启动", "${role.title} · 端口 $port")
        registerReceiver(bluetoothState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), RECEIVER_EXPORTED)
        hasReceiver = true
        if (source && !Permissions.bluetoothEnabled(this)) live.update { it.copy(bluetoothOff = true) }
        if (!source) {
            bridge = SystemBridge(this, { frame -> stream?.send(frame) == true }) { receipt ->
                if (!pauseInjection && live.value.verifying) proof.report(receipt)?.let(::confirmRelay)
            }.apply { start() }
        }
        scope.launch {
            var prior = false
            live.collect { state ->
                if (prior == state.gattActive || stopping) return@collect
                prior = state.gattActive
                if (state.peer != null) notifyStatus(if (prior) "外设已连接" else "外设已断开 · 等待重新连接")
            }
        }
        scope.launch {
            try {
                val secret = code ?: withContext(Dispatchers.IO) { lease.restore(port) }
                val connection = try {
                    if (source && code != null) {
                        // Crypto work stays off the main thread. Commit the short lease
                        // back on main so an intervening stop cannot resurrect it.
                        lease.clear()
                        try {
                            val sealed = withContext(Dispatchers.IO) { lease.seal(secret, port) }
                            ensureActive()
                            if (stopping) return@launch
                            lease.save(sealed)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            live.update { it.copy(restorable = false) }
                            RelayLog.w("监听", "本机密钥存储不可用，本次仅在进程存活期间监听")
                        }
                    }
                    ScanLink(source, host, port, secret, events, SystemClock::elapsedRealtime)
                } finally { secret.fill('\u0000') }
                if (stopping) { connection.close(); return@launch }
                link = connection
                if (source) discovery = DeviceDiscovery(this@RelayService).apply { register(port) }
                withContext(Dispatchers.IO) { connection.run() }
            } catch (e: CancellationException) { throw e }
            catch (_: java.net.BindException) { fail("监听端口被占用，请停止其他版本或更换端口") }
            catch (e: Exception) {
                fail(if (intent == null) "未能恢复监听，请重新启动监听" else "启动中继失败 · ${e.javaClass.simpleName}")
            } finally { code?.fill('\u0000') }
        }
    }

    private fun browse(automatic: Boolean) {
        val connection = stream?.takeIf { it.open } ?: return
        val s = live.value
        if (source || s.peer == null || s.search.scanning || s.search.choosing.isNotEmpty()) return
        if (!automatic) resume.cancel()
        endVerification("")
        bridge?.clearTarget()
        val fresh = s.search.start()
        live.update { it.resetTarget().copy(search = fresh, error = null) }
        connection.control(RemoteScan.Start(fresh.round))
        updateStatus("正在扫描监听端附近的外设")
    }
    private fun select(mac: String) {
        val connection = stream?.takeIf { it.open } ?: return
        val search = live.value.search
        if (!search.canChoose(mac)) return
        resume.cancel()
        live.update { it.copy(search = search.copy(choosing = mac, issue = "")) }
        connection.control(RemoteScan.Choose(search.round, mac))
    }

    private fun simulatorControl(message: RemoteScan) {
        val before = live.value.search
        if (before.round != message.round) return
        // Unsolicited targets must never be passed to Android.
        val next = runCatching { before.apply(message) }.getOrElse {
            fail("对端返回了未选择的外设，已停止连接")
            return
        }
        live.update { it.copy(search = next) }
        when (message) {
            is RemoteScan.Found -> resume.match(next)?.let(::select)
            is RemoteScan.Finished -> {
                if (resume.requested != null && next.choosing.isEmpty()) {
                    resume.cancel()
                    live.update { it.copy(search = next.copy(issue = "未找到上次的外设，请重新扫描或选择其他设备")) }
                }
                if (next.choosing.isEmpty()) updateStatus("扫描结束 · ${next.devices.size} 台设备")
            }
            is RemoteScan.Selected -> {
                resume.remember(message.mac)
                live.update { it.copy(target = alias ?: message.mac, physical = message.mac, gattStatus = "等待新广播") }
                updateStatus("已选择外设，等待新广播")
            }
            is RemoteScan.Problem -> {
                if (next.selected.isNotEmpty() && !live.value.gattActive && !live.value.gattPending) {
                    endVerification("")
                    bridge?.clearTarget()
                    live.update { it.copy(sample = null, lastAt = 0L) }
                }
                updateStatus("监听端扫描遇到问题")
            }
            else -> Unit
        }
    }
    private fun summary() {
        val now = SystemClock.elapsedRealtime()
        if (summaryAt == 0L || now - summaryAt >= 30000) {
            summaryAt = now
            RelayLog.i("进度", live.value.describe())
        }
    }
    private val dataOperations = setOf(GattOp.READ, GattOp.WRITE, GattOp.READ_DESC, GattOp.WRITE_DESC, GattOp.NOTIFY)
    private fun recordResult(frame: GattFrame) {
        total = total.record(frame)
        val now = SystemClock.elapsedRealtime()
        live.update {
            val transfer = frame.status == 0 && frame.op in dataOperations
            it.copy(stats = it.stats.record(frame), lastDataAt = when {
                transfer -> now
                frame.op == GattOp.CONNECT -> 0L
                else -> it.lastDataAt
            })
        }
        if (live.value.role == Role.B) summary()
        if (frame.op == GattOp.NOTIFY) {
            val count = live.value.stats.notifications
            if (count == 1L || count % 100 == 0L)
                RelayLog.i("GATT", "收到第 $count 条通知 · ${frame.data.size} 字节")
        }
    }
    private val events = object : ScanLink.Observer {
        override fun status(detail: String) { scope.launch {
            if (source && !live.value.registered) live.update { it.copy(registered = true) }
            updateStatus(detail)
        } }
        override fun failed(detail: String) { scope.launch { fail(detail) } }
        override fun awake(active: Boolean) { scope.launch {
            if (!stopping && source) {
                if (active) keepSourceAwake() else releaseCpu()
            }
        } }
        override fun takeover(id: Int) { scope.launch {
            if (stopping || source) return@launch
            live.update { it.copy(takeover = id) }
            if (id != 0) updateStatus("监听端已有连接，请在本机确认是否接管")
        } }
        override fun connected(peer: String?, stream: RelayStream?) { scope.launch {
            if (stopping) return@launch
            timings.clear()
            listener?.close()
            listener = null
            this@RelayService.stream = stream
            if (peer == null || stream == null) {
                if (live.value.peer != null) {
                    endVerification("")
                    bridge?.clearTarget()
                    live.update { it.resetTarget().copy(peer = null) }
                }
                return@launch
            }
            live.update { it.resetTarget().copy(peer = peer, error = null) }
            if (source) {
                listener = ListenerSession(this@RelayService, stream, scope, budget, ::recordResult) { frames++ }
                if (live.value.bluetoothOff) listener?.bluetooth(false)
                updateStatus("模拟端已接入，等待扫描")
            } else {
                updateStatus("配对成功，可以远程扫描")
                if (resume.requested != null) browse(true)
            }
        } }
        override fun control(stream: RelayStream, command: RemoteScan) { scope.launch {
            if (stopping || stream !== this@RelayService.stream || command.round != stream.round) return@launch
            if (source) listener?.control(command) else simulatorControl(command)
        } }
        override fun gatt(stream: RelayStream, round: Int, frame: GattFrame) {
            scope.launch {
                if (stopping || stream !== this@RelayService.stream || !stream.open || round != stream.round) return@launch
                if (source) listener?.request(round, frame)
                else if (bridge?.result(frame) == true) recordResult(frame)
            }
        }
        override fun received(stream: RelayStream, round: Int, ad: ScanSample) {
            val at = SystemClock.elapsedRealtime()
            scope.launch {
                if (stopping || stream !== this@RelayService.stream || !stream.open ||
                    round != stream.round || SystemClock.elapsedRealtime() - at > 1500) return@launch
                val state = live.value
                if (state.search.selected != ad.mac || state.physical != ad.mac || ad.demo) return@launch
                val forwarded = alias?.let { ad.copy(mac = it, addressType = 1) } ?: ad
                if (state.packets == 0L) {
                    RelayLog.i("模拟端", "收到目标首帧 · ${forwarded.mac}")
                    updateStatus("正在中继所选外设")
                }
                frames++
                live.update { it.copy(sample = forwarded, lastAt = at, packets = it.packets + 1,
                    search = if (it.search.issue.isEmpty()) it.search else it.search.copy(issue = "")) }
                if (!pauseInjection) bridge?.forward(forwarded)
                summary()
            }
        }
        override fun progress() = live.value.feedback()
        override fun sent(stream: RelayStream, ad: ScanSample?, status: ScanWire.Progress, rtt: Long) { scope.launch {
            if (stopping || stream !== this@RelayService.stream || !stream.open) return@launch
            if (ad != null) {
                timings.addLast(rtt)
                if (timings.size == 30) {
                    val ordered = timings.sorted()
                    RelayLog.i("延迟", "30 帧加密往返 ms · 中位=${(ordered[14] + ordered[15])/2.0} P95=${ordered[28]} 最小=${ordered.first()} 最大=${ordered.last()}")
                    timings.clear()
                }
            }
            live.update { it.copy(forwarded = it.forwarded + if (ad == null) 0 else 1, remote = status, latency = rtt) }
            summary()
        } }
    }

    private fun verify() {
        val before = live.value
        if (before.gattActive || before.gattPending) return
        if (before.verifying) return endVerification("已停止回读")
        val sample = before.sample ?: return
        if (before.role != Role.B || !before.ready || before.peer == null) return
        Permissions.issue(this, true)?.let { return endVerification(it) }
        pauseInjection = true
        proof.clear()
        bridge?.clearTarget()
        val startedAt = SystemClock.elapsedRealtimeNanos()
        val from = startedAt + 500_000_000L
        var resumedAt = Long.MAX_VALUE
        live.update { it.copy(verifying = true, observed = 0, direct = 0, relayProof = false,
            check = "第一步 · 暂停投递 4 秒，检查模拟端能否直接扫到设备") }
        val scan = BleScan(this, sample.mac, ::endVerification) { result, at ->
            if (result.mac != sample.mac || at < from || !live.value.verifying) return@BleScan
            if (at < resumedAt) {
                live.update { it.copy(direct = (it.direct ?: 0L) + 1) }
            } else {
                proof.observed(result, at)?.let(::confirmRelay)
            }
        }
        verifier = scan
        timeout = scope.launch {
            delay(4500)
            resumedAt = SystemClock.elapsedRealtimeNanos()
            val direct = live.value.direct
            RelayLog.i("对照", "暂停投递 4 秒 · 本机直接收到 $direct 帧 · ${sample.mac}")
            live.update { it.copy(check = "第二步 · 已恢复中继，正在核对广播原文、信号强度和系统时间戳") }
            pauseInjection = false
            delay(20000)
            RelayLog.w("回读", "超时，未核实中继来源 · ${sample.mac}")
            endVerification("未匹配到中继帧，请确认监听端仍在接收新广播，检查定位权限后重试。")
        }
        scan.start()
    }

    private fun confirmRelay(match: ScanProof.Match) {
        if (pauseInjection || !live.value.verifying) return
        val direct = live.value.direct ?: 0
        RelayLog.i("回读", "中继帧 #${match.number} · ${live.value.target} · RAW 一致 · RSSI ${match.rssi} dBm · " +
            "${match.start} < ${match.time} < ${match.end} ns · 本地对照 $direct 帧")
        live.update { it.copy(observed = it.observed + 1, relayProof = true) }
        endVerification("系统回调与中继帧 #${match.number} 的地址、广播原文、信号强度和扫描时间一致。")
    }

    private fun endVerification(message: String) {
        pauseInjection = false
        proof.clear()
        timeout?.cancel()
        timeout = null
        verifier?.close()
        verifier = null
        live.update { it.copy(verifying = false, check = message) }
    }
    private fun fail(reason: String) {
        if (stopping) return
        stopping = true
        RelayLog.e("服务", reason)
        live.update { it.copy(error = reason) }
        stopSelf()
    }
    // No wake lock or BLE registration while the listener waits on accept().
    // A socket is bounded by the handshake/read timeouts and each lease expires.
    private fun keepSourceAwake() {
        releaseCpu()
        runCatching {
            val lock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BTRelay:ActiveSession")
                .apply { setReferenceCounted(false) }
            listenerLock = lock
            lock.acquire(120_000L)
            wakeRenew = scope.launch {
                while (isActive && !stopping) {
                    delay(90_000L)
                    if (stopping || listenerLock !== lock) break
                    if (runCatching { lock.acquire(120_000L) }.isFailure) break
                }
            }
        }.onFailure { RelayLog.w("监听", "无法申请会话唤醒锁") }
    }
    private fun releaseCpu() {
        wakeRenew?.cancel()
        wakeRenew = null
        listenerLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
        listenerLock = null
    }
    private fun toggleWifi() {
        if (!live.value.running) return
        try {
            if (wifiLock == null) {
                val wifi = applicationContext.getSystemService(WifiManager::class.java)
                wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "BTRelay:Scan").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } else releaseWifi()
            val held = wifiLock?.isHeld == true
            live.update { it.copy(fastWifi = held) }
            timings.clear()
            RelayLog.i("Wi-Fi", if (held) "已请求前台低延迟模式" else "已释放低延迟模式")
        } catch (e: Exception) {
            releaseWifi()
            RelayLog.w("Wi-Fi", "低延迟模式不可用", e)
            live.update { it.copy(fastWifi = false, error = "系统不支持低延迟 Wi-Fi，继续普通模式") }
        }
    }
    private fun releaseWifi() {
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
    }
    private fun notification(text: String) = Notification.Builder(this, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(if (source) "BT Relay · 监听端" else "BT Relay · 模拟端")
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentText(text).setOnlyAlertOnce(true).setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(Notification.Action.Builder(null, "停止",
            PendingIntent.getService(this, 2, Intent(this, RelayService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build())
        .build()
    private fun updateStatus(text: String) {
        if (stopping) return
        live.update { it.copy(message = text) }
        RelayLog.i("链路", text)
        notifyStatus(text)
    }
    private fun notifyStatus(text: String) {
        if (stopping || lastNote == text || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        lastNote = text
        runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification(text)) }
    }
    override fun onDestroy() {
        stopping = true
        val final = live.value
        RelayLog.i("停止", final.describe())
        final.role?.let { role ->
            val elapsed = (SystemClock.elapsedRealtime() - final.startedAt).coerceAtLeast(0)
            if (elapsed >= 1000 || frames > 0 || total.connections > 0) {
                val receipt = SessionReport(System.currentTimeMillis(), elapsed, role, frames, total)
                RelayState.last.value = receipt
                runCatching { SessionHistory(this).save(receipt) }
                    .onFailure { RelayLog.w("记录", "本次摘要未能写入") }
            }
        }
        scope.cancel()
        listener?.close()
        StartSecret.clear()
        if (source) runCatching { lease.clear() }
        verifier?.close()
        bridge?.close()
        releaseWifi()
        releaseCpu()
        discovery?.close()
        link?.close()
        if (hasReceiver) runCatching { unregisterReceiver(bluetoothState) }
        live.value = Snapshot(message = "服务已停止", error = live.value.error)
        super.onDestroy()
    }
}

fun Snapshot.describe() = "角色=${role?.title} 对端=$peer MAC=$target 广播=$packets 已传=$forwarded 模块=$ready 扫描线程=$system 发现=$discovery 回读=$observed 本地对照=$direct 中继核对=$relayProof GATT=$access/$gattActive ${stats.summary()} 模拟端回执=$remote"

package com.blelay.listener

import com.blelay.protocol.*
import java.io.Closeable

internal interface ScanRadio : Closeable { fun start() }
internal typealias RadioFactory = (String?, (String) -> Unit, (ScanSample, Long) -> Unit) -> ScanRadio

/** Stay below the typical per-app BLE scanner registration quota. Reusing
 * this budget across network reconnects also covers quick device switches. */
internal class ScanBudget {
    private val registrations = ArrayDeque<Long>()
    fun reserve(now: Long): Boolean {
        while (registrations.isNotEmpty() && now - registrations.first() >= 31_000) registrations.removeFirst()
        if (registrations.size >= 4) return false
        registrations.addLast(now)
        return true
    }
}

/** Main-thread radio owner for one authenticated simulator. No scans before
 * an explicit request. Only real, newly sampled advertisements are relayed. */
internal class RemoteScanner(
    private val clock: () -> Long, private val radio: RadioFactory, private val budget: ScanBudget,
    private val busy: () -> Boolean, private val reply: (RemoteScan) -> Unit,
    private val prepare: (String) -> Unit, private val publish: (ScanSample, Long) -> Unit
) : Closeable {
    private val directory = ScanDirectory()
    private var scanner: ScanRadio? = null
    private var closed = false
    private var enabled = true
    private var epoch = 0
    private var deadline = 0L
    private var retryAt = 0L
    private var throttled = false
    private var recovery: ScanRecovery? = null
    private var gate: SampleGate? = null
    val size get() = directory.size
    val scanning get() = directory.scanning
    val waitingForSlot get() = throttled

    fun command(message: RemoteScan) {
        if (closed) return
        val id = message.round
        when (message) {
            is RemoteScan.Start -> {
                if (!directory.begin(id)) return
                stopRadio()
                recovery = null
                gate = null
                prepare("")
                openRadio()
            }
            is RemoteScan.Pause -> finish(id)
            is RemoteScan.Choose -> {
                if (id != directory.round || directory.selected.isNotEmpty()) return
                if (!enabled) {
                    reply(RemoteScan.Problem(id, "监听端蓝牙已关闭，请开启后重新扫描"))
                    return
                }
                if (!directory.select(id, message.mac, clock())) {
                    finish(id)
                    reply(RemoteScan.Problem(id, "外设已过期或不在本次列表，请重新扫描"))
                    return
                }
                stopRadio()
                gate = SampleGate(message.mac, false)
                prepare(message.mac)
                reply(RemoteScan.Selected(id, message.mac))
                openRadio()
            }
            else -> error("扫描指令方向不符")
        }
    }

    /** Adapter resets must not revoke a user's network listener. Never
     * turn Bluetooth on. Recover only a previously selected address. */
    fun bluetooth(on: Boolean) {
        if (closed || enabled == on) return
        enabled = on
        if (directory.round == 0) return
        if (!on) suspendRadio()
        else if (directory.selected.isNotEmpty()) openRadio()
    }

    private fun suspendRadio() {
        val id = directory.round
        stopRadio()
        recovery = null
        if (directory.selected.isNotEmpty()) {
            reply(RemoteScan.Problem(id, "监听端蓝牙已关闭，开启后将重新查找已选外设"))
        } else {
            directory.pause(id)
            flush()
            reply(RemoteScan.Problem(id, "监听端蓝牙已关闭，请开启后重新扫描"))
        }
    }

    private fun openRadio() {
        if (!enabled) return suspendRadio()
        val now = clock()
        val id = directory.round
        if (!budget.reserve(now)) {
            if (!throttled) reply(RemoteScan.Waiting(id, true))
            throttled = true
            retryAt = now + 1000L
            return
        }
        retryAt = 0L
        if (throttled) reply(RemoteScan.Waiting(id, false))
        throttled = false
        val mac = directory.selected.ifBlank { null }
        if (mac == null) {
            deadline = now + RemoteScan.DURATION_SECONDS * 1000L
            reply(RemoteScan.Started(id))
        } else if (recovery == null) recovery = ScanRecovery(now)
        val ticket = ++epoch
        val opened = radio(mac, { error ->
            if (ticket == epoch && !closed) {
                stopRadio()
                if (mac == null) {
                    directory.pause(id)
                    flush()
                } else retryAt = clock() + 32_000L
                val detail = error.filterNot(Char::isISOControl).take(120).ifBlank { "扫描失败" }
                reply(RemoteScan.Problem(id, if (mac == null) detail else "$detail，稍后自动重试"))
            }
        }, { sample, seen ->
            if (!closed && ticket == epoch) {
                val at = clock()
                if (mac == null) directory.observe(id, sample, seen, at)
                else if (gate?.accept(sample, seen, at) == true) {
                    recovery?.observed(at)
                    publish(sample, at)
                }
            }
        })
        scanner = opened
        opened.start()
    }

    private fun flush() { directory.drain(clock()).forEach(reply) }
    private fun finish(id: Int) {
        if (!directory.pause(id)) return
        stopRadio()
        flush()
        reply(RemoteScan.Finished(id))
    }
    /** Invoked only while the network peer exists. */
    fun tick() {
        if (closed || !enabled) return
        val now = clock()
        if (retryAt > 0) {
            if (now >= retryAt) openRadio()
            return
        }
        if (directory.scanning) {
            if (now >= deadline) finish(directory.round) else flush()
        } else if (recovery?.restart(now, busy()) == true) {
            stopRadio()
            retryAt = now + 450
        }
    }

    private fun stopRadio() {
        epoch++
        throttled = false
        retryAt = 0L
        scanner?.close()
        scanner = null
    }
    override fun close() {
        closed = true
        stopRadio()
        recovery = null
        gate = null
    }
}

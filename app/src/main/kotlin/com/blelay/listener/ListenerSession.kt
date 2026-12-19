package com.blelay.listener

import android.content.Context
import android.os.SystemClock
import com.blelay.diagnostics.*
import com.blelay.diagnostics.RelayState.live
import com.blelay.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import java.io.Closeable

/** This object and all physical BLE resources last at most one verified connection. */
internal class ListenerSession(
    private val context: Context, private val stream: RelayStream, scope: CoroutineScope, budget: ScanBudget,
    private val onResult: (GattFrame) -> Unit, private val observed: () -> Unit
) : Closeable {
    private var peripheral: SourceGatt? = null
    private var current = 0
    private val radio: RemoteScanner = RemoteScanner(
        SystemClock::elapsedRealtime, { mac, failed, receive ->
            BleScan(context, mac, failed) { ad, nanos -> receive(ad, nanos / 1_000_000L) }
        }, budget, { peripheral?.busy == true }, ::reply, ::prepare, ::publish
    )
    private val ticker = scope.launch {
        while (isActive && stream.open) {
            delay(350)
            if (!stream.open) break
            radio.tick()
            if (live.value.waitingForSlot != radio.waitingForSlot)
                live.update { it.copy(waitingForSlot = radio.waitingForSlot) }
        }
    }

    fun bluetooth(on: Boolean) {
        if (!on) {
            peripheral?.bluetoothOff()
            live.update { it.copy(sample = null, lastAt = 0L, waitingForSlot = false) }
        }
        radio.bluetooth(on)
    }

    fun control(message: RemoteScan) {
        if (!stream.open || stream.round != message.round) return
        if (message is RemoteScan.Start) {
            if (message.round <= current) return
            current = message.round
            live.update { it.resetTarget().copy(search = RemoteSession(round = current, scanning = true)) }
        }
        radio.command(message)
        live.update { it.copy(waitingForSlot = radio.waitingForSlot) }
    }

    private fun reply(event: RemoteScan) {
        if (!stream.control(event)) return
        live.update { state ->
            when (event) {
                is RemoteScan.Found -> state.copy(found = radio.size)
                is RemoteScan.Finished -> state.copy(search = state.search.copy(scanning = false))
                is RemoteScan.Problem -> state.copy(search = state.search.copy(scanning = false, issue = event.detail))
                is RemoteScan.Selected -> state.copy(search = RemoteSession(round = event.round, selected = event.mac),
                    target = event.mac, gattStatus = "等待外设广播")
                else -> state
            }
        }
    }

    private fun prepare(mac: String) {
        val old = peripheral
        peripheral = null
        old?.close()
        if (mac.isEmpty()) return
        val round = current
        peripheral = SourceGatt(context, mac, GattAccess.WRITE, {
            val state = live.value
            state.sample?.takeIf { stream.open && stream.round == round && it.mac == mac &&
                SystemClock.elapsedRealtime() - state.lastAt in 0..15_000L }
        }, { frame ->
            val sent = stream.round == round && stream.target == mac && stream.send(frame)
            if (sent) onResult(frame)
            sent
        }) { text, connected ->
            if (current == round && stream.round == round && stream.open) {
                RelayLog.i("GATT", text)
                live.update { it.copy(gattStatus = text, gattActive = connected, gattPending = peripheral?.busy == true && !connected) }
            }
        }
    }

    private fun publish(sample: ScanSample, at: Long) {
        if (!stream.open || stream.round != current || stream.target != sample.mac) return
        if (live.value.packets == 0L) RelayLog.i("监听端", "收到目标首帧 · ${sample.mac}")
        live.update { it.copy(sample = sample, packets = it.packets + 1, lastAt = at,
            search = if (it.search.issue.isEmpty()) it.search else it.search.copy(issue = "")) }
        observed()
        stream.offer(sample)
    }
    fun request(round: Int, frame: GattFrame) {
        if (stream.open && stream.round == current && current == round) peripheral?.accept(frame)
    }
    override fun close() {
        current = 0
        ticker.cancel()
        radio.close()
        peripheral?.close()
        peripheral = null
    }
}

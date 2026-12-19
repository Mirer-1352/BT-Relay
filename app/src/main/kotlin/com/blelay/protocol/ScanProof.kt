package com.blelay.protocol

/**
 * Both times are measured on the receiver, on the same elapsedRealtimeNanos
 * clock. The platform serializes native and remote callbacks on its scan
 * thread. A local radio result cannot be constructed inside our synchronous
 * call to ScanController.onScanResult. Either IPC can arrive first.
 */
class ScanProof {
    data class Receipt(val number: Int, val frame: ScanSample, val start: Long, val end: Long)
    data class Observation(val frame: ScanSample, val time: Long)
    data class Match(val number: Int, val start: Long, val time: Long, val end: Long, val rssi: Int)
    private val windows = ArrayDeque<Receipt>()
    private val results = ArrayDeque<Observation>()

    fun report(receipt: Receipt): Match? {
        if (receipt.number <= 0 || receipt.start <= 0 || receipt.end < receipt.start ||
            receipt.end - receipt.start > 250_000_000) return null
        val candidate = results.firstOrNull { matches(receipt, it) }
        if (candidate != null) {
            results.remove(candidate)
            return match(receipt, candidate)
        }
        if (windows.size >= 32) windows.removeFirst()
        windows.addLast(receipt)
        return null
    }

    fun observed(frame: ScanSample, time: Long): Match? {
        val result = Observation(frame, time)
        val receipt = windows.firstOrNull { matches(it, result) }
        if (receipt != null) {
            windows.remove(receipt)
            return match(receipt, result)
        }
        if (results.size >= 64) results.removeFirst()
        results.addLast(result)
        return null
    }

    private fun matches(window: Receipt, result: Observation): Boolean {
        if (result.time <= window.start || result.time >= window.end) return false
        val a = window.frame
        val b = result.frame
        return a.mac == b.mac && a.rssi == b.rssi && a.raw.contentEquals(b.raw)
    }

    private fun match(w: Receipt, r: Observation) = Match(w.number, w.start, r.time, w.end, w.frame.rssi)
    fun clear() { windows.clear(); results.clear() }
}

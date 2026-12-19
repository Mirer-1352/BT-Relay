package com.blelay.protocol

/** Reopen a lost scan without repeatedly restarting while the peripheral is
 * out of range or intentionally quiet during a GATT connection. */
internal class ScanRecovery(start: Long) {
    private var next = start + 21_000L
    private var retries = 0
    fun observed(at: Long) {
        retries = 0
        next = at + 21_000
    }
    fun restart(now: Long, connected: Boolean): Boolean {
        if (connected) { observed(now); return false }
        if (now < next) return false
        next = now + when (retries++) {
            0 -> 45_000L
            1 -> 90_000L
            else -> 180_000L
        }
        return true
    }
}

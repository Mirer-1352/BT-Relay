package com.blelay.diagnostics

import com.blelay.protocol.GattFrame
import com.blelay.protocol.GattOp

/** Count confirmed operations. Do not capture the application protocol or values. */
data class GattStats(
    val connections: Long = 0,
    val reads: Long = 0,
    val writes: Long = 0,
    val descriptorWrites: Long = 0,
    val notifications: Long = 0,
    val failures: Long = 0
) {
    fun record(frame: GattFrame): GattStats {
        if (frame.status != 0) return copy(failures = failures + 1)
        return when (frame.op) {
            GattOp.CONNECT -> copy(connections = connections + 1)
            GattOp.READ, GattOp.READ_DESC -> copy(reads = reads + 1)
            GattOp.WRITE -> copy(writes = writes + 1)
            GattOp.WRITE_DESC -> copy(descriptorWrites = descriptorWrites + 1)
            GattOp.NOTIFY -> copy(notifications = notifications + 1)
            else -> this
        }
    }
    fun summary() = "连接 $connections · 读 $reads · 写 $writes · 写描述符 $descriptorWrites · 通知 $notifications · 失败 $failures"
}

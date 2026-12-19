package com.blelay.diagnostics

import android.content.Context
import android.util.AtomicFile
import androidx.core.util.writeBytes
import java.io.*

/** A tiny local receipt survives process death. No identifiers, addresses or
 * payloads are necessary for a user to tell whether a session was productive. */
data class SessionReport(
    val endedAt: Long, val durationMs: Long, val role: Role,
    val frames: Long, val stats: GattStats
) {
    fun encode(): ByteArray {
        require(listOf(endedAt, durationMs, frames, stats.connections, stats.reads, stats.writes,
            stats.descriptorWrites, stats.notifications, stats.failures).all { it >= 0 })
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.writeInt(0x42535201)
                it.writeLong(endedAt)
                it.writeLong(durationMs)
                it.writeUTF(role.name)
                it.writeLong(frames)
                it.writeLong(stats.connections)
                it.writeLong(stats.reads)
                it.writeLong(stats.writes)
                it.writeLong(stats.descriptorWrites)
                it.writeLong(stats.notifications)
                it.writeLong(stats.failures)
            }
        }.toByteArray()
    }
    companion object {
        fun decode(data: ByteArray): SessionReport {
            require(data.size < 128)
            return DataInputStream(data.inputStream()).use {
                require(it.readInt() == 0x42535201)
                val report = SessionReport(it.readLong(), it.readLong(), Role.valueOf(it.readUTF()),
                    it.readLong(), GattStats(it.readLong(), it.readLong(), it.readLong(), it.readLong(),
                        it.readLong(), it.readLong()))
                require(data.contentEquals(report.encode()))
                report
            }
        }
    }
}
internal class SessionHistory(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "last-session.bin"))
    fun restore(): SessionReport? = runCatching { SessionReport.decode(file.readFully()) }.getOrNull()
    fun save(value: SessionReport) = file.writeBytes(value.encode())
    fun clear() = file.delete()
}

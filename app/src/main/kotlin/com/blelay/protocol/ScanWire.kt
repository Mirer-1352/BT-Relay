package com.blelay.protocol

import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** Adverts and receipts on the shared, paired TLS session. */
object ScanWire {
    const val PORT = 18267
    const val MAGIC = 0x42534306  // BSC, protocol 6. Remote discovery requires PIN authentication.
    const val MAX_SAMPLE = 2048
    const val HEARTBEAT = 0

    data class Progress(val ready: Boolean, val accepted: Long, val observed: Long, val discovery: Long) {
        init { require(accepted >= 0 && observed >= 0 && discovery >= 0) }
    }

    fun transfer(out: DataOutputStream, sequence: Int, sample: ScanSample?) {
        val body = sample?.encode() ?: byteArrayOf()
        require(sequence > 0 && body.size <= MAX_SAMPLE)
        out.writeInt(sequence)
        out.writeShort(body.size)
        out.write(body)
        out.flush()
    }

    fun receive(input: DataInputStream, sequence: Int): ScanSample? {
        require(sequence > 0 && input.readInt() == sequence) { "广播序号错误" }
        val size = input.readUnsignedShort()
        if (size == HEARTBEAT) return null
        require(size <= MAX_SAMPLE) { "广播长度异常" }
        return ScanSample.decode(ByteArray(size).also(input::readFully))
    }

    fun acknowledge(out: DataOutputStream, sequence: Int, progress: Progress) {
        out.writeInt(sequence)
        out.writeBoolean(progress.ready)
        out.writeLong(progress.accepted)
        out.writeLong(progress.observed)
        out.writeLong(progress.discovery)
        out.flush()
    }

    fun progress(input: DataInputStream, sequence: Int): Progress {
        require(input.readInt() == sequence) { "回执序号错误" }
        val flag = input.readUnsignedByte()
        require(flag in 0..1)
        return Progress(flag == 1, input.readLong(), input.readLong(), input.readLong())
    }

    fun fingerprint(key: ByteArray) = RawAdvertisement.hex(
        MessageDigest.getInstance("SHA-256").digest(key)
    ).replace(" ", "")

    fun localIPv4(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 || it.toInt().toString() != it }) return false
        val a = parts[0].toInt()
        val b = parts[1].toInt()
        // 100.64/10 is shared address space, not proof that a VPN is in use.
        // These peers must pass exactly the same mutual TLS and pairing checks.
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127)
    }
}

/** Drop stale, non-selected and high-rate duplicate observations. Never generate a replay. */
class SampleGate(private val selected: String, private val demo: Boolean) {
    private var last: ScanSample? = null
    private var lastTime = Long.MIN_VALUE
    fun accept(sample: ScanSample, seen: Long, now: Long): Boolean {
        if (sample.mac != selected || sample.demo != demo || now - seen !in 0..2000) return false
        val previous = last
        if (previous != null) {
            val minimum = if (previous.raw.contentEquals(sample.raw) && previous.eventType == sample.eventType) 450L else 90L
            if (now - lastTime < minimum) return false
        }
        last = sample
        lastTime = now
        return true
    }
}

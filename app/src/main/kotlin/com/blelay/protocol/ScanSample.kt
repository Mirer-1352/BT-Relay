package com.blelay.protocol

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID

/** A single Android BLE observation. No connection, write or arbitrary RPC is representable. */
data class ScanSample(
    val mac: String, val addressType: Int, val name: String?, val raw: ByteArray,
    val rssi: Int, val eventType: Int, val primaryPhy: Int, val secondaryPhy: Int,
    val sid: Int, val txPower: Int, val interval: Int, val demo: Boolean = false
) {
    init {
        require(mac == canonicalMac(mac) && mac != "00:00:00:00:00:00" && mac != "FF:FF:FF:FF:FF:FF")
        require(addressType in 0..1 && rssi in -127..20 && eventType in 0..127)
        require(primaryPhy == 1 || primaryPhy == 3)
        require(secondaryPhy in 0..4 && (sid in 0..15 || sid == 255))
        require(txPower in -127..20 || txPower == 127)
        require(interval in 0..65535 && raw.size in 1..1650 && (name?.toByteArray()?.size ?: 0) <= 255)
        require(!demo || (name?.startsWith("BTRelay-") == true && eventType == 16))
    }

    fun encode(): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).apply {
            writeByte(SAMPLE_VERSION)
            writeBoolean(demo)
            mac.split(':').forEach { writeByte(it.toInt(16)) }
            writeByte(addressType)
            writeByte(rssi)
            writeByte(eventType)
            writeByte(primaryPhy)
            writeByte(secondaryPhy)
            writeByte(sid)
            writeByte(txPower)
            writeShort(interval)
            val label = name.orEmpty().toByteArray()
            writeByte(label.size)
            write(label)
            writeShort(raw.size)
            write(raw)
        }
    }.toByteArray()

    companion object {
        private const val SAMPLE_VERSION = 1
        private val macPattern = Regex("(?i)(?:[0-9a-f]{12}|(?:[0-9a-f]{2}:){5}[0-9a-f]{2}|(?:[0-9a-f]{2}-){5}[0-9a-f]{2})")
        fun canonicalMac(input: String): String? = input.trim().takeIf(macPattern::matches)
            ?.replace(":", "")?.replace("-", "")?.uppercase(Locale.ROOT)?.chunked(2)?.joinToString(":")

        fun decode(data: ByteArray): ScanSample {
            require(data.size <= 2048)
            return DataInputStream(ByteArrayInputStream(data)).run {
                require(readUnsignedByte() == SAMPLE_VERSION)
                val demo = readUnsignedByte().also { require(it <= 1) } == 1
                val mac = RawAdvertisement.hex(ByteArray(6).also(::readFully)).replace(' ', ':')
                val addressType = readUnsignedByte()
                val rssi = readByte().toInt()
                val event = readUnsignedByte()
                val primary = readUnsignedByte()
                val secondary = readUnsignedByte()
                val sid = readUnsignedByte()
                val tx = readByte().toInt()
                val interval = readUnsignedShort()
                val name = ByteArray(readUnsignedByte()).also(::readFully).decodeToString(throwOnInvalidSequence = true)
                val size = readUnsignedShort()
                require(size == available() && size <= 1650)
                ScanSample(mac, addressType, name.ifEmpty { null }, ByteArray(size).also(::readFully),
                    rssi, event, primary, secondary, sid, tx, interval, demo)
            }
        }

        /** Deliberately synthetic. Never sent over the radio. Random for each new test. */
        fun demo(): ScanSample {
            val addr = ByteArray(6).also(SecureRandom()::nextBytes)
            addr[0] = 0xC2.toByte()
            val mac = RawAdvertisement.hex(addr).replace(' ', ':')
            val name = "BTRelay-" + mac.takeLast(5).replace(":", "")
            val raw = byteArrayOf(2, 1, 6, (name.length + 1).toByte(), 9) + name.toByteArray()
            return ScanSample(mac, 1, name, raw, -58, 16, 1, 0, 255, 127, 0, true)
        }
    }
}

object RawAdvertisement {
    private const val HEX = "0123456789ABCDEF"
    fun hex(bytes: ByteArray) = buildString(bytes.size * 3) {
        bytes.forEachIndexed { i, b ->
            if (i > 0) append(' ')
            append(HEX[(b.toInt() ushr 4) and 15])
            append(HEX[b.toInt() and 15])
        }
    }

    private const val SIG_BASE = "-0000-1000-8000-00805f9b34fb"
    fun short(uuid: UUID): String = uuid.toString().let {
        if (it.endsWith(SIG_BASE)) it.take(8).removePrefix("0000").uppercase(Locale.ROOT) else it
    }
    /** GAP list and service-data UUIDs are little endian, including the 128-bit case. */
    fun services(bytes: ByteArray): List<UUID> {
        val found = linkedSetOf<UUID>()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (b.hasRemaining()) {
            val size = b.get().toInt() and 255
            if (size == 0 || size > b.remaining()) break
            val end = b.position() + size
            val kind = b.get().toInt() and 255
            val width = when (kind) {
                2, 3, 0x16 -> 2
                4, 5, 0x20 -> 4
                6, 7, 0x21 -> 16
                else -> 0
            }
            while (width > 0 && end - b.position() >= width) {
                if (width == 16) {
                    val low = b.long
                    found += UUID(b.long, low)
                } else {
                    val id = if (width == 2) b.short.toInt() and 65535 else b.int
                    found += UUID.fromString(id.toUInt().toString(16).padStart(8, '0') + SIG_BASE)
                }
                if (kind > 7) break
            }
            b.position(end)
        }
        return found.toList()
    }
    fun hasService16(bytes: ByteArray, uuid: Int) =
        uuid in 0..65535 && services(bytes).any { short(it) == uuid.toString(16).padStart(4,'0').uppercase(Locale.ROOT) }
}

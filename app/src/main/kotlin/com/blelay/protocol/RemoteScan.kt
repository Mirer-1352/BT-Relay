package com.blelay.protocol

import java.io.*

/** Only these fields leave the listener before the user chooses a target. */
data class RemoteDevice(
    val mac: String, val name: String, val rssi: Int, val connectable: Boolean, val services: List<String>
) {
    init {
        require(ScanSample.canonicalMac(mac) == mac && mac != "00:00:00:00:00:00" && mac != "FF:FF:FF:FF:FF:FF")
        require(rssi in -127..20 && name.toByteArray().size <= 255 && safeName(name) == name)
        require(services.size <= 12 && services.all { uuid.matches(it) })
    }
    fun matches(query: String): Boolean {
        val text = query.trim()
        return text.isEmpty() || name.contains(text, true) || mac.contains(text, true) ||
            mac.replace(":", "").contains(text.replace("-", "").replace(":", ""), true) ||
            services.any { it.contains(text, true) }
    }

    companion object {
        private val uuid = Regex("[a-fA-F0-9-]{1,36}")
        private val control = Regex("""[\p{Cc}\u202A-\u202E\u2066-\u2069]""")
        private fun safeName(value: String) = control.replace(value, " ").trim()
        fun from(sample: ScanSample, previous: RemoteDevice? = null): RemoteDevice {
            require(!sample.demo && (previous == null || previous.mac == sample.mac))
            val name = safeName(sample.name.orEmpty()).ifBlank { previous?.name.orEmpty() }
            val services = RawAdvertisement.services(sample.raw).map(RawAdvertisement::short)
            return RemoteDevice(sample.mac, name, sample.rssi, sample.eventType and 1 != 0 || previous?.connectable == true,
                (previous?.services.orEmpty() + services).distinct().take(12))
        }
    }
}

/** A scan result belongs to one request on one authenticated socket. Changing
 * targets requires a newer request, even if the old addresses are still visible. */
internal sealed class RemoteScan(val round: Int, val request: Boolean, private val op: Int) {
    init { require(round > 0) }
    class Start(round: Int) : RemoteScan(round, true, 1)
    class Pause(round: Int) : RemoteScan(round, true, 2)
    class Choose(round: Int, val mac: String) : RemoteScan(round, true, 3) {
        init { require(ScanSample.canonicalMac(mac) == mac) }
    }
    class Started(round: Int) : RemoteScan(round, false, 4)
    class Found(round: Int, val devices: List<RemoteDevice>) : RemoteScan(round, false, 5) {
        init { require(devices.size in 1..BATCH && devices.distinctBy { it.mac }.size == devices.size) }
    }
    class Finished(round: Int) : RemoteScan(round, false, 6)
    class Selected(round: Int, val mac: String) : RemoteScan(round, false, 7) {
        init { require(ScanSample.canonicalMac(mac) == mac) }
    }
    class Waiting(round: Int, val waiting: Boolean) : RemoteScan(round, false, 9)
    class Problem(round: Int, val detail: String) : RemoteScan(round, false, 8) {
        init { require(detail.length in 1..160 && detail.none { it.isISOControl() }) }
    }

    fun encode(fromSource: Boolean): ByteArray {
        require(request != fromSource)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(op)
            out.writeInt(round)
            when (this) {
                is Choose -> out.writeUTF(mac)
                is Selected -> out.writeUTF(mac)
                is Problem -> out.writeUTF(detail)
                is Waiting -> out.writeBoolean(waiting)
                is Found -> {
                    out.writeByte(devices.size)
                    devices.forEach { device ->
                        out.writeUTF(device.mac)
                        out.writeUTF(device.name)
                        out.writeByte(device.rssi)
                        out.writeBoolean(device.connectable)
                        out.writeByte(device.services.size)
                        device.services.forEach(out::writeUTF)
                    }
                }
                else -> Unit
            }
        }
        return bytes.toByteArray().also { require(it.size in 5..MAX_SIZE) }
    }
    companion object {
        const val BATCH = 16
        const val MAX_SIZE = 16_384
        const val DURATION_SECONDS = 20
        const val LIMIT = 256
        fun decode(bytes: ByteArray, fromSource: Boolean): RemoteScan {
            require(bytes.size in 5..MAX_SIZE)
            return DataInputStream(bytes.inputStream()).use { input ->
                val op = input.readUnsignedByte()
                val id = input.readInt()
                require(id > 0 && (if (fromSource) op in 4..9 else op in 1..3))
                val result = when (op) {
                    1 -> Start(id)
                    2 -> Pause(id)
                    3 -> Choose(id, input.readUTF())
                    4 -> Started(id)
                    5 -> Found(id, List(input.readUnsignedByte().also { require(it in 1..BATCH) }) {
                        RemoteDevice(input.readUTF(), input.readUTF(), input.readByte().toInt(),
                            input.readUnsignedByte().also { require(it in 0..1) } == 1,
                            List(input.readUnsignedByte().also { require(it <= 12) }) { input.readUTF() })
                    })
                    6 -> Finished(id)
                    7 -> Selected(id, input.readUTF())
                    8 -> Problem(id, input.readUTF())
                    9 -> Waiting(id, input.readUnsignedByte().also { require(it in 0..1) } == 1)
                    else -> error("未知扫描指令")
                }
                require(input.available() == 0)
                result
            }
        }
    }
}

/** Main-thread listener catalogue. A client cannot name an arbitrary device,
 * pick a previous round or access an old advertisement as a new observation. */
internal class ScanDirectory {
    private data class Record(val info: RemoteDevice, val at: Long, val sentAt: Long)
    private val found = linkedMapOf<String, Record>()
    private val updates = linkedSetOf<String>()
    var round = 0
        private set
    var scanning = false
        private set
    var selected = ""
        private set
    val size get() = found.size

    fun begin(id: Int): Boolean {
        if (id <= round) return false
        round = id
        selected = ""
        scanning = true
        found.clear()
        updates.clear()
        return true
    }
    fun observe(id: Int, ad: ScanSample, observedAt: Long, now: Long) {
        if (!scanning || round != id || ad.demo || now - observedAt !in 0..2000L) return
        val last = found[ad.mac]
        if (last == null && found.size >= RemoteScan.LIMIT || last != null && last.at > observedAt) return
        val next = RemoteDevice.from(ad, last?.info)
        if (last == null || last.info.name != next.name || last.info.services != next.services ||
            last.info.connectable != next.connectable || now - last.sentAt >= 1500L) updates.add(ad.mac)
        found[ad.mac] = Record(next, observedAt, last?.sentAt ?: now)
    }
    fun drain(now: Long): List<RemoteScan.Found> {
        val groups = updates.map { key ->
            val item = found.getValue(key)
            found[key] = item.copy(sentAt = now)
            item.info
        }.chunked(RemoteScan.BATCH).map { RemoteScan.Found(round, it) }
        updates.clear()
        return groups
    }
    fun pause(id: Int): Boolean {
        if (id != round || !scanning) return false
        scanning = false
        return true
    }
    fun select(id: Int, mac: String, now: Long): Boolean {
        val item = found[mac] ?: return false
        if (round != id || selected.isNotEmpty() || now - item.at !in 0..120_000L) return false
        selected = mac
        scanning = false
        found.clear()
        updates.clear()
        return true
    }
}

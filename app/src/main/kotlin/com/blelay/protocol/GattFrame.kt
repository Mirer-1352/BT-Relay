package com.blelay.protocol

import java.io.*
import java.util.UUID

/** Permission and request validation for one selected peripheral.
 * The peer cannot supply an address, package name or Android method to call. */
object GattAccess {
    const val SCAN = 0
    const val READ = 1
    const val WRITE = 2
    const val PROBE = "com.blelay.probe"
    private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
    fun client(s: String) = s.length <= 180 && packageName.matches(s) &&
        s != "com.android.bluetooth" && !s.startsWith("com.android.")
    fun permits(mode: Int, op: GattOp): Boolean = when (op) {
        GattOp.NOTIFY, GattOp.CHANGED -> false
        GattOp.WRITE, GattOp.WRITE_DESC -> mode == WRITE
        else -> mode == READ || mode == WRITE
    }
    fun label(mode: Int) = when (mode) {
        READ -> "只读连接"
        WRITE -> "允许读写"
        else -> "仅扫描"
    }
}

enum class GattOp(val code: Int, val label: String) {
    CONNECT(1, "连接"), CLOSE(2, "断开"), DISCOVER(3, "发现服务"),
    READ(4, "读特征"), READ_DESC(5, "读描述符"), WRITE(6, "写特征"),
    WRITE_DESC(7, "写描述符"), SIGNAL(8, "读取 RSSI"), MTU(9, "协商 MTU"),
    SUBSCRIBE(10, "本地订阅"), NOTIFY(11, "通知"), CHANGED(12, "服务变化")
}

data class GattFrame(
    val id: Int, val op: GattOp, val handle: Int = 0, val arg: Int = 0,
    val status: Int = 0, val data: ByteArray = byteArrayOf()
) {
    fun checked(request: Boolean): GattFrame {
        require(id > 0 && status in 0..65535)
        if (request) require(status == 0 && op != GattOp.NOTIFY && op != GattOp.CHANGED)
        when (op) {
            GattOp.READ, GattOp.READ_DESC, GattOp.WRITE, GattOp.WRITE_DESC, GattOp.SUBSCRIBE, GattOp.NOTIFY ->
                require(handle in 1..GattTable.LIMIT)
            else -> require(handle == 0)
        }
        when (op) {
            GattOp.MTU -> require(arg in 23..517)
            GattOp.SIGNAL -> require(if (request) arg == 0 else arg in -128..127)
            GattOp.SUBSCRIBE -> require(arg in 0..1)
            GattOp.WRITE -> require(arg == 1 || arg == 2) // No-response or default, never signed writes.
            else -> require(arg == 0)
        }
        when {
            !request && status != 0 -> require(data.isEmpty())
            !request && op == GattOp.DISCOVER -> GattTable.decode(data)
            request && (op == GattOp.WRITE || op == GattOp.WRITE_DESC) -> require(data.size <= 512)
            !request && (op == GattOp.READ || op == GattOp.READ_DESC || op == GattOp.NOTIFY) -> require(data.size <= 512)
            else -> require(data.isEmpty())
        }
        return this
    }

    fun encode(request: Boolean): ByteArray {
        checked(request)
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).apply {
                writeInt(id); writeByte(op.code); writeShort(handle); writeInt(arg); writeShort(status); write(data)
            }
        }.toByteArray()
    }
    fun result(status: Int = 0, data: ByteArray = byteArrayOf(), arg: Int = this.arg) =
        copy(status = normalizedStatus(status), arg = arg, data = if (status == 0) data else byteArrayOf())
    companion object {
        const val FAILURE = 257
        fun normalizedStatus(raw: Int) = if (raw in 0..65535) raw else FAILURE
        const val MAX_SIZE = 13 + GattTable.LIMIT * 18
        fun decode(raw: ByteArray, request: Boolean): GattFrame {
            require(raw.size in 13..MAX_SIZE)
            return DataInputStream(ByteArrayInputStream(raw)).run {
                val id = readInt()
                val code = readUnsignedByte()
                val op = GattOp.entries.firstOrNull { it.code == code } ?: error("未知 GATT 操作")
                GattFrame(id, op, readUnsignedShort(), readInt(), readUnsignedShort(),
                    ByteArray(available()).also(::readFully)).checked(request)
            }
        }
    }
}

/** Handles on the wire are 1-based positions, never Android object IDs. */
data class GattRow(val kind: Int, val uuid: UUID, val properties: Int = 0)
object GattTable {
    const val LIMIT = 2048
    const val PRIMARY = 0
    const val SECONDARY = 1
    const val CHARACTERISTIC = 3
    const val DESCRIPTOR = 4
    private fun validate(rows: List<GattRow>) {
        require(rows.size in 1..LIMIT)
        var inCharacteristic = false
        rows.forEachIndexed { index, r ->
            require(r.properties in 0..255 && (r.kind == CHARACTERISTIC || r.properties == 0))
            when (r.kind) {
                PRIMARY, SECONDARY -> inCharacteristic = false
                CHARACTERISTIC -> { require(index > 0); inCharacteristic = true }
                DESCRIPTOR -> require(inCharacteristic)
                else -> error("未知 GATT 项目")
            }
        }
    }
    fun encode(rows: List<GattRow>): ByteArray {
        validate(rows)
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).apply {
                for (row in rows) {
                    writeByte(row.kind); writeByte(row.properties)
                    writeLong(row.uuid.mostSignificantBits); writeLong(row.uuid.leastSignificantBits)
                }
            }
        }.toByteArray()
    }
    fun decode(bytes: ByteArray): List<GattRow> {
        require(bytes.size in 18..(LIMIT * 18) && bytes.size % 18 == 0)
        return DataInputStream(ByteArrayInputStream(bytes)).run {
            List(bytes.size / 18) {
                val kind = readUnsignedByte()
                val props = readUnsignedByte()
                GattRow(kind, UUID(readLong(), readLong()), props)
            }.also(::validate)
        }
    }
}

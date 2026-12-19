package com.blelay

import android.content.Context
import android.util.AtomicFile
import androidx.core.util.writeBytes
import com.blelay.diagnostics.RelayLog
import com.blelay.diagnostics.Role
import com.blelay.protocol.ClientSelection
import com.blelay.protocol.Endpoint
import com.blelay.protocol.ScanSample
import com.blelay.protocol.ScanWire
import java.io.*

/** One private, atomic snapshot. No LSPosed preferences or cloud backup of peer trust. */
class Settings(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "relay-v4.bin"))
    @Volatile private var state: StoredOptions = try {
        StoredOptions.decode(file.readFully()).remoteDefaults()
    } catch (_: FileNotFoundException) {
        val prefs = context.getSharedPreferences("bluesim.scan.v3", Context.MODE_PRIVATE)
        val old = context.getSharedPreferences("ble_relay_mode", Context.MODE_PRIVATE)
        StoredOptions(
            role = if (prefs.getString("role", null) == "B") Role.B else Role.A,
            address = prefs.getString("ip", old.getString("listener_ip", "")).orEmpty().takeIf(ScanWire::localIPv4).orEmpty(),
            port = prefs.getInt("port", ScanWire.PORT).takeIf { it in 1024..65535 } ?: ScanWire.PORT,
        )
    } catch (error: Exception) {
        RelayLog.w("配置", "读取地址配置失败，恢复默认值", error)
        StoredOptions()
    }

    val role get() = state.role
    val address get() = state.address
    val port get() = state.port
    val client get() = state.client
    val recent get() = state.recent

    @Synchronized private fun update(transform: (StoredOptions) -> StoredOptions) {
        val next = transform(state)
        file.writeBytes(next.encode())
        state = next
    }

    fun configure(role: Role, address: String, port: Int, client: ClientSelection) = update {
        val simulator = role == Role.B
        require(!simulator || client.active)
        it.copy(role = role, port = port, address = if (simulator) address else it.address,
            mac = "", label = "", pin = null,
            client = if (simulator && !client.probe) client else it.client,
            recent = if (simulator) Endpoint(address, port).remember(it.recent) else it.recent)
    }
    fun forget() = update { it.copy(pin = null, address = "", recent = emptyList()) }
}

/** Compact, versioned and strictly decoded. A truncated pin must not silently become a new pairing. */
internal data class StoredOptions(
    val role: Role = Role.A, val mac: String = "", val label: String = "",
    val address: String = "", val port: Int = ScanWire.PORT, val pin: String? = null,
    val client: ClientSelection = ClientSelection.None, val recent: List<Endpoint> = emptyList()
) {
    // Keep local address history, never auto-select the previous peripheral.
    fun remoteDefaults() = copy(mac = "", label = "", pin = null, client = client.takeIf { it.active && !it.probe }
        ?: ClientSelection.None)
    fun encode(): ByteArray = encode(MAGIC)
    private fun encode(version: Int): ByteArray {
        require(mac.isEmpty() || ScanSample.canonicalMac(mac) == mac)
        require(address.isEmpty() || ScanWire.localIPv4(address))
        require(port in 1024..65535 && (pin == null || validPin(pin)))
        require(label.toByteArray().size <= 255)
        require(recent.size <= 4 && recent.distinct().size == recent.size && !client.probe)
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.writeInt(version)
                it.writeUTF(role.name)
                it.writeUTF(mac)
                it.writeUTF(label)
                it.writeUTF(address)
                it.writeInt(port)
                it.writeUTF(pin.orEmpty())
                if (version != PREVIOUS) {
                    it.writeUTF(client.name)
                    it.writeByte(recent.size)
                    for (peer in recent) { it.writeUTF(peer.host); it.writeInt(peer.port) }
                }
            }
        }.toByteArray()
    }

    companion object {
        private const val PREVIOUS = 0x42534F04
        private const val LEGACY_CLIENT = 0x42534F05
        private const val MAGIC = 0x42534F06
        fun validPin(pin: String) = pin.length == 64 && pin.all { it in '0'..'9' || it in 'A'..'F' }
        fun decode(bytes: ByteArray): StoredOptions {
            require(bytes.size <= 2048)
            return DataInputStream(bytes.inputStream()).use {
                val version = it.readInt()
                require(version == MAGIC || version == LEGACY_CLIENT || version == PREVIOUS)
                val options = StoredOptions(Role.valueOf(it.readUTF()), it.readUTF(), it.readUTF(),
                    it.readUTF(), it.readInt(), it.readUTF().ifEmpty { null },
                    if (version != PREVIOUS) ClientSelection(it.readUTF()) else ClientSelection.None,
                    if (version != PREVIOUS) List(it.readUnsignedByte().also { n -> require(n <= 4) }) { _ ->
                        Endpoint(it.readUTF(), it.readInt())
                    } else emptyList())
                require(options.encode(version).contentEquals(bytes))
                // Older records did not distinguish a preset from a user's explicit choice.
                if (version == LEGACY_CLIENT) options.copy(client = ClientSelection.None) else options
            }
        }
    }
}

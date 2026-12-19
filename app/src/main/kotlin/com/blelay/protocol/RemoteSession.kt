package com.blelay.protocol

/** Session state shared by the simulator UI and the transport adapter. The
 * visible list never becomes a local Bluetooth scan and contains no raw data. */
data class RemoteSession(
    val round: Int = 0,
    val scanning: Boolean = false,
    val devices: List<RemoteDevice> = emptyList(),
    val choosing: String = "",
    val selected: String = "",
    val name: String = "",
    val issue: String = "",
    val waiting: Boolean = false
) {
    val picking get() = round > 0 && selected.isBlank()
    fun start() = RemoteSession(round = round + 1, scanning = true)
    fun canChoose(mac: String) = picking && choosing.isEmpty() && devices.any { it.mac == mac }

    internal fun apply(message: RemoteScan): RemoteSession {
        if (message.round != round || message.request) return this
        return when (message) {
            is RemoteScan.Started -> if (picking) copy(scanning = true, issue = "", waiting = false) else this
            is RemoteScan.Waiting -> copy(waiting = message.waiting)
            is RemoteScan.Found -> if (scanning && picking) {
                val list = devices.associateByTo(linkedMapOf()) { it.mac }
                for (device in message.devices) {
                    if (list.size < RemoteScan.LIMIT || device.mac in list) list[device.mac] = device
                }
                copy(devices = list.values.toList())
            } else this
            is RemoteScan.Finished -> copy(scanning = false, waiting = false)
            is RemoteScan.Selected -> {
                require(picking && choosing == message.mac)
                val device = devices.first { it.mac == message.mac }
                RemoteSession(round = round, selected = device.mac, name = device.name)
            }
            is RemoteScan.Problem -> copy(scanning = false, choosing = "", issue = message.detail, waiting = false)
            else -> this
        }
    }
}

/** Reconnection can find a previously chosen address only through fresh
 * observations from this new session. Never automatically select by name. */
internal class ResumeSelection {
    var requested: String? = null
        private set
    fun remember(mac: String) { requested = mac }
    fun cancel() { requested = null }
    fun match(session: RemoteSession): String? {
        val mac = requested ?: return null
        if (!session.picking || !session.canChoose(mac)) return null
        requested = null
        return mac
    }
}

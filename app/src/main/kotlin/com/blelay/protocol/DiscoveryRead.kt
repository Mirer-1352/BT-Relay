package com.blelay.protocol

/**
 * Select the temporary record only during a public name/type read for the same target.
 * The platform must have reached its normal device lookup. A denied request never does.
 * Publish/clear may run concurrently with binder threads.
 */
class DiscoveryRead<T : Any> {
    private class Record<T>(val mac: String, val time: Long, val properties: T)
    @Volatile private var current: Record<T>? = null
    private val request = ThreadLocal<Record<T>>()

    fun publish(mac: String, at: Long, properties: T) {
        current = Record(mac, at, properties)
    }
    fun clear() { current = null }
    fun begin(mac: String, now: Long) {
        val entry = current
        if (entry != null && entry.mac == mac && now - entry.time in 0 until DiscoveryLabel.TTL_MS)
            request.set(entry)
        else request.remove()
    }
    fun missing(mac: String, now: Long): T? {
        val entry = current ?: return null
        if (entry.mac != mac || entry !== request.get() || now - entry.time !in 0 until DiscoveryLabel.TTL_MS) return null
        return entry.properties
    }
    fun end() { request.remove() }
}

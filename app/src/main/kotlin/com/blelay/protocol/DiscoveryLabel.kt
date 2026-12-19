package com.blelay.protocol

/**
 * Read-only supplement for a freshly discovered, unbonded LE device.
 * It is deliberately separate from Bluetooth's device and bond caches.
 */
class DiscoveryLabel {
    companion object { const val TTL_MS = 5000L }
    private data class Entry(val mac: String, val name: String, val at: Long)
    @Volatile private var current: Entry? = null

    fun publish(sample: ScanSample, at: Long) {
        val name = sample.name?.filterNot { it.isISOControl() || it in '\u202A'..'\u202E' ||
            it in '\u2066'..'\u2069' }?.trim().orEmpty()
        current = if (name.isBlank()) null else Entry(sample.mac, name, at)
    }
    fun lookup(mac: String, now: Long): String? {
        val entry = current ?: return null
        return entry.name.takeIf { mac == entry.mac && now - entry.at in 0 until TTL_MS }
    }
    fun clear() { current = null }
}

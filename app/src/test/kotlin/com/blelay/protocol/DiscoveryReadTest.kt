package com.blelay.protocol

import com.blelay.Fixtures
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.FutureTask

class DiscoveryReadTest {
    private val window = DiscoveryRead<Any>()
    private val info = Any()
    private val mac = Fixtures.mac(1)
    @Test fun isolatedByThreadAndMethodScope() {
        window.publish(mac, 1, info)
        assertNull(window.missing(mac, 1))
        window.begin(mac, 2)
        val read = FutureTask { window.missing(mac, 2) }
        Thread(read).start()
        assertNull(read.get())
        assertNull(window.missing(Fixtures.mac(5), 2))
        assertSame(info, window.missing(mac, 2))
        window.end()
        assertNull(window.missing(mac, 3))
    }
    @Test fun clearOrReplaceInvalidatesAlreadyOpenLookup() {
        window.publish(mac, 2, info)
        window.begin(mac, 2)
        window.clear()
        assertNull(window.missing(mac, 3))
        window.publish(mac, 3, info)
        assertNull(window.missing(mac, 3))
        window.begin(mac, 3)
        assertSame(info, window.missing(mac, 4))
        assertNull(window.missing(mac, 5003))
        window.end()
    }
    @Test fun differentTargetNeverReceivesARecord() {
        window.publish(mac, 9, info)
        window.begin(Fixtures.mac(5), 10)
        assertNull(window.missing(mac, 11))
        window.begin(mac, 5009)
        assertNull(window.missing(mac, 5010))
    }
}

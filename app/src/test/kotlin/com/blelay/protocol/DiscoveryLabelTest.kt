package com.blelay.protocol

import com.blelay.Fixtures
import org.junit.Assert.*
import org.junit.Test

class DiscoveryLabelTest {
    private val label = DiscoveryLabel()
    private val sample = ScanSample.demo()
    @Test fun onlyTheFreshMatchingTargetHasAName() {
        label.publish(sample, 9000)
        assertNull(label.lookup(Fixtures.mac(3), 9000))
        assertNull(label.lookup(sample.mac, 8999))
        assertEquals(sample.name, label.lookup(sample.mac, 9000))
        assertEquals(sample.name, label.lookup(sample.mac, 13999))
        assertNull(label.lookup(sample.mac, 14000))
    }
    @Test fun clearAndSwitchDiscardThePreviousTarget() {
        label.publish(sample, 9000)
        label.clear()
        assertNull(label.lookup(sample.mac, 9000))
        label.publish(sample, 9000)
        label.publish(sample.copy(mac = Fixtures.mac(4)), 9001)
        assertNull(label.lookup(sample.mac, 9002))
    }
    @Test fun doNotInventMissingNamesOrDisplayControlCodes() {
        label.publish(sample.copy(name = "  \nLamp\u202E\u2066 ", demo = false), 100)
        assertEquals("Lamp", label.lookup(sample.mac, 100))
        label.publish(sample.copy(name = null, demo = false), 101)
        assertNull(label.lookup(sample.mac, 102))
    }
}

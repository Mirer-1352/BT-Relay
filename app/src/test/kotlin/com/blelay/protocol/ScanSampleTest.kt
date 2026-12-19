package com.blelay.protocol

import com.blelay.Fixtures
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ScanSampleTest {
    private val example = ScanSample(Fixtures.mac(12), 1, "样例甲", byteArrayOf(3,3,15,24), -75, 17, 1, 0, 255, 127, 0)
    @Test fun macFormats() {
        val lower = example.mac.lowercase()
        for (raw in listOf(lower.replace(":", ""), lower.replace(":", "-"), " $lower ")) {
            assertEquals(example.mac, ScanSample.canonicalMac(raw))
        }
        for (raw in listOf("AABB", "12 34 56 78 90 AB", "XY:11:22:33:44:55", lower.replaceFirst(":", "-"))) {
            assertNull(ScanSample.canonicalMac(raw))
        }
    }

    @Test fun roundTripsFullMetadataAndExtendedPayloads() {
        val examples = listOf(example, example.copy(name = null, sid = 15, raw = ByteArray(1650) { it.toByte() },
            primaryPhy = 3, secondaryPhy = 2, eventType = 65, rssi = -127, interval = 65535, txPower = -30), ScanSample.demo())
        for (ad in examples) {
            val copy = ScanSample.decode(ad.encode())
            assertEquals(ad.copy(raw = copy.raw), copy)
            assertArrayEquals(ad.raw, copy.raw)
        }
    }

    @Test fun rejectsEveryTruncationAndTrailingBytes() {
        val bytes = example.encode()
        for (n in bytes.indices) assertTrue("size $n", runCatching { ScanSample.decode(bytes.copyOf(n)) }.isFailure)
        assertThrows(IllegalArgumentException::class.java) { ScanSample.decode(bytes + 1.toByte()) }
        assertThrows(IllegalArgumentException::class.java) { ScanSample.decode(bytes.clone().apply { this[0]++ }) }
        assertThrows(IllegalArgumentException::class.java) { ScanSample.decode(bytes.clone().apply { this[1] = 2 }) }
    }

    @Test fun rejectsUnusableFields() {
        for (bad in listOf<() -> ScanSample>(
            { example.copy(mac="FF:FF:FF:FF:FF:FF") }, { example.copy(mac="00:00:00:00:00:00") },
            { example.copy(rssi=-128) }, { example.copy(sid=16) }, { example.copy(txPower=21) },
            { example.copy(addressType=2) }, { example.copy(interval=-1) }, { example.copy(primaryPhy=2) },
            { example.copy(raw=ByteArray(1651)) }, { example.copy(name="电".repeat(86)) },
            { example.copy(raw=byteArrayOf()) }, { example.copy(demo=true) }
        )) assertThrows(IllegalArgumentException::class.java) { bad() }
    }

    @Test fun demoHasRandomAddressAndRealGapName() {
        val ad = ScanSample.demo()
        assertTrue(ad.demo)
        assertTrue(ad.mac.startsWith("C2:"))
        assertEquals(0, ad.eventType and 1)
        assertEquals(ad.name, ad.raw.copyOfRange(5, ad.raw.size).decodeToString())
        assertNotEquals(ad.mac, ScanSample.demo().mac)
    }

    @Test fun batteryServiceAndRawHex() {
        assertTrue(RawAdvertisement.hasService16(example.raw, 0x180f))
        assertTrue(RawAdvertisement.hasService16(byteArrayOf(2,1,6,5,0x16,15,24,0,1),0x180f))
        assertFalse(RawAdvertisement.hasService16(byteArrayOf(5,0x16,15,24),0x180f))
        assertFalse(RawAdvertisement.hasService16(byteArrayOf(0),0x180f))
        assertEquals("00 7F 80 FE FF", RawAdvertisement.hex(byteArrayOf(0,127,-128,-2,-1)))
    }

    @Test fun gapAdvertised128And32BitServicesAreLittleEndian() {
        val bytes = byteArrayOf(5,5,0x78,0x56,0x34,0x12,17,7) + ByteArray(16) { it.toByte() }
        assertEquals(listOf(UUID.fromString("12345678-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("0f0e0d0c-0b0a-0908-0706-050403020100")), RawAdvertisement.services(bytes))
    }

    @Test fun serviceDataOnlyParsesItsFirstUuid() {
        assertEquals(1, RawAdvertisement.services(byteArrayOf(5,0x16,1,2,3,4)).size)
        assertTrue(RawAdvertisement.services(byteArrayOf(2,3,0,0)).isEmpty())
    }

    @Test fun selectedTargetFreshnessAndDuplicateGate() {
        val gate = SampleGate(example.mac, false)
        assertFalse(gate.accept(example.copy(mac=Fixtures.mac(13)), 0, 1))
        assertFalse(gate.accept(example, 0, 2100))
        assertFalse(gate.accept(example, 2200, 2199))
        assertTrue(gate.accept(example, 2200, 2200))
        assertFalse(gate.accept(example.copy(raw = example.raw.clone()), 2300, 2300))
        assertTrue(gate.accept(example.copy(raw = byteArrayOf(2,1,6)), 2300, 2300))
        assertTrue(gate.accept(example, 3000, 3000))
    }
}

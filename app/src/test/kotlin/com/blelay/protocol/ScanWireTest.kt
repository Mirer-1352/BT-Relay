package com.blelay.protocol

import com.blelay.Fixtures
import java.io.*
import org.junit.Assert.*
import org.junit.Test

class ScanWireTest {
    private val example = ScanSample.demo()
    private fun bytes(block: (DataOutputStream) -> Unit) = ByteArrayOutputStream().also {
        block(DataOutputStream(it))
    }.toByteArray()
    private fun input(data: ByteArray) = DataInputStream(ByteArrayInputStream(data))
    @Test fun singleByteReadsAndBackToBackFrames() {
        val frames = bytes {
            ScanWire.transfer(it, 1, example)
            ScanWire.transfer(it, 2, null)
            ScanWire.transfer(it, 3, example)
        }
        val stream = DataInputStream(object : ByteArrayInputStream(frames) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1))
        })
        assertArrayEquals(example.raw, ScanWire.receive(stream, 1)!!.raw)
        assertNull(ScanWire.receive(stream, 2))
        assertArrayEquals(example.raw, ScanWire.receive(stream, 3)!!.raw)
        assertEquals(-1, stream.read())
    }
    @Test fun rejectsTruncatedTransfers() {
        val good = bytes { ScanWire.transfer(it, 1, example) }
        for (n in good.indices) assertTrue(runCatching { ScanWire.receive(input(good.copyOf(n)), 1) }.isFailure)
    }
    @Test fun rejectsOutOfOrderSequence() {
        val data = bytes { ScanWire.transfer(it, 2, example) }
        assertThrows(IllegalArgumentException::class.java) { ScanWire.receive(input(data), 1) }
    }
    @Test fun rejectsLengthBeforeAllocation() {
        val data = bytes { it.writeInt(1); it.writeShort(65535) }
        assertThrows(IllegalArgumentException::class.java) { ScanWire.receive(input(data), 1) }
    }
    @Test fun acknowledgmentsDoNotLoseLargeCounters() {
        val progress = ScanWire.Progress(true, 4_500_000_000, 42, 30)
        val data = bytes { ScanWire.acknowledge(it, 18, progress) }
        assertEquals(progress, ScanWire.progress(input(data), 18))
        for (n in data.indices) assertThrows(EOFException::class.java) { ScanWire.progress(input(data.copyOf(n)),18) }
        assertThrows(IllegalArgumentException::class.java) { ScanWire.progress(input(data), 19) }
    }
    @Test fun rejectsInvalidReceiptFlagsAndCounters() {
        val data = bytes { ScanWire.acknowledge(it,1, ScanWire.Progress(false,0,0,0)) }
        assertThrows(IllegalArgumentException::class.java) { ScanWire.progress(input(data.clone().apply { this[4]=8 }), 1) }
        assertThrows(IllegalArgumentException::class.java) { ScanWire.progress(input(data.clone().apply { this[5]=-1 }), 1) }
    }
    @Test fun restrictsLanAddresses() {
        val localRanges = listOf(192 to 168, 10 to 0, 172 to 16, 172 to 31, 169 to 254)
        for ((a, b) in localRanges) assertTrue(ScanWire.localIPv4(Fixtures.ipv4(a, b, 0, 1)))
        val local = Fixtures.local()
        val malformed = listOf("", Fixtures.display(), "localhost", "127.0.0.1", Fixtures.ipv4(172, 32, 0, 1),
            Fixtures.ipv4(192, 168, 256, 0), local.replaceFirst(".", ".."), local.dropLast(1) + "01",
            "$local:80", " ::1", Fixtures.local(-1))
        for (ip in malformed) assertFalse(ScanWire.localIPv4(ip))
    }
    @Test fun onlyUsableCodesAndUnambiguousCharacters() {
        assertTrue(Pairing.valid("85003217"))
        assertTrue(Pairing.valid("Remote_Pad!39"))
        assertFalse(Pairing.valid("abc 1234"))
        assertFalse(Pairing.valid("1234567"))
        assertFalse(Pairing.valid("a".repeat(33)))
        assertTrue(Pairing.valid("a".repeat(32)))
        assertTrue(Pairing.random().matches(Regex("[0-9]{10}")))
    }
    @Test fun allowsTailscaleWithoutOpeningWhole100Range() {
        assertTrue(ScanWire.localIPv4(Fixtures.shared()))
        assertTrue(ScanWire.localIPv4(Fixtures.ipv4(100, 127, 255, 254)))
        assertFalse(ScanWire.localIPv4(Fixtures.ipv4(100, 63, 255, 254)))
        assertFalse(ScanWire.localIPv4(Fixtures.ipv4(100, 128, 0, 1)))
    }
    @Test fun incorrectCodeBackoffExpiresWithoutPermanentLockout() {
        val limit = PairingLimiter()
        repeat(5) { limit.failed(1000L * it) }
        assertEquals(56, limit.waitSeconds(4000))
        repeat(100) { limit.failed(8000) }
        assertEquals(1, limit.waitSeconds(59999))
        assertEquals(0, limit.waitSeconds(60000))
    }
}

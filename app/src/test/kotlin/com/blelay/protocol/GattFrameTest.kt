package com.blelay.protocol

import com.blelay.Fixtures
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class GattFrameTest {
    private val uuid = UUID.randomUUID()
    private val service = GattRow(GattTable.PRIMARY, uuid)
    private val char = GattRow(GattTable.CHARACTERISTIC, uuid, 0x12)
    private val desc = GattRow(GattTable.DESCRIPTOR, uuid)
    private fun invalid(f: () -> Any) = assertTrue(runCatching(f).isFailure)

    @Test fun orderedDatabaseAndDuplicateUuidsSurviveRoundTrip() {
        val rows = listOf(service, char, desc, char, desc, service, char)
        val db = GattFrame(16, GattOp.DISCOVER, data = GattTable.encode(rows))
        val decoded = GattFrame.decode(db.encode(false), false)
        assertEquals(16, decoded.id)
        assertEquals(rows, GattTable.decode(decoded.data))
    }
    @Test fun rejectsDetachedOrMalformedDatabaseElements() {
        for (bad in listOf(emptyList(), listOf(char), listOf(service, desc), listOf(service, char, service, desc),
            listOf(service.copy(kind = 5)), listOf(service.copy(properties = 256)), List(GattTable.LIMIT + 1) { service }))
            invalid { GattTable.encode(bad) }
        invalid { GattTable.decode(ByteArray(17)) }
        invalid { GattFrame.decode(ByteArray(GattFrame.MAX_SIZE + 1), true) }
    }
    @Test fun packetsAreDirectionalAndCannotSupplyAPhysicalDevice() {
        val address = Fixtures.mac(6).toByteArray()
        invalid { GattFrame(1, GattOp.CONNECT, data = address).encode(true) }
        invalid { GattFrame(1, GattOp.CONNECT, handle = 1).encode(true) }
        invalid { GattFrame(1, GattOp.NOTIFY, 2).encode(true) }
        invalid { GattFrame(1, GattOp.CHANGED).encode(true) }
        invalid { GattFrame(1, GattOp.READ, 2, data = address).encode(true) }
        invalid { GattFrame(1, GattOp.WRITE, 2, 2, data = address).encode(false) }
        invalid { GattFrame(1, GattOp.CONNECT, status = 1).encode(true) }
    }
    @Test fun valuesAreBoundedAndNeverEchoWritesInResults() {
        val bytes = ByteArray(512) { it.toByte() }
        val command = GattFrame(128, GattOp.WRITE, 3, 2, data = bytes)
        val encoded = command.encode(true)
        assertArrayEquals(bytes, GattFrame.decode(encoded, true).data)
        assertEquals(0, command.result().encode(false).size - 13)
        assertEquals(0, command.result(3, bytes).data.size)
        invalid { command.copy(arg = 4).encode(true) }
        invalid { command.copy(handle = 0).encode(true) }
        invalid { command.copy(data = ByteArray(513)).encode(true) }
        invalid { command.copy(id = 0).encode(true) }
        for (size in 0..12) invalid { GattFrame.decode(encoded.copyOf(size), true) }
        invalid { GattFrame.decode(encoded.also { it[4] = -1 }, true) }
    }
    @Test fun rejectsIllFormedPackagesAndUnsupportedRequests() {
        assertTrue(GattAccess.client(GattAccess.PROBE))
        for (value in listOf("", "a", "x..y", "com.android.bluetooth", "com.android.settings", "test.*", "foo.bar;"))
            assertFalse(GattAccess.client(value))
        invalid { GattFrame(1, GattOp.MTU, arg = 518).checked(true) }
        invalid { GattFrame(1, GattOp.SIGNAL, arg = -60).checked(true) }
        invalid { GattFrame(1, GattOp.SUBSCRIBE, 1, 2).checked(true) }
    }
}

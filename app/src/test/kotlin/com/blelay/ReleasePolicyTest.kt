package com.blelay

import com.blelay.diagnostics.*
import com.blelay.protocol.*
import com.blelay.ui.*
import java.io.*
import org.junit.Assert.*
import org.junit.Test

class ReleasePolicyTest {
    @Test fun endpointMayBePastedFromAddressCard() {
        val address = Fixtures.shared()
        assertEquals(Endpoint(address, 35432), Endpoint.parse(" $address:35432 ", 10001))
        assertTrue(Endpoint.parse(address, 10001)!!.sharedAddress)
        assertEquals(18267, Endpoint.parse(Fixtures.local(), 18267)!!.port)
        for (bad in listOf("0.0.0.0", Fixtures.display(), address + ":", address + ":2048:3", address + ":4", address + ":65536"))
            assertNull(Endpoint.parse(bad, 18267))
    }
    @Test fun boundedRecentAddressesPreservePortAndOrder() {
        val peers = (0..5).map { Endpoint(Fixtures.local(it), 3322 + it) }
        val recent = peers.fold(emptyList<Endpoint>()) { items, peer -> peer.remember(items) }
        assertEquals(peers.takeLast(4).reversed(), recent)
        assertEquals(listOf(peers[3], peers[5], peers[4], peers[2]), peers[3].remember(recent))
        val options = StoredOptions(client = ClientSelection("org.example.one"), recent = recent)
        assertEquals(options, StoredOptions.decode(options.encode()))
        assertThrows(IllegalArgumentException::class.java) { options.copy(client = ClientSelection.Probe).encode() }
        assertThrows(IllegalArgumentException::class.java) { options.copy(recent = peers).encode() }
    }
    @Test fun legacyPinsRemainPinnedWithoutEnrollingAClient() {
        val legacy = ByteArrayOutputStream()
        DataOutputStream(legacy).use { out ->
            out.writeInt(0x42534F04)
            out.writeUTF("B"); out.writeUTF(""); out.writeUTF("")
            out.writeUTF(Fixtures.local(4)); out.writeInt(3344)
            out.writeUTF("CD".repeat(32))
        }
        val saved = StoredOptions.decode(legacy.toByteArray())
        assertEquals("CD".repeat(32), saved.pin)
        assertEquals(ClientSelection.None, saved.client)
        assertEquals(saved, StoredOptions.decode(saved.encode()))
    }
    @Test fun upgradeDropsOldPinAndPeripheralButKeepsAddressAndClient() {
        val old = StoredOptions(Role.B, Fixtures.mac(1), "Device", Fixtures.local(3), 17173,
            "AB".repeat(32), ClientSelection("com.example.test"))
        val next = StoredOptions.decode(old.encode()).remoteDefaults()
        assertNull(next.pin)
        assertTrue(next.label.isEmpty() && next.mac.isEmpty())
        assertEquals(Fixtures.local(3), next.address)
        assertEquals(17173, next.port)
        assertEquals(old.client, next.client)
        assertEquals(ClientSelection.None, old.copy(client = ClientSelection.None).remoteDefaults().client)
    }
    @Test fun permissionsAreEnforcedAtBothSides() {
        for (op in GattOp.entries) {
            assertFalse(GattAccess.permits(GattAccess.SCAN, op))
            assertFalse(GattAccess.permits(99, op))
            val upstream = op != GattOp.NOTIFY && op != GattOp.CHANGED
            assertEquals(upstream, GattAccess.permits(GattAccess.WRITE, op))
            assertEquals(upstream && op != GattOp.WRITE && op != GattOp.WRITE_DESC, GattAccess.permits(GattAccess.READ, op))
        }
    }
    @Test fun malformedPlatformStatusDoesNotBecomeSuccess() {
        val f = GattFrame(1, GattOp.READ, 2)
        for (status in listOf(-1, Int.MIN_VALUE, 65536)) {
            val answer = f.result(status, byteArrayOf(7))
            assertEquals(GattFrame.FAILURE, answer.status)
            assertTrue(answer.data.isEmpty())
        }
    }
    @Test fun receiptRecordsCountsAndRejectsTruncation() {
        val report = SessionReport(256000, 10532, Role.B, 82, GattStats(1,2,3,4,158,0))
        val data = report.encode()
        assertEquals(report, SessionReport.decode(data))
        for (n in data.indices) assertTrue(runCatching { SessionReport.decode(data.copyOf(n)) }.isFailure)
        assertThrows(IllegalArgumentException::class.java) { SessionReport.decode(data + 0) }
        assertThrows(IllegalArgumentException::class.java) { report.copy(stats = GattStats(reads = -1)).encode() }
        assertEquals("03:11", period(191_000))
        assertEquals("02:03:04", period(7_384_000))
    }
    @Test fun releaseLogsDropAddressesNamesAndLineBreaks() {
        val device = Fixtures.mac(17)
        val host = Fixtures.shared()
        val text = Privacy.line("${Fixtures.exampleApp}\n$device from $host\r")
        assertFalse(text.contains(Fixtures.exampleApp))
        assertFalse(text.contains(host))
        assertFalse(text.contains(device.takeLast(5)))
        assertFalse(text.contains('\n'))
        assertTrue(text.contains("蓝牙地址") && text.contains("网络地址"))
        assertEquals("指定应用", Privacy.line("example.app"))
    }
    @Test fun clientIsOptInForBothFreshAndLegacyInstalls() {
        assertFalse(StoredOptions().client.active)
        val endpoint = Endpoint(Fixtures.local(), 18267)
        val chosen = StoredOptions(role = Role.B, address = endpoint.host, recent = listOf(endpoint),
            client = ClientSelection(Fixtures.exampleApp))
        val legacy = chosen.encode().apply { this[3] = 5 }
        val migrated = StoredOptions.decode(legacy).remoteDefaults()
        assertEquals(Role.B, migrated.role)
        assertEquals(listOf(endpoint), migrated.recent)
        assertEquals(endpoint.host, migrated.address)
        assertFalse(migrated.client.active)
        assertEquals(chosen, StoredOptions.decode(chosen.encode()).remoteDefaults())
    }
    @Test fun realConnectionTakesPrecedenceWhenAdvertisingStops() {
        val now = 38000L
        val info = Snapshot(role = Role.B, peer = Fixtures.local(), ready = true,
            client = Fixtures.exampleApp, access = 2, sample = ScanSample.demo().copy(demo = false, eventType = 17), lastAt = 1000)
        assertEquals(Stage.ACTION, homeStatus(info, false, true, now).stage)
        assertEquals(Stage.CONNECTED, homeStatus(info.copy(gattActive = true), false, true, now).stage)
        assertEquals(Stage.WAITING, homeStatus(info.copy(gattActive = true, peer = null), false, true, now).stage)
        assertEquals(Stage.WAITING, homeStatus(info.copy(gattPending = true), false, true, now).stage)
        assertEquals(Stage.SCANNING, homeStatus(info.copy(lastAt = now), false, true, now).stage)
        assertEquals(Stage.CONNECTED, homeStatus(info.copy(sample = null), false, true, now).stage)
        assertEquals(Stage.ERROR, homeStatus(info.copy(lastAt = now, gattStatus = "GATT 不可用"), false, true, now).stage)
    }
}

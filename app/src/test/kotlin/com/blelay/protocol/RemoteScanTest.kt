package com.blelay.protocol

import com.blelay.Fixtures
import com.blelay.listener.RemoteScanner
import com.blelay.listener.ScanRadio
import com.blelay.listener.ScanBudget
import org.junit.Test
import org.junit.Assert.*

class RemoteScanTest {
    private val ad = ScanSample(Fixtures.mac(8), 1, "Demo Sensor", byteArrayOf(2, 1, 6, 3, 3, 0x0A, 0x18),
        -45, 17, 1, 0, 255, 127, 0)
    private val other = ad.copy(mac = Fixtures.mac(9), name = "Demo Sensor")
    private val device = RemoteDevice.from(ad)

    @Test fun directionalCommandsRoundTripAndRejectTruncationOrTrailingBytes() {
        for (item in listOf(RemoteScan.Start(1), RemoteScan.Pause(1), RemoteScan.Choose(1, ad.mac),
                RemoteScan.Waiting(1, true), RemoteScan.Waiting(1, false), RemoteScan.Started(1), RemoteScan.Found(1, listOf(device)), RemoteScan.Finished(1),
                RemoteScan.Selected(1, ad.mac), RemoteScan.Problem(1, "暂时无法扫描"))) {
            val fromListener = !item.request
            val wire = item.encode(fromListener)
            assertArrayEquals(wire, RemoteScan.decode(wire, fromListener).encode(fromListener))
            assertThrows(IllegalArgumentException::class.java) { RemoteScan.decode(wire, !fromListener) }
            for (length in wire.indices) assertTrue(runCatching { RemoteScan.decode(wire.copyOf(length), fromListener) }.isFailure)
            assertThrows(IllegalArgumentException::class.java) { RemoteScan.decode(wire + 0, fromListener) }
        }
        assertThrows(IllegalArgumentException::class.java) { RemoteScan.Start(0) }
        assertThrows(IllegalArgumentException::class.java) { RemoteScan.Found(1, listOf(device,device)) }
        assertThrows(IllegalArgumentException::class.java) { RemoteScan.Choose(1, "foo") }
        assertThrows(IllegalArgumentException::class.java) { RemoteScan.Problem(1, "hidden\nline") }
        assertThrows(IllegalArgumentException::class.java) { RemoteScan.decode(ByteArray(20_000), true) }
    }

    @Test fun catalogueIsMinimalSearchableAndBounded() {
        val privateAd = ad.copy(raw = byteArrayOf(9, -1) + "SECRET01".toByteArray(), name = "Demo\nSensor")
        val record = RemoteDevice.from(privateAd)
        assertEquals("Demo Sensor", record.name)
        assertFalse(RemoteScan.Found(1, listOf(record)).encode(true).decodeToString().contains("SECRET01"))
        assertTrue(device.matches("sensor"))
        assertTrue(device.matches(ad.mac.replace(":", "").take(8)))
        assertTrue(device.matches(ad.mac.lowercase().replace(":", "-")))
        assertTrue(device.matches("180a"))
        assertFalse(device.matches("other"))
        val directory = ScanDirectory()
        assertTrue(directory.begin(1))
        repeat(320) { index ->
            directory.observe(1, ad.copy(mac = Fixtures.mac(index)), 1, 1)
        }
        assertEquals(256, directory.size)
        val batches = directory.drain(1)
        assertEquals(16, batches.size)
        assertTrue(batches.all { it.devices.size <= RemoteScan.BATCH })
    }

    @Test fun unknownStaleAndPreviousAddressesAreRejected() {
        val directory = ScanDirectory()
        assertTrue(directory.begin(5))
        directory.observe(5, ad, 0, 3000)
        directory.observe(4, ad, 0, 20)
        directory.observe(5, ScanSample.demo(), 0, 20)
        assertEquals(0, directory.size)
        directory.observe(5, ad, 150, 200)
        assertFalse(directory.select(5, other.mac, 300))
        assertFalse(directory.select(5, ad.mac, 121000))
        assertTrue(directory.begin(6))
        assertFalse(directory.select(6, ad.mac, 130000))
        assertFalse(directory.begin(6))
        directory.observe(6, ad, 130000, 130000)
        assertTrue(directory.pause(6))
        assertTrue(directory.select(6, ad.mac, 132000))
        assertFalse(directory.select(6, ad.mac, 132100))
    }

    @Test fun simulatorRejectsUnsolicitedTargetAndIgnoresOldResults() {
        val first = RemoteSession().start().apply(RemoteScan.Found(1, listOf(device)))
        assertThrows(IllegalArgumentException::class.java) { first.apply(RemoteScan.Selected(1, ad.mac)) }
        val choice = first.copy(choosing = ad.mac).apply(RemoteScan.Selected(1, ad.mac))
        assertEquals(ad.mac, choice.selected)
        assertTrue(choice.devices.isEmpty())
        val second = choice.start()
        assertEquals(second, second.apply(RemoteScan.Found(1, listOf(device))))
        assertEquals(second, second.apply(RemoteScan.Selected(1, ad.mac)))
        assertFalse(second.canChoose(ad.mac))
    }

    @Test fun reconnectRequiresFreshAddressNeverEqualName() {
        val reconnect = ResumeSelection()
        reconnect.remember(ad.mac)
        val different = RemoteSession().start().apply(RemoteScan.Found(1, listOf(RemoteDevice.from(other))))
        assertNull(reconnect.match(different))
        val fresh = different.apply(RemoteScan.Found(1, listOf(device)))
        assertEquals(ad.mac, reconnect.match(fresh))
        assertNull(reconnect.match(fresh))
        reconnect.remember(ad.mac)
        reconnect.cancel()
        assertNull(reconnect.match(fresh))
    }

    private class Fake(val mac: String?, val failure: (String) -> Unit,
                       val emit: (ScanSample, Long) -> Unit) : ScanRadio {
        var running = false
        override fun start() { running = true }
        override fun close() { running = false }
    }
    private var now = 1000L
    private val radios = mutableListOf<Fake>()
    private val replies = mutableListOf<RemoteScan>()
    private val targets = mutableListOf<String>()
    private val forwarded = mutableListOf<ScanSample>()
    private var busy = false
    private fun scanner() = RemoteScanner({ now }, { mac, failure, receive ->
        Fake(mac, failure, receive).also { radios.add(it) }
    }, ScanBudget(), { busy }, { replies.add(it) }, { targets.add(it) }, { value, _ -> forwarded.add(value) })

    @Test fun idleAndDisconnectedListenerDoesNotScanAndIgnoresLateCallbacks() {
        val source = scanner()
        repeat(30) { now += 1000; source.tick() }
        assertTrue(radios.isEmpty())
        source.command(RemoteScan.Start(1))
        val first = radios.single()
        assertTrue(first.running)
        assertNull(first.mac)
        first.emit(ad, now)
        source.tick()
        assertTrue(forwarded.isEmpty())
        source.close()
        assertFalse(first.running)
        val count = replies.size
        first.emit(other, now)
        first.failure("delayed")
        source.command(RemoteScan.Start(2))
        source.tick()
        assertEquals(count, replies.size)
        assertEquals(1, radios.size)
    }

    @Test fun pausedListCanBeSelectedButOnlyNewPhysicalResultsAreForwarded() {
        scanner().use { host ->
            host.command(RemoteScan.Start(1))
            val broad = radios.single()
            broad.emit(ad, now)
            broad.emit(other, now)
            host.command(RemoteScan.Pause(1))
            assertFalse(broad.running)
            assertEquals(2, (replies[1] as RemoteScan.Found).devices.size)
            assertTrue(replies.last() is RemoteScan.Finished)
            host.command(RemoteScan.Choose(1, ad.mac))
            assertEquals(ad.mac, (replies.last() as RemoteScan.Selected).mac)
            assertEquals(ad.mac, radios.last().mac)
            assertTrue(forwarded.isEmpty())
            broad.emit(ad, now)
            radios.last().emit(other, now)
            assertTrue(forwarded.isEmpty())
            radios.last().emit(ad, now)
            assertEquals(ad.mac, forwarded.single().mac)
            val prior = radios.last()
            host.command(RemoteScan.Start(2))
            prior.emit(ad, now + 1000)
            assertFalse(prior.running)
            assertEquals(1, forwarded.size)
            assertEquals(listOf("", ad.mac, ""), targets)
            assertNull(radios.last().mac)
        }
        assertTrue(radios.none { it.running })
    }

    @Test fun automaticSearchDeadlineAndThrottlingAreBounded() {
        scanner().use { host ->
            host.command(RemoteScan.Start(1))
            now += 20_001
            host.tick()
            assertTrue(replies.last() is RemoteScan.Finished)
            assertFalse(radios.last().running)
            repeat(4) { host.command(RemoteScan.Start(2 + it)) }
            assertTrue(host.waitingForSlot)
            val ui = RemoteSession(round = 5, scanning = true).apply(replies.last())
            assertTrue(ui.waiting)
            assertFalse(radios.any { it.running })
            now += 11_000
            host.tick()
            assertTrue(radios.last().running)
            assertEquals(5, replies.last().round)
            assertFalse((replies[replies.size - 2] as RemoteScan.Waiting).waiting)
            assertFalse(ui.apply(replies.last()).waiting)
            assertFalse(host.waitingForSlot)
        }
    }

    @Test fun adapterRecoveryKeepsOnlyChosenMacAndDropsOldCallbacks() {
        scanner().use { host ->
            host.command(RemoteScan.Start(1))
            radios.last().emit(ad, now)
            host.command(RemoteScan.Choose(1, ad.mac))
            val first = radios.last()
            host.bluetooth(false)
            assertFalse(first.running)
            assertTrue((replies.last() as RemoteScan.Problem).detail.contains("蓝牙已关闭"))
            now += 65_000
            host.tick()
            assertEquals(2, radios.size)
            host.bluetooth(true)
            host.bluetooth(true)
            assertEquals(3, radios.size)
            assertTrue(radios.last().running)
            assertEquals(ad.mac, radios.last().mac)
            first.emit(ad, now)
            radios.last().emit(other, now)
            assertTrue(forwarded.isEmpty())
            radios.last().emit(ad, now)
            assertEquals(ad.mac, forwarded.single().mac)
        }
    }

    @Test fun adapterComingBackWhileIdleNeverStartsBroadDiscovery() {
        scanner().use { host ->
            host.bluetooth(false)
            host.command(RemoteScan.Start(1))
            assertTrue(replies.last() is RemoteScan.Problem)
            assertFalse(host.scanning)
            host.bluetooth(true)
            host.tick()
            assertTrue(radios.isEmpty())
            host.command(RemoteScan.Start(2))
            assertTrue(radios.single().running)
            host.bluetooth(false)
            assertFalse(radios.single().running)
            host.bluetooth(true)
            host.tick()
            assertFalse(host.scanning)
            assertEquals(1, radios.size)
        }
    }

    @Test fun selectedScanRecoveryPausesDuringPhysicalConnection() {
        scanner().use { host ->
            host.command(RemoteScan.Start(1))
            radios.last().emit(ad, now)
            host.command(RemoteScan.Choose(1, ad.mac))
            busy = true
            now += 60_000
            host.tick()
            assertEquals(2, radios.size)
            assertTrue(radios.last().running)
            busy = false
            now += 22_000
            host.tick()
            assertFalse(radios.last().running)
            now += 500
            host.tick()
            assertTrue(radios.last().running)
            assertEquals(3, radios.size)
            assertEquals(ad.mac, radios.last().mac)
        }
    }
}

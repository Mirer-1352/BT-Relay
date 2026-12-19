package com.blelay.protocol

import com.blelay.diagnostics.GattStats
import java.io.*
import java.net.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class RelayStreamTest {
    private open class Endpoint : ScanLink.Observer {
        val incoming = LinkedBlockingQueue<GattFrame>()
        val ads = LinkedBlockingQueue<ScanSample>()
        val acks = AtomicInteger()
        override fun status(detail: String) = Unit
        val commands = LinkedBlockingQueue<RemoteScan>()
        override fun control(stream: RelayStream, command: RemoteScan) { commands.offer(command) }
        override fun connected(peer: String?, stream: RelayStream?) = Unit
        override fun received(stream: RelayStream, round: Int, ad: ScanSample) { ads.add(ad) }
        override fun progress() = ScanWire.Progress(true, ads.size.toLong(), 0, 0)
        override fun sent(stream: RelayStream, ad: ScanSample?, status: ScanWire.Progress, rtt: Long) { acks.incrementAndGet() }
        override fun gatt(stream: RelayStream, round: Int, frame: GattFrame) { incoming.add(frame) }
    }
    private fun stream(s: Socket, source: Boolean, observer: Endpoint) =
        RelayStream(source, DataInputStream(s.getInputStream()), DataOutputStream(s.getOutputStream()),
            System::currentTimeMillis, observer) { s.close() }

    @Test fun realSocketCommandsSurviveQuietPeripheralAndConcurrentAdverts() {
        val a = Endpoint()
        val b = Endpoint()
        val server = ServerSocket(0, 2, InetAddress.getLoopbackAddress())
        val phone = Socket(server.inetAddress, server.localPort)
        val pad = server.accept()
        server.close()
        phone.tcpNoDelay = true
        pad.tcpNoDelay = true
        val source = stream(pad, true, a)
        val sink = stream(phone, false, b)
        val workers = listOf(source, sink).map { channel ->
            thread(isDaemon = true) { try { channel.run() } catch (_: IOException) {} }
        }
        try {
            val sample = ScanSample.demo().copy(demo = false, eventType = 17)
            assertTrue(sink.control(RemoteScan.Start(1)))
            assertTrue(a.commands.poll(2, TimeUnit.SECONDS) is RemoteScan.Start)
            assertTrue(source.control(RemoteScan.Selected(1, sample.mac)))
            source.offer(sample)
            assertTrue(b.commands.poll(2, TimeUnit.SECONDS) is RemoteScan.Selected)
            assertEquals(sample.mac, b.ads.poll(2, TimeUnit.SECONDS)?.mac)
            val id = 72
            assertTrue(sink.send(GattFrame(id, GattOp.CONNECT)))
            val request = a.incoming.poll(2, TimeUnit.SECONDS)!!
            assertTrue(source.send(request.result()))
            assertEquals(GattOp.CONNECT, b.incoming.poll(2, TimeUnit.SECONDS)?.op)
            // No additional advertisements. Both directions must remain live.
            repeat(24) { n ->
                assertTrue(sink.send(GattFrame(id, GattOp.WRITE, 2, 1, data = byteArrayOf(n.toByte()))))
                assertTrue(source.send(GattFrame(id, GattOp.NOTIFY, 2, data = byteArrayOf(n.toByte()))))
            }
            repeat(24) { n ->
                val requestFrame = a.incoming.poll(2, TimeUnit.SECONDS)!!
                assertEquals(n, requestFrame.data.single().toInt())
                assertEquals(n, b.incoming.poll(2, TimeUnit.SECONDS)!!.data.single().toInt())
                source.offer(sample)
                assertTrue(source.send(requestFrame.result()))
            }
            repeat(24) { assertEquals(GattOp.WRITE, b.incoming.poll(2, TimeUnit.SECONDS)?.op) }
            assertTrue(a.acks.get() > 0)
            assertEquals(sample.mac, b.ads.poll(2, TimeUnit.SECONDS)?.mac)
        } finally {
            source.close()
            sink.close()
            phone.close()
            pad.close()
            for (worker in workers) { worker.join(1500); assertFalse(worker.isAlive) }
        }
        assertFalse(sink.send(GattFrame(74, GattOp.CONNECT)))
    }

    @Test fun unselectedStreamRejectsGattInBothDirections() {
        val bytes = byteArrayOf(3, 0, 0, 0, 0, 0, 13) + GattFrame(10, GattOp.CONNECT).encode(true)
        val stream = RelayStream(true, DataInputStream(bytes.inputStream()), DataOutputStream(ByteArrayOutputStream()),
            System::currentTimeMillis, Endpoint()) {}
        assertFalse(stream.send(GattFrame(1, GattOp.CLOSE)))
        assertThrows(IllegalArgumentException::class.java) { stream.run() }
    }

    @Test fun noSilentFallbackFromCorruptOrTruncatedFrame() {
        for (bad in listOf(byteArrayOf(10), byteArrayOf(3, -1, -1), byteArrayOf(3, 0, 1), byteArrayOf(3, 0, 50, 0))) {
            val stream = RelayStream(false, DataInputStream(bad.inputStream()), DataOutputStream(ByteArrayOutputStream()),
                System::currentTimeMillis, Endpoint()) {}
            assertTrue(runCatching { stream.run() }.isFailure)
        }
    }
    @Test fun recoveryBacksOffAndNeverInterruptsActiveLink() {
        val recovery = ScanRecovery(0)
        assertFalse(recovery.restart(20000, false))
        assertTrue(recovery.restart(21000, false))
        assertFalse(recovery.restart(65000, false))
        assertTrue(recovery.restart(66000, false))
        assertFalse(recovery.restart(155000, false))
        assertFalse(recovery.restart(200000, true))
        assertFalse(recovery.restart(215000, false))
        recovery.observed(216000)
        assertFalse(recovery.restart(236999, false))
        assertTrue(recovery.restart(237000, false))
    }
    @Test fun countOnlySuccessfulOperationsAndKeepDataOutOfSummary() {
        val rows = listOf(GattFrame(1, GattOp.CONNECT), GattFrame(1, GattOp.READ, 2, status = 3),
            GattFrame(1, GattOp.WRITE, 2, 2), GattFrame(1, GattOp.WRITE_DESC, 3),
            GattFrame(1, GattOp.NOTIFY, 2, data = "private-value".toByteArray()))
        val counts = rows.fold(GattStats(), GattStats::record)
        assertEquals(GattStats(1, 0, 1, 1, 1, 1), counts)
        assertFalse(counts.summary().contains("private-value"))
    }
}

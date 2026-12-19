package com.blelay.protocol

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Exactly one reader and writer per authenticated socket. Every advertisement
 * and GATT frame refers to a selection round. A new search invalidates old
 * callbacks immediately, including already queued writes and notifications. */
internal class RelayStream(
    private val source: Boolean,
    private val input: DataInputStream,
    private val out: DataOutputStream,
    private val clock: () -> Long,
    private val observer: ScanLink.Observer,
    private val abort: () -> Unit
) : Closeable {
    private data class Route(val round: Int, val mac: String = "")
    private data class Sample(val route: Route, val ad: ScanSample?, val time: Long, val seq: Int = 0)
    private sealed interface Job {
        data object Wake : Job
        data object Retire : Job
        data class Ack(val seq: Int, val value: ScanWire.Progress) : Job
        data class Command(val round: Int, val raw: ByteArray, val announce: Boolean) : Job
        data class Gatt(val route: Route, val raw: ByteArray) : Job
    }
    private val queue = ArrayBlockingQueue<Job>(96)
    private val newest = AtomicReference<Sample?>()
    private val pending = AtomicReference<Sample?>()
    @Volatile private var writer: Thread? = null
    private val retired = CountDownLatch(1)
    @Volatile private var retiring = false
    @Volatile private var closed = false
    @Volatile private var failure: Exception? = null
    @Volatile private var route = Route(0)
    val round get() = route.round
    val target get() = route.mac
    val open get() = !closed && !retiring

    @Synchronized private fun advance(command: RemoteScan): Boolean {
        when (command) {
            is RemoteScan.Start -> {
                if (command.round <= round) return false
                route = Route(command.round)
                newest.set(null)
            }
            is RemoteScan.Selected -> {
                if (command.round != round || target.isNotEmpty()) return false
                route = Route(command.round, command.mac)
            }
            else -> if (command.round != round || target.isNotEmpty() &&
                command !is RemoteScan.Problem && command !is RemoteScan.Waiting) return false
        }
        return true
    }

    fun control(message: RemoteScan): Boolean {
        val bytes = message.encode(source)
        if (!open || !advance(message)) return false
        return enqueue(Job.Command(message.round, bytes, message is RemoteScan.Selected))
    }
    fun offer(ad: ScanSample) {
        val active = route
        if (!source || !open || active.mac != ad.mac || ad.demo) return
        if (newest.getAndSet(Sample(active, ad, clock())) == null && pending.get() == null) queue.offer(Job.Wake)
    }
    fun send(frame: GattFrame): Boolean {
        val active = route
        if (!open || active.mac.isEmpty()) return false
        return enqueue(Job.Gatt(active, frame.encode(request = !source)))
    }
    private fun enqueue(job: Job): Boolean {
        if (!open) return false
        if (queue.offer(job)) return true
        // Never silently drop one operation and leave Android waiting for its callback.
        close()
        thread(isDaemon = true, name = "BTRelay-abort") { abort() }
        return false
    }

    fun run() {
        writer = thread(isDaemon = true, name = "BTRelay-TLS") {
            try { writeLoop() }
            catch (error: Exception) { if (!closed) { failure = error; abort() } }
        }
        var seq = 0
        try {
            while (!closed) {
                when (input.readUnsignedByte()) {
                    AD -> {
                        require(!source)
                        val id = input.readInt()
                        val ad = ScanWire.receive(input, ++seq)
                        val active = route
                        if (ad != null && id == active.round) {
                            require(!ad.demo && ad.mac == active.mac) { "广播与选定外设不符" }
                            observer.received(this, id, ad)
                        }
                        check(queue.offer(Job.Ack(seq, observer.progress())))
                    }
                    ACK -> {
                        require(source)
                        val sent = checkNotNull(pending.get())
                        val feedback = ScanWire.progress(input, sent.seq)
                        pending.set(null)
                        if (open && sent.route == route) observer.sent(this, sent.ad, feedback, clock() - sent.time)
                        queue.offer(Job.Wake)
                    }
                    CONTROL -> {
                        val size = input.readUnsignedShort()
                        require(size in 5..RemoteScan.MAX_SIZE)
                        val command = RemoteScan.decode(ByteArray(size).also(input::readFully), fromSource = !source)
                        if (advance(command)) observer.control(this, command)
                    }
                    GATT -> {
                        val id = input.readInt()
                        val size = input.readUnsignedShort()
                        require(size in 13..GattFrame.MAX_SIZE)
                        val frame = GattFrame.decode(ByteArray(size).also(input::readFully), request = source)
                        val active = route
                        if (id == active.round) {
                            require(active.mac.isNotEmpty()) { "请先选择外设" }
                            observer.gatt(this, id, frame)
                        }
                    }
                    RETIRED -> {
                        require(!source)
                        throw Pairing.Rejected("其他模拟端已接管，已断开本次连接")
                    }
                    else -> error("中继消息不兼容")
                }
            }
        } catch (e: Exception) { throw failure ?: e }
        finally { close() }
    }

    private fun writeLoop() {
        var seq = 0
        var announced = 0
        var deadline = clock() + HEARTBEAT
        while (!closed) {
            val delay = if (!source || pending.get() != null) HEARTBEAT else (deadline - clock()).coerceIn(0, HEARTBEAT)
            when (val job = queue.poll(delay, TimeUnit.MILLISECONDS)) {
                null, Job.Wake -> Unit
                Job.Retire -> {
                    try {
                        out.writeByte(RETIRED)
                        out.flush()
                    } finally { retired.countDown() }
                    return
                }
                is Job.Ack -> {
                    out.writeByte(ACK)
                    ScanWire.acknowledge(out, job.seq, job.value)
                }
                is Job.Command -> if (job.round == round) {
                    out.writeByte(CONTROL)
                    out.writeShort(job.raw.size)
                    out.write(job.raw)
                    out.flush()
                    if (job.announce) announced = job.round
                }
                is Job.Gatt -> if (job.route == route) {
                    out.writeByte(GATT)
                    out.writeInt(job.route.round)
                    out.writeShort(job.raw.size)
                    out.write(job.raw)
                    out.flush()
                }
            }
            if (source && pending.get() == null && open) {
                val active = route
                // Do not let a waking writer publish a frame ahead of the selection acknowledgement.
                val item = if (announced == active.round) newest.getAndSet(null) else null
                val now = clock()
                val ad = item?.takeIf { it.route == active && now - it.time in 0..1500 }?.ad
                if (ad != null || now >= deadline) {
                    pending.set(Sample(active, ad, now, ++seq))
                    out.writeByte(AD)
                    out.writeInt(active.round)
                    ScanWire.transfer(out, seq, ad)
                    deadline = now + HEARTBEAT
                }
            }
        }
    }
    /** Best effort terminal frame. A stalled peer must not block a handoff. */
    fun retire() {
        if (!source || !open) return
        retiring = true
        queue.clear()
        if (queue.offer(Job.Retire)) retired.await(400, TimeUnit.MILLISECONDS)
        close()
    }
    override fun close() {
        retired.countDown()
        closed = true
        writer?.interrupt()
        queue.clear()
        newest.set(null)
    }
    companion object {
        private const val AD = 1
        private const val ACK = 2
        private const val GATT = 3
        private const val CONTROL = 4
        private const val RETIRED = 5
        private const val HEARTBEAT = 2400L
    }
}

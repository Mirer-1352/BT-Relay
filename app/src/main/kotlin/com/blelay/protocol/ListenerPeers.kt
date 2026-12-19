package com.blelay.protocol

import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** At most one authenticated relay and one bounded pairing attempt. A bad code,
 * a cancelled prompt and a late callback from an old socket cannot change the
 * current relay. Only the incoming simulator ever sees a confirmation prompt. */
internal class ListenerPeers(private val observer: ScanLink.Observer) : AutoCloseable {
    private class Owner(val socket: Socket, val stream: RelayStream, val keyId: String)
    @Volatile private var active: Owner? = null
    @Volatile private var pending: Socket? = null
    @Volatile private var closed = false
    // The current simulator may roam between Wi-Fi and Tailscale while a
    // half-open socket still exists. Never identify a returning device by IP.
    fun needsTakeover(keyId: String) = active?.let { it.stream.open && it.keyId != keyId } == true

    @Synchronized fun claim(socket: Socket): Boolean {
        if (closed || pending != null) return false
        pending = socket
        if (closed) return false
        if (active == null) observer.awake(true)
        return true
    }

    @Synchronized fun admit(socket: Socket, peer: String, keyId: String, stream: RelayStream, replace: Boolean): Boolean {
        if (closed || pending !== socket || needsTakeover(keyId) && !replace) return false
        val previous = active
        // Host callbacks are serialized here. The next connected() disposes
        // of the previous scan and GATT client before creating the new session.
        previous?.stream?.retire()
        runCatching { previous?.socket?.close() }
        if (closed) return false
        active = Owner(socket, stream, keyId)
        pending = null
        if (closed) return false
        observer.connected(peer, stream)
        return true
    }

    @Synchronized fun finish(socket: Socket) {
        if (closed) return
        if (pending === socket) pending = null
        else if (active?.socket === socket) {
            active = null
            observer.connected(null, null)
            observer.status("模拟端已断开，继续监听")
        } else return
        if (active == null && pending == null) observer.awake(false)
    }

    override fun close() {
        closed = true
        runCatching { pending?.close() }
        runCatching { active?.socket?.close() }
    }
}

/** A UI response can resolve only its own offer, once. */
internal class Takeover {
    private companion object { val serial = AtomicInteger() }
    private val result = ArrayBlockingQueue<Boolean>(1)
    val id = serial.incrementAndGet()
    @Synchronized fun decide(token: Int, accept: Boolean) {
        if (token == id && !answered) {
            answered = true
            result.offer(accept)
        }
    }
    private var answered = false
    fun await(seconds: Long = 35) = result.poll(seconds, TimeUnit.SECONDS)
}

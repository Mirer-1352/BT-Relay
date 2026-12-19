package com.blelay.protocol

import java.io.*
import java.net.*
import java.security.cert.CertificateException
import java.util.Timer
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.concurrent.schedule
import kotlin.concurrent.thread

/** Each listener accepts a succession of independent, code-authenticated peers.
 * A simulator pins the TLS identity in memory across its automatic reconnects. */
internal class ScanLink(
    private val source: Boolean, private val address: String, private val port: Int,
    code: CharArray, private val observer: Observer, private val clock: () -> Long
) : Closeable {
    interface Observer {
        fun status(detail: String)
        fun failed(detail: String) = status(detail)
        fun awake(active: Boolean) = Unit
        fun takeover(id: Int) = Unit
        fun connected(peer: String?, stream: RelayStream?)
        fun control(stream: RelayStream, command: RemoteScan)
        fun gatt(stream: RelayStream, round: Int, frame: GattFrame)
        fun received(stream: RelayStream, round: Int, ad: ScanSample)
        fun progress(): ScanWire.Progress
        fun sent(stream: RelayStream, ad: ScanSample?, status: ScanWire.Progress, rtt: Long)
    }
    private val secret = code.copyOf()
    private val limiter = PairingLimiter()
    private val peers = ListenerPeers(observer)
    @Volatile private var offer: Takeover? = null
    private var listenerPin: String? = null
    @Volatile private var closing = false
    @Volatile private var current: Socket? = null
    @Volatile private var server: ServerSocket? = null
    private val stopped = java.util.concurrent.CountDownLatch(1)

    fun run() {
        val identity = PeerIdentity.load()
        if (source) {
            ServerSocket().use { listener ->
                server = listener
                if (closing) return
                listener.reuseAddress = true
                listener.bind(InetSocketAddress(port), 2)
                observer.status("正在监听，等待模拟端")
                while (!closing) {
                    val client = try { listener.accept() } catch (e: IOException) {
                        if (closing) return else throw e
                    }
                    if (ScanWire.localIPv4(client.inetAddress.hostAddress.orEmpty())) accept(identity, client)
                    else client.close()
                }
            }
        } else {
            require(ScanWire.localIPv4(address))
            while (!closing) {
                observer.status("正在连接 $address")
                exchange(identity, Socket())
                if (!closing) stopped.await(3, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
    }

    internal fun accept(identity: PeerIdentity, raw: Socket): Thread? {
        require(source)
        if (closing || !peers.claim(raw)) {
            runCatching { raw.close() }
            return null
        }
        return thread(isDaemon = true, name = "BTRelay-peer") { exchange(identity, raw) }
    }

    fun decide(id: Int, approve: Boolean) { offer?.decide(id, approve) }
    private fun requestTakeover(out: DataOutputStream) {
        val dialog = Takeover()
        offer = dialog
        val answer = try {
            if (closing) return
            observer.takeover(dialog.id)
            dialog.await()
        } finally {
            offer = null
            observer.takeover(0)
        }
        if (answer != true) {
            runCatching { out.writeByte(0); out.flush() }
            throw Pairing.Rejected(if (answer == null) "接管已超时，原连接未受影响" else "已取消接管，原连接未受影响")
        }
        out.writeByte(1)
        out.flush()
    }

    internal fun exchange(identity: PeerIdentity, raw: Socket) {
        if (!source) current = raw
        // Per-read timeouts alone do not bound a peer trickling handshake bytes.
        val deadline = if (source) Timer("BTRelay-pair", true).apply {
            schedule(30_000L) { runCatching { raw.close() } }
        } else null
        var attempting = false
        var established = false
        try {
            if (closing) return
            if (!source) raw.connect(InetSocketAddress(address, port), 5000)
            raw.tcpNoDelay = true
            val peer = raw.inetAddress.hostAddress.orEmpty()
            if (!source) observer.status("正在验证监听端与配对码")
            identity.wrap(raw, source, listenerPin).use { secure ->
                val key = secure.session.peerCertificates.first().publicKey
                val other = ScanWire.fingerprint(key.encoded)
                if (other == identity.id || listenerPin != null && other != listenerPin)
                    throw Pairing.Rejected("监听端身份已变化，请核实后重新连接")
                val input = DataInputStream(BufferedInputStream(secure.inputStream))
                val out = DataOutputStream(BufferedOutputStream(secure.outputStream))
                val wait = if (source) limiter.waitSeconds(clock()) else 0
                out.writeInt(ScanWire.MAGIC)
                out.writeBoolean(source)
                out.writeByte(wait)
                out.flush()
                if (input.readInt() != ScanWire.MAGIC || input.readUnsignedByte() != (if (source) 0 else 1))
                    throw Pairing.Rejected("协议或角色不匹配，请更新两端并分别选择监听端和模拟端")
                val delay = input.readUnsignedByte()
                if (wait > 0 || delay > 0)
                    throw Pairing.Rejected("尝试过于频繁，请在 ${maxOf(wait, delay)} 秒后重试")
                if (closing) return
                attempting = true
                val localSecret = secret.copyOf()
                try {
                    Pairing.verify(source, if (source) identity.id else other, if (source) other else identity.id,
                        localSecret, input, out)
                } finally { localSecret.fill('\u0000') }
                attempting = false
                // Do not make the stream available until both endpoints completed round three.
                out.writeByte(1)
                out.flush()
                if (input.readUnsignedByte() != 1) throw Pairing.Rejected("对端未通过配对校验")
                if (closing) return
                deadline?.cancel()
                val occupied = if (source) {
                    val busy = peers.needsTakeover(other)
                    out.writeByte(if (busy) 2 else 1)
                    out.flush()
                    if (busy) {
                        secure.soTimeout = 45_000
                        if (input.readUnsignedByte() != 1) return
                    }
                    busy
                } else {
                    listenerPin = other
                    when (input.readUnsignedByte()) {
                        1 -> Unit
                        2 -> requestTakeover(out)
                        else -> throw Pairing.Rejected("监听端应答异常")
                    }
                    false
                }
                if (closing) return
                secure.soTimeout = 12_000
                RelayStream(source, input, out, clock, observer) { runCatching { raw.close() } }.use { stream ->
                    if (source) {
                        if (!peers.admit(raw, peer, other, stream, occupied)) return
                        out.writeByte(1)
                        out.flush()
                    } else {
                        if (input.readUnsignedByte() != 1) throw Pairing.Rejected("连接未就绪，请重试")
                        observer.connected(peer, stream)
                    }
                    established = true
                    stream.run()
                }
            }
        } catch (e: Exception) {
            if (!closing) {
                if (attempting && source) limiter.failed(clock())
                val badIdentity = e is SSLPeerUnverifiedException ||
                    generateSequence<Throwable>(e) { it.cause }.take(12).any { it is CertificateException }
                val reason = when (e) {
                    is Pairing.Rejected -> e.message.orEmpty()
                    is SocketTimeoutException -> if (source || established) "连接超时"
                        else "监听端未响应，请检查网络或是否已有模拟端占用"
                    is SSLException -> if (established) "网络连接已中断" else if (badIdentity && listenerPin != null)
                        "重连时身份验证失败，请核实监听端" else "加密握手失败，请检查两端版本和系统时间"
                    is EOFException -> "对端已断开"
                    is ConnectException -> "无法连接，请检查监听端地址和运行状态"
                    else -> "连接中断 · ${e.javaClass.simpleName}"
                }
                if (!source && (e is Pairing.Rejected || !established && badIdentity)) {
                    closing = true
                    observer.failed(reason)
                } else if (!source) observer.status("$reason，3 秒后重试")
            }
        } finally {
            deadline?.cancel()
            if (source) peers.finish(raw)
            else {
                observer.connected(null, null)
                current = null
            }
            runCatching { raw.close() }
        }
    }
    override fun close() {
        closing = true
        stopped.countDown()
        offer?.let { it.decide(it.id, false) }
        peers.close()
        secret.fill('\u0000')
        runCatching { server?.close() }
        runCatching { current?.close() }
    }
}

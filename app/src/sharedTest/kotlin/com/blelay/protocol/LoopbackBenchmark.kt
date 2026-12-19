package com.blelay.protocol

import java.io.*
import java.net.*
import java.util.concurrent.*
import javax.net.ssl.SSLSocket

/** Shared between the PC unit tests and the on-device test APK. Never linked into BT Relay. */
internal class LoopbackBenchmark(private val a: PeerIdentity, private val b: PeerIdentity) {
    private val ad = ScanSample.demo().copy(raw = ByteArray(30) { it.toByte() })
    private val loop = InetAddress.getLoopbackAddress()
    fun exchange(
        pinA: String? = b.id, pinB: String? = a.id, client: PeerIdentity = b,
        encrypted: Boolean = true, repeats: Int = 1, warmup: Int = 0
    ): LongArray {
        val worker = Executors.newSingleThreadExecutor()
        try {
            return ServerSocket(0, 1, loop).use { server ->
                server.soTimeout = 10_000
                val results = worker.submit(Callable {
                    server.accept().use { raw ->
                        raw.tcpNoDelay = true
                        raw.soTimeout = 10_000
                        val peer = if (encrypted) a.wrap(raw, true, pinA) else raw
                        peer.use {
                            if (encrypted) check((peer as SSLSocket).session.protocol == "TLSv1.3")
                            val input = DataInputStream(peer.getInputStream().buffered())
                            val output = DataOutputStream(peer.getOutputStream().buffered())
                            val elapsed = LongArray(repeats)
                            for (n in 1..(repeats + warmup)) {
                                val start = System.nanoTime()
                                ScanWire.transfer(output, n, ad)
                                val result = ScanWire.progress(input, n)
                                val end = System.nanoTime()
                                check(n.toLong() == result.accepted)
                                if (n > warmup) elapsed[n - warmup - 1] = end - start
                            }
                            elapsed
                        }
                    }
                })
                Socket(loop, server.localPort).use { raw ->
                    raw.tcpNoDelay = true
                    raw.soTimeout = 10_000
                    val peer = if (encrypted) client.wrap(raw, false, pinB) else raw
                    peer.use {
                        if (encrypted) check((peer as SSLSocket).session.protocol == "TLSv1.3")
                        val input = DataInputStream(peer.getInputStream().buffered())
                        val output = DataOutputStream(peer.getOutputStream().buffered())
                        for (n in 1..(repeats+warmup)) {
                            val observed = requireNotNull(ScanWire.receive(input, n))
                            check(ad.mac == observed.mac && ad.raw.contentEquals(observed.raw))
                            ScanWire.acknowledge(output, n, ScanWire.Progress(true, n.toLong(), 0, 0))
                        }
                    }
                }
                results.get(15, TimeUnit.SECONDS)
            }
        } finally { worker.shutdownNow() }
    }

    /** Test-only, synthetic data, loopback only. No plaintext option in the Android application. */
    fun measure(): String {
        val plain = mutableListOf<Long>()
        val tls = mutableListOf<Long>()
        for (secure in listOf(false, true, true, false, true, false, false, true)) {
            val sample = exchange(encrypted = secure, warmup = 250, repeats = 500)
            (if (secure) tls else plain).addAll(sample.toList())
        }
        val report = mutableListOf<String>()
        for ((name, samples) in mapOf("plain" to plain, "tls13" to tls)) {
            samples.sort()
            check(samples.size == 2000)
            report.add("Loopback $name N=${samples.size} median_ns=${(samples[999]+samples[1000])/2} p95_ns=${samples[1899]}")
        }
        return report.joinToString("\n")
    }
}

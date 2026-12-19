package com.blelay.protocol

import com.blelay.Fixtures
import org.junit.Assert.*
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.*

/** Two disposable JVM identities exercise the actual BT Relay TLS and frame implementations. */
class PeerIdentityTest {
    companion object {
        @ClassRule @JvmField val tmp = TemporaryFolder()
        private val a by lazy { createIdentity("tablet") }
        private val b by lazy { createIdentity("phone") }
        private val c by lazy { createIdentity("second") }

        private fun createIdentity(name: String): PeerIdentity {
            val path = File(tmp.root, "$name.p12")
            val password = UUID.randomUUID().toString()
            val exe = if (File.separatorChar == '\\') "keytool.exe" else "keytool"
            val process = ProcessBuilder(File(System.getProperty("java.home"), "bin/$exe").path,
                "-genkeypair", "-alias", name, "-keyalg", "EC", "-groupname", "secp256r1",
                "-validity", "2", "-storetype", "PKCS12", "-keystore", path.path,
                "-storepass:env", "BTRELAY_TEST_PASS", "-dname", "CN=$name", "-noprompt")
                .apply {
                    environment()["BTRELAY_TEST_PASS"] = password
                    redirectErrorStream(true)
                }.start()
            check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) {
                process.inputStream.bufferedReader().readText()
            }
            val ks = KeyStore.getInstance("PKCS12")
            path.inputStream().use { ks.load(it, password.toCharArray()) }
            return PeerIdentity(ks.getKey(name, password.toCharArray()) as PrivateKey,
                ks.getCertificate(name) as X509Certificate)
        }
    }

    private val benchmark by lazy { LoopbackBenchmark(a, b) }

    @Test fun mutualTlsWithBothStoredPublicKeys() { assertTrue(benchmark.exchange().single() > 0) }

    @Test fun clientRejectsChangedServer() {
        assertThrows(IOException::class.java) { benchmark.exchange(pinB = "0".repeat(64)) }
    }
    @Test fun serverRejectsChangedClient() {
        assertThrows(IOException::class.java) { benchmark.exchange(pinA = "0".repeat(64)) }
    }
    @Test fun rejectAccidentalSelfConnectionBeforePairing() {
        assertThrows(IOException::class.java) { benchmark.exchange(null, null, a) }
    }


    private class Side : ScanLink.Observer {
        val connected = LinkedBlockingQueue<RelayStream>()
        val requests = LinkedBlockingQueue<RemoteScan>()
        val failures = LinkedBlockingQueue<String>()
        val messages = LinkedBlockingQueue<String>()
        val power = LinkedBlockingQueue<Boolean>()
        val offers = LinkedBlockingQueue<Int>()
        override fun awake(active: Boolean) { power.offer(active) }
        override fun takeover(id: Int) {
            if (id != 0) offers.offer(id)
        }
        val ads = LinkedBlockingQueue<ScanSample>()
        val frames = LinkedBlockingQueue<GattFrame>()
        override fun status(detail: String) { messages.offer(detail) }
        override fun failed(detail: String) { failures.offer(detail) }
        override fun connected(peer: String?, stream: RelayStream?) {
            if (stream != null) connected.offer(stream)
        }
        override fun control(stream: RelayStream, command: RemoteScan) { requests.offer(command) }
        override fun gatt(stream: RelayStream, round: Int, frame: GattFrame) { frames.offer(frame) }
        override fun received(stream: RelayStream, round: Int, ad: ScanSample) { ads.offer(ad) }
        override fun sent(stream: RelayStream, ad: ScanSample?, status: ScanWire.Progress, rtt: Long) = Unit
        override fun progress() = ScanWire.Progress(true, 0, 0, 0)
        fun next() = checkNotNull(requests.poll(3, TimeUnit.SECONDS))
    }

    private val good = "Remote!657682"
    /** Real TLS sockets on the computer. Exercise the same listener with
     * different client identities, closing one socket between sessions. */
    private fun withListener(body: (ServerSocket, ScanLink, Side) -> Unit) {
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 8500
            val screen = Side()
            ScanLink(true, "", listener.localPort, good.toCharArray(), screen, System::currentTimeMillis).use {
                body(listener, it, screen)
            }
        }
    }
    private fun connect(listener: ServerSocket, service: ScanLink, left: Side,
                        identity: PeerIdentity = b, code: String = good, expect: Boolean = true,
                        verify: (Side, RelayStream, RelayStream) -> Unit = { _,_,_ -> }) {
        val workers = Executors.newFixedThreadPool(2)
        val tablet = a
        val right = Side()
        val socket = Socket()
        val client = ScanLink(false, "127.0.0.1", listener.localPort, code.toCharArray(), right, System::currentTimeMillis)
        try {
            val serve = workers.submit { checkNotNull(service.accept(tablet, listener.accept())).join() }
            val run = workers.submit { client.exchange(identity, socket) }
            try {
                if (expect) {
                    val serverStream = left.connected.poll(12, TimeUnit.SECONDS)
                    val clientStream = right.connected.poll(2, TimeUnit.SECONDS)
                    assertNotNull("${left.messages} ${right.messages} ${right.failures}", serverStream)
                    assertNotNull(clientStream)
                    verify(right, serverStream!!, clientStream!!)
                } else {
                    run.get(12, TimeUnit.SECONDS)
                    val detail = right.failures.poll(1, TimeUnit.SECONDS)
                    assertTrue("wrong code error $detail / ${right.messages}", detail?.contains("配对码") == true)
                    assertTrue(left.connected.isEmpty() && right.connected.isEmpty())
                    assertTrue(left.ads.isEmpty() && right.ads.isEmpty() && left.requests.isEmpty())
                }
                assertFalse((left.messages + right.messages + right.failures).any { good in it || code in it })
            } finally { client.close() }
            serve.get(8, TimeUnit.SECONDS)
            run.get(8, TimeUnit.SECONDS)
        } finally {
            client.close()
            workers.shutdownNow()
            workers.awaitTermination(10, TimeUnit.SECONDS)
        }
    }

    @Test fun wrongCodeCannotOpenStreamAndValidRemoteCanRetry() = withListener { listener, source, left ->
        connect(listener, source, left, code = "WrongCode887", expect = false)
        connect(listener, source, left)
    }

    @Test fun sameCodeAdmitsSecondSimulatorWithoutListenerConfirmation() = withListener { listener, source, left ->
        connect(listener, source, left, b)
        connect(listener, source, left, c)
    }

    @Test fun authenticatedRemoteScanSelectWriteNotifyAndSwitch() = withListener { listener, source, left ->
        connect(listener, source, left) { right, server, phone ->
            val sample = ScanSample.demo().copy(demo = false, eventType = 17)
            val other = sample.copy(mac = Fixtures.mac(7))
            val request = GattFrame(51, GattOp.WRITE, 2, 1, data = byteArrayOf(5))
            server.offer(sample)
            assertFalse(phone.send(request))
            assertTrue(phone.control(RemoteScan.Start(1)))
            assertTrue(left.next() is RemoteScan.Start)
            assertTrue(server.control(RemoteScan.Started(1)))
            assertTrue(server.control(RemoteScan.Found(1, listOf(RemoteDevice.from(sample), RemoteDevice.from(other)))))
            assertTrue(right.next() is RemoteScan.Started)
            assertEquals(2, (right.next() as RemoteScan.Found).devices.size)
            assertTrue(right.ads.isEmpty())
            assertTrue(phone.control(RemoteScan.Choose(1, sample.mac)))
            assertEquals(sample.mac, (left.next() as RemoteScan.Choose).mac)
            assertTrue(server.control(RemoteScan.Selected(1, sample.mac)))
            server.offer(other)
            server.offer(sample)
            assertEquals(sample.mac, (right.next() as RemoteScan.Selected).mac)
            assertEquals(sample.mac, right.ads.poll(2, TimeUnit.SECONDS)?.mac)
            assertTrue(phone.send(request))
            assertArrayEquals(request.data, left.frames.poll(2, TimeUnit.SECONDS)!!.data)
            assertTrue(server.send(GattFrame(51, GattOp.NOTIFY, 2, data = byteArrayOf(99))))
            assertEquals(99, right.frames.poll(2, TimeUnit.SECONDS)!!.data.single().toInt())
            assertTrue(phone.control(RemoteScan.Start(2)))
            assertFalse(phone.send(request))
            assertEquals(2, (left.next() as RemoteScan.Start).round)
            assertFalse(server.control(RemoteScan.Selected(1, sample.mac)))
            assertFalse(phone.control(RemoteScan.Choose(1, sample.mac)))
            assertTrue(server.control(RemoteScan.Selected(2, other.mac)))
            server.offer(sample)
            server.offer(other)
            assertEquals(other.mac, (right.next() as RemoteScan.Selected).mac)
            assertEquals(other.mac, right.ads.poll(2, TimeUnit.SECONDS)?.mac)
            assertTrue(right.ads.isEmpty() && left.frames.isEmpty())
        }
    }

    @Test fun incomingSimulatorHasToAuthenticateAndExplicitlyReplaceTheOwner() = withListener { socket, source, host ->
        connect(socket, source, host, b) { first, oldHost, oldPhone ->
            assertEquals(true, host.power.poll())
            connect(socket, source, host, c, code = "NotTheCode1234", expect = false)
            assertTrue(host.power.isEmpty())
            val workers = Executors.newCachedThreadPool()
            try {
                fun attempt(accept: Boolean) {
                    val second = Side()
                    ScanLink(false, "127.0.0.1", socket.localPort, good.toCharArray(), second,
                        System::currentTimeMillis).use { client ->
                        val run = workers.submit { client.exchange(c, Socket()) }
                        val worker = checkNotNull(source.accept(a, socket.accept()))
                        val token = checkNotNull(second.offers.poll(5, TimeUnit.SECONDS))
                        client.decide(token + 1, true) // late UI response, incorrect dialog
                        assertTrue(second.connected.isEmpty())
                        assertTrue(oldHost.open && oldPhone.open)
                        assertTrue(host.power.isEmpty())
                        val id = if (accept) 2 else 1
                        assertTrue(oldPhone.control(RemoteScan.Start(id)))
                        assertEquals(id, (host.next() as RemoteScan.Start).round)
                        client.decide(token, accept)
                        client.decide(token, !accept)
                        if (!accept) {
                            run.get(5, TimeUnit.SECONDS)
                            assertTrue(second.failures.poll(1, TimeUnit.SECONDS)?.contains("取消") == true)
                            assertTrue(oldHost.open && oldPhone.open)
                            assertTrue(host.connected.isEmpty() && second.connected.isEmpty())
                        } else {
                            val newHost = checkNotNull(host.connected.poll(5, TimeUnit.SECONDS))
                            val newPhone = checkNotNull(second.connected.poll(5, TimeUnit.SECONDS))
                            assertTrue(first.failures.poll(5, TimeUnit.SECONDS)?.contains("接管") == true)
                            assertFalse(oldHost.open || oldPhone.open)
                            assertFalse(oldPhone.control(RemoteScan.Start(3)))
                            assertEquals("", newHost.target)
                            assertTrue(newPhone.control(RemoteScan.Start(1)))
                            assertEquals(1, (host.next() as RemoteScan.Start).round)
                            assertTrue(host.power.isEmpty())
                            client.close()
                            run.get(5, TimeUnit.SECONDS)
                        }
                        worker.join(5000)
                        assertFalse(worker.isAlive)
                    }
                }
                attempt(false)
                attempt(true)
            } finally { workers.shutdownNow() }
        }
        assertEquals(listOf(false), host.power.toList())
        assertTrue(host.offers.isEmpty())
        connect(socket, source, host, b)
    }

    @Test fun returningIdentityReauthenticatesAndReplacesItsHalfOpenSocket() = withListener { socket, source, host ->
        connect(socket, source, host, b) { first, stale, old ->
            assertEquals(true, host.power.poll())
            connect(socket, source, host, b, code = "DifferentCode456", expect = false)
            assertTrue(stale.open && old.open)
            connect(socket, source, host, b) { next, current, resumed ->
                assertTrue(first.failures.poll(5, TimeUnit.SECONDS)?.contains("接管") == true)
                assertFalse(stale.open || old.open)
                assertTrue(current.open && resumed.open)
                assertTrue(next.offers.isEmpty() && host.power.isEmpty())
                assertTrue(resumed.control(RemoteScan.Start(1)))
                assertEquals(1, (host.next() as RemoteScan.Start).round)
            }
        }
        assertEquals(listOf(false), host.power.toList())
    }

    @Test fun offerExpiresWithoutAcceptanceAndRejectsStaleOrDuplicateButtons() {
        val first = Takeover()
        assertNull(first.await(0))
        val next = Takeover()
        next.decide(first.id, true)
        next.decide(next.id, false)
        next.decide(next.id, true)
        assertEquals(false, next.await(0))
        assertNull(next.await(0))
    }

    @Test fun measureWarmLoopback() { println(benchmark.measure()) }
}

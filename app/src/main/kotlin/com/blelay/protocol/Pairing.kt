package com.blelay.protocol

import org.bouncycastle.crypto.CryptoException
import org.bouncycastle.crypto.agreement.jpake.*
import java.io.*
import java.math.BigInteger
import java.security.SecureRandom

/** The code is never serialized to an Intent, diagnostic entry or network frame. */
internal object Pairing {
    const val MIN = 8
    const val MAX = 32
    fun valid(value: CharSequence) = value.length in MIN..MAX && value.all(::accepted)
    fun accepted(c: Char) = c in '!'..'~'
    fun random(): String {
        val random = SecureRandom()
        return buildString { repeat(10) { append(random.nextInt(10)) } }
    }

    /** Round 3 is mandatory. Deriving the two participant IDs locally from both
     * authenticated TLS public keys binds this exchange to this pair of identities.
     * An intermediary terminating TLS cannot forward the password proof. */
    fun verify(source: Boolean, listenerId: String, simulatorId: String, secret: CharArray,
               input: DataInputStream, out: DataOutputStream) {
        require(listenerId.length == 64 && simulatorId.length == 64 && listenerId != simulatorId)
        require(secret.size in MIN..MAX && secret.all(::accepted))
        // Fixed protocol domain shared by v6 peers. Independent of the launcher label.
        val binding = "BlueSim/6/$listenerId/$simulatorId/"
        val peer = binding + if (source) "simulator" else "listener"
        val local = binding + if (source) "listener" else "simulator"
        val participant = JPAKEParticipant(local, secret, JPAKEPrimeOrderGroups.NIST_3072)
        fun write(vararg numbers: BigInteger) {
            for (n in numbers) {
                val bytes = n.toByteArray()
                require(bytes.size in 1..385)
                out.writeShort(bytes.size)
                out.write(bytes)
            }
            out.flush()
        }
        fun number(max: Int = 385, signed: Boolean = false): BigInteger {
            val size = input.readUnsignedShort()
            require(size in 1..max)
            val bytes = ByteArray(size).also(input::readFully)
            val n = BigInteger(bytes)
            require((signed || n.signum() >= 0) && n.toByteArray().contentEquals(bytes))
            return n
        }
        fun proof() = arrayOf(number(), number(33))
        try {
            val r1 = participant.createRound1PayloadToSend()
            write(r1.gx1, r1.gx2, *r1.knowledgeProofForX1, *r1.knowledgeProofForX2)
            participant.validateRound1PayloadReceived(JPAKERound1Payload(peer, number(), number(), proof(), proof()))
            val r2 = participant.createRound2PayloadToSend()
            write(r2.a, *r2.knowledgeProofForX2s)
            participant.validateRound2PayloadReceived(JPAKERound2Payload(peer, number(), proof()))
            val material = participant.calculateKeyingMaterial()
            val r3 = participant.createRound3PayloadToSend(material)
            write(r3.macTag)
            participant.validateRound3PayloadReceived(JPAKERound3Payload(peer, number(33, true)), material)
        } catch (_: CryptoException) {
            throw Rejected("配对码不正确或身份核验失败，请检查后重试")
        } catch (_: IllegalArgumentException) {
            throw Rejected("配对信息无效，请检查两端版本")
        }
    }

    class Rejected(message: String) : IOException(message)
}

/** Bounded per-listener rate limit. Counts failed proofs, not successful reconnects. */
internal class PairingLimiter {
    private val failures = ArrayDeque<Long>()
    @Synchronized fun waitSeconds(now: Long): Int {
        while (failures.isNotEmpty() && now - failures.first() >= 60_000L) failures.removeFirst()
        return if (failures.size < 5) 0 else ((60_000L - (now - failures.first()) + 999) / 1000).toInt().coerceIn(1,60)
    }
    @Synchronized fun failed(now: Long) {
        if (waitSeconds(now) == 0) failures.addLast(now)
    }
}

package com.blelay.listener

import android.content.Context
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.util.writeBytes
import com.blelay.protocol.Pairing
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Transfers the user-entered value only inside this process. Intents only
 * contain an expiring, one-use handle. */
internal object StartSecret {
    private var pending: CharArray? = null
    private var at = 0L
    private var token = ""
    @Synchronized fun issue(code: String): String {
        require(Pairing.valid(code))
        clear()
        pending = code.toCharArray()
        at = SystemClock.elapsedRealtime()
        token = UUID.randomUUID().toString()
        return token
    }
    @Synchronized fun take(key: String?): CharArray? {
        if (key != token) return null
        val result = pending?.takeIf { SystemClock.elapsedRealtime() - at in 0..60_000 }?.copyOf()
        clear()
        return result
    }
    @Synchronized fun clear() {
        pending?.fill('\u0000')
        pending = null
        token = ""
    }
}

private object AndroidListenerKey {
    private val alias = "BlueSim-ActiveListener-1"

    fun load(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }
}

/** Only a system START_STICKY recreation may read this lease. It is never
 * consulted on normal application launch and there is no boot receiver. */
internal class ListenerLease(context: Context, private val key: (Boolean) -> SecretKey = AndroidListenerKey::load) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "active-listener-v1.bin"))
    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")
    fun seal(code: CharArray, port: Int): ByteArray {
        val content = ByteArray(code.size) { code[it].code.toByte() }
        try {
            val c = cipher()
            c.init(Cipher.ENCRYPT_MODE, key(true))
            c.updateAAD("BlueSim/listener/$port".toByteArray())
            check(c.iv.size == 12)
            return c.iv + c.doFinal(content)
        } finally { content.fill(0) }
    }
    fun save(blob: ByteArray) = file.writeBytes(blob)
    fun restore(port: Int): CharArray {
        val bytes = file.readFully()
        require(bytes.size in (28 + Pairing.MIN)..(28 + Pairing.MAX))
        val c = cipher()
        c.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        c.updateAAD("BlueSim/listener/$port".toByteArray())
        val plain = c.doFinal(bytes, 12, bytes.size - 12)
        try {
            require(plain.all { Pairing.accepted(it.toInt().toChar()) })
            return CharArray(plain.size) { plain[it].toInt().toChar() }
        } finally { plain.fill(0) }
    }
    fun clear() = file.delete()
}

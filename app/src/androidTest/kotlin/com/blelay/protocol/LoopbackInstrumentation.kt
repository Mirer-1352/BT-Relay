package com.blelay.protocol

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.security.auth.x500.X500Principal

/** Separate instrumentation APK. Generates two test identities and never opens a LAN listener. */
class LoopbackInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val aliases = List(2) { "BTRelay-test-" + UUID.randomUUID() }
        val report = runCatching {
            val identities = aliases.map { alias ->
                check(!store.containsAlias(alias))
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                    initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setCertificateSubject(X500Principal("CN=BT Relay test"))
                        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                        .build())
                    generateKeyPair()
                }
                PeerIdentity(store.getKey(alias, null) as PrivateKey, store.getCertificate(alias) as X509Certificate)
            }
            LoopbackBenchmark(identities[0], identities[1]).measure()
        }
        aliases.forEach { alias -> if (store.containsAlias(alias)) store.deleteEntry(alias) }
        finish(if (report.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString(REPORT_KEY_STREAMRESULT, "\n" + report.getOrElse { it.stackTraceToString() } + "\n")
        })
    }
}

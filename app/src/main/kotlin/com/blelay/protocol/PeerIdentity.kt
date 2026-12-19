package com.blelay.protocol

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Socket
import java.security.*
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.*
import javax.security.auth.x500.X500Principal

/** A self-signed app identity. The simulator pins the listener's key in memory. */
internal class PeerIdentity(private val key: PrivateKey, private val certificate: X509Certificate) {
    val id = ScanWire.fingerprint(certificate.publicKey.encoded)

    companion object {
        private const val ALIAS = "BlueSim-TLS-3.1"
        fun load(): PeerIdentity {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!ks.containsAlias(ALIAS)) {
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                    initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setCertificateSubject(X500Principal("CN=BT Relay"))
                        // Conscrypt hashes the TLS transcript before asking the
                        // Keystore provider to sign it via NONEwithECDSA.
                        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                        .build())
                    generateKeyPair()
                }
            }
            return PeerIdentity(ks.getKey(ALIAS, null) as PrivateKey, ks.getCertificate(ALIAS) as X509Certificate)
        }
    }

    private val keys = object : X509ExtendedKeyManager() {
        override fun getCertificateChain(alias: String) = arrayOf(certificate)
        override fun getPrivateKey(alias: String) = key
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
            ALIAS.takeIf { types == null || "EC" in types }
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS.takeIf { type == "EC" }
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS).takeIf { type == "EC" }
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = getClientAliases(type, issuers)
    }

    fun wrap(socket: Socket, asServer: Boolean, pin: String?): SSLSocket {
        // No CA store or hostname trust. Both peers prove possession of their
        // key. The application verifies the pairing code bound to both
        // public keys before disclosing any observations or device controls.
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = verify(chain)
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = verify(chain)
            private fun verify(chain: Array<out X509Certificate>) {
                val peer = chain.singleOrNull() ?: throw CertificateException("证书数量异常")
                peer.checkValidity()
                if (peer.publicKey.algorithm != "EC") throw CertificateException("不支持的身份密钥")
                peer.verify(peer.publicKey)
                val other = ScanWire.fingerprint(peer.publicKey.encoded)
                if (other == id || pin != null && pin != other) throw CertificateException("对方身份与已配对设备不符")
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(arrayOf(keys), arrayOf(trust), null) }
        return (tls.socketFactory.createSocket(socket, socket.inetAddress.hostAddress, socket.port, true) as SSLSocket).apply {
            useClientMode = !asServer
            enabledProtocols = arrayOf("TLSv1.3")
            if (asServer) needClientAuth = true
            soTimeout = 9000
            startHandshake()
        }
    }
}

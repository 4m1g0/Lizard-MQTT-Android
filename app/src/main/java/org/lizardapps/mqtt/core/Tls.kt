package org.lizardapps.mqtt.core

import org.lizardapps.mqtt.R
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Provider
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.ManagerFactoryParameters
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.TrustManagerFactorySpi
import javax.net.ssl.X509ExtendedTrustManager

/** The certificates and keys of a connection, from the contents of PEM files. No message here quotes them. */
object Pem {
    private val BLOCK = Regex("-----BEGIN ([A-Z0-9 ]+)-----(.*?)-----END \\1-----", RegexOption.DOT_MATCHES_ALL)

    private fun blocks(pem: String) = BLOCK.findAll(pem).map { it.groupValues[1] to it.groupValues[2] }.toList()

    fun certificates(pem: String, texts: Texts): List<Certificate> {
        val factory = CertificateFactory.getInstance("X.509")
        val all = runCatching {
            blocks(pem).filter { it.first.endsWith("CERTIFICATE") }.map { factory.generateCertificate(Base64.getMimeDecoder().decode(it.second).inputStream()) }
        }.getOrDefault(emptyList())
        return all.ifEmpty { throw texts.problem(R.string.core_bad_certificate) }
    }

    /** PKCS#8, PKCS#1 (RSA) or SEC1 (EC), without a passphrase. */
    fun privateKey(pem: String, texts: Texts): PrivateKey {
        val (type, body) = blocks(pem).firstOrNull { it.first.endsWith("PRIVATE KEY") } ?: throw texts.problem(R.string.core_bad_key)
        if (type.startsWith("ENCRYPTED") || "ENCRYPTED" in body) throw texts.problem(R.string.core_encrypted_key)
        val key = runCatching {
            val der = Base64.getMimeDecoder().decode(body)
            val pkcs8 = when (type) {
                "PRIVATE KEY" -> der
                "RSA PRIVATE KEY" -> wrap(tlv(0x30, RSA_OID + byteArrayOf(5, 0)), der)
                "EC PRIVATE KEY" -> wrap(tlv(0x30, EC_OID + curve(der)), der)
                else -> null
            }!!
            listOf("RSA", "EC", "Ed25519", "DSA").firstNotNullOf { runCatching { KeyFactory.getInstance(it).generatePrivate(PKCS8EncodedKeySpec(pkcs8)) }.getOrNull() }
        }
        return key.getOrElse { throw texts.problem(R.string.core_bad_key) }
    }

    private val RSA_OID = byteArrayOf(6, 9, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 1, 1, 1)
    private val EC_OID = byteArrayOf(6, 7, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 2, 1)

    private fun wrap(algorithm: ByteArray, key: ByteArray) = tlv(0x30, byteArrayOf(2, 1, 0) + algorithm + tlv(4, key))

    private fun tlv(tag: Int, value: ByteArray): ByteArray {
        val n = value.size
        val length = when {
            n < 128 -> byteArrayOf(n.toByte())
            n < 256 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        }
        return byteArrayOf(tag.toByte()) + length + value
    }

    /** Start and end of the value of the element at [at]. */
    private fun element(der: ByteArray, at: Int): IntRange {
        var start = at + 2
        var length = der[at + 1].toInt() and 0xFF
        if (length > 127) {
            val bytes = length and 127
            length = 0
            repeat(bytes) { length = length shl 8 or (der[start++].toInt() and 0xFF) }
        }
        return start until start + length
    }

    /** The object identifier of the curve, in the [0] of the SEC1 structure. */
    private fun curve(der: ByteArray): ByteArray {
        var at = element(der, 0).first
        while (der[at] != 0xA0.toByte()) at = element(der, at).last + 1
        return element(der, at).let { der.copyOfRange(it.first, it.last + 1) }
    }

    /** The authorities of [caPem], or those of the phone if it is empty. */
    fun trust(caPem: String, texts: Texts): X509ExtendedTrustManager {
        val store = if (caPem.isBlank()) null else KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        if (store != null) certificates(caPem, texts).forEachIndexed { i, c -> store.setCertificateEntry("ca$i", c) }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            .trustManagers.firstNotNullOf { it as? X509ExtendedTrustManager }
    }

    fun client(certPem: String, keyPem: String, texts: Texts): KeyManagerFactory? {
        if (certPem.isBlank() && keyPem.isBlank()) return null
        if (certPem.isBlank() || keyPem.isBlank()) throw texts.problem(R.string.core_cert_and_key)
        val password = CharArray(0)
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        store.setKeyEntry("client", privateKey(keyPem, texts), password, certificates(certPem, texts).toTypedArray())
        return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
    }
}

/** SHA-256, written as `openssl x509 -fingerprint -sha256` does. */
fun fingerprint(certificate: Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString(":") { "%02X".format(it) }

/** Accepts what [usual] accepts and, besides, the one certificate with the fingerprint [trusted]. Anything else is refused, and stays in [presented] to be shown. */
class PinnedTrust(private val usual: X509ExtendedTrustManager, private val trusted: String) : X509ExtendedTrustManager() {
    @Volatile var presented: X509Certificate? = null
        private set

    private fun check(chain: Array<X509Certificate>, asUsual: () -> Unit) {
        val certificate = chain.firstOrNull() ?: throw CertificateException("no certificate")
        presented = certificate
        if (!accepts(certificate)) asUsual()
    }

    fun accepts(certificate: Certificate) = trusted.isNotEmpty() && fingerprint(certificate) == trusted

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = check(chain) { usual.checkServerTrusted(chain, authType) }
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        check(chain) { usual.checkServerTrusted(chain, authType, socket) }
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        check(chain) { usual.checkServerTrusted(chain, authType, engine) }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = usual.checkClientTrusted(chain, authType)
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) = usual.checkClientTrusted(chain, authType, socket)
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) = usual.checkClientTrusted(chain, authType, engine)
    override fun getAcceptedIssuers(): Array<X509Certificate> = usual.acceptedIssuers
}

/** HiveMQ asks for a factory. */
class TrustFactory(manager: TrustManager) : TrustManagerFactory(Spi(manager), @Suppress("DEPRECATION") object : Provider("pinned", 1.0, "") {}, "X.509") {
    private class Spi(private val manager: TrustManager) : TrustManagerFactorySpi() {
        override fun engineInit(store: KeyStore?) = Unit
        override fun engineInit(parameters: ManagerFactoryParameters?) = Unit
        override fun engineGetTrustManagers() = arrayOf(manager)
    }
}

package org.lizardapps.mqtt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.lizardapps.mqtt.core.MqttLink
import org.lizardapps.mqtt.core.Options
import org.lizardapps.mqtt.core.Texts
import org.lizardapps.mqtt.core.filterCovers
import java.io.File
import javax.net.ssl.HostnameVerifier

/** TLS and websockets with the TLS engine of the JDK, without Android. */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
class CoreLinkTest {
    companion object {
        private val ports = mutableMapOf<String, Int>()
        private lateinit var broker: CoreBroker

        private fun pem(name: String) = File(broker.dir, name).readText()

        @BeforeClass @JvmStatic fun setUp() {
            broker = CoreBroker {
                fun tls(name: String, cert: String, more: String = ""): String {
                    val port = CoreBroker.freePort().also { p -> ports[name] = p }
                    return "listener $port 127.0.0.1\ncertfile ${it.dir}/$cert.pem\nkeyfile ${it.dir}/$cert.key\ncafile ${it.dir}/ca.pem\n$more"
                }
                it.run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", "ca.key", "-out", "ca.pem", "-days", "2", "-subj", "/CN=test CA")
                it.run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", "other.key", "-out", "other-ca.pem", "-days", "2", "-subj", "/CN=other")
                for ((name, san) in listOf("good" to "IP:127.0.0.1,DNS:localhost", "wrong" to "DNS:other.example.test", "client" to "DNS:client")) {
                    File(it.dir, "$name.ext").writeText("subjectAltName=$san\n")
                    it.run("openssl", "req", "-newkey", "rsa:2048", "-nodes", "-keyout", "$name.key", "-out", "$name.csr", "-subj", "/CN=$name")
                    it.run("openssl", "x509", "-req", "-in", "$name.csr", "-CA", "ca.pem", "-CAkey", "ca.key", "-CAcreateserial", "-out", "$name.pem",
                        "-days", "2", "-extfile", "$name.ext")
                }
                it.run("openssl", "rsa", "-in", "client.key", "-traditional", "-out", "client.pkcs1")
                it.run("openssl", "ecparam", "-genkey", "-name", "prime256v1", "-out", "ec.key")
                it.run("openssl", "req", "-new", "-key", "ec.key", "-out", "ec.csr", "-subj", "/CN=ec")
                it.run("openssl", "x509", "-req", "-in", "ec.csr", "-CA", "ca.pem", "-CAkey", "ca.key", "-CAcreateserial", "-out", "ec.pem", "-days", "2")
                val ws = CoreBroker.freePort().also { p -> ports["ws"] = p }
                listOf("allow_anonymous true", tls("tls", "good"), tls("wrong", "wrong"), tls("mutual", "good", "require_certificate true"),
                    tls("wss", "good", "protocol websockets"), tls("wssWrong", "wrong", "protocol websockets"), "listener $ws 127.0.0.1\nprotocol websockets")
                    .joinToString("\n")
            }.start()
        }

        @AfterClass @JvmStatic fun tearDown() = broker.close()
    }

    private val texts = Texts { id, args -> "$id ${args.joinToString()}" }

    /** Connects, subscribes, sends to itself. Returns "" or the error of the first status that has one. */
    private fun attempt(profile: Profile, key: String? = null, verifier: HostnameVerifier? = null, seen: (ServerCertificate?) -> Unit = {}): String = newSingleThreadContext("main").use { main ->
        runBlocking(main) {
            val outcome = CompletableDeferred<String>()
            val echo = CompletableDeferred<ByteArray>()
            val scope = CoroutineScope(main)
            val link = MqttLink(Options(profile, null, key, texts, verifier), listOf(Subscription("t/#")), scope, texts, { _, p, _, _, _ -> echo.complete(p) }) {
                if (it.link == Link.CONNECTED || it.error != null) seen(it.certificate)
                if (it.link == Link.CONNECTED) outcome.complete("") else it.error?.let(outcome::complete)
            }
            link.start()
            try {
                val result = withTimeout(8000) { outcome.await() }
                if (result == "") {
                    link.subscribe(Subscription("t/#"))
                    link.publish(Outgoing("t/x", byteArrayOf(0, -1), 1))
                    assertEquals(2, withTimeout(3000) { echo.await() }.size)
                }
                result
            } finally {
                link.stop()
                withContext(main) { scope.cancel() }
            }
        }
    }

    private fun profile(listener: String, transport: Transport = Transport.MQTTS, ca: String = pem("ca.pem"), trusted: String = "", version: Int = 5) =
        Profile("p", host = "127.0.0.1", port = ports.getValue(listener), transport = transport, caPem = ca, trusted = trusted, protocolVersion = version)

    private fun refused(result: String) = assertTrue(result, result.startsWith("${R.string.core_certificate_refused} "))

    @Test fun tlsAndHostNames() {
        assertEquals("", attempt(profile("tls")))
        assertEquals("", attempt(profile("tls", version = 4).copy(host = "localhost")))
        refused(attempt(profile("wrong")))
        refused(attempt(profile("wrong", version = 4).copy(host = "localhost")))
        refused(attempt(profile("tls", ca = pem("other-ca.pem"))))
        refused(attempt(profile("tls", ca = "")))
        // As on Android, where the check of the name is a verifier.
        refused(attempt(profile("tls"), verifier = { _, _ -> false }))
    }

    /** `openssl` says what the fingerprint is, not the code that is tested. */
    private fun openssl(name: String): String {
        broker.run("openssl", "x509", "-in", name, "-noout", "-fingerprint", "-sha256")
        return File(broker.dir, "out").readText().trim().substringAfter("=")
    }

    @Test fun onlyTheCertificateThatTheUserAccepted() {
        val android = HostnameVerifier { _, _ -> false }
        for (listener in listOf("wrong" to Transport.MQTTS, "wssWrong" to Transport.WSS)) for (verifier in listOf(null, android)) {
            var shown: ServerCertificate? = null
            val profile = profile(listener.first, listener.second, ca = "")
            refused(attempt(profile, verifier = verifier) { shown = it })
            assertEquals(openssl("wrong.pem"), shown!!.fingerprint)
            shown!!.let { assertTrue(it.subject, "CN=wrong" in it.subject && "CN=test CA" in it.issuer && !it.changed) }
            assertEquals("", attempt(profile.copy(trusted = shown!!.fingerprint), verifier = verifier) { shown = it })
            assertEquals(null, shown)
            // Another certificate of the same authority is not the one that was accepted.
            refused(attempt(profile.copy(trusted = openssl("good.pem")), verifier = verifier) { shown = it })
            assertEquals(openssl("wrong.pem"), shown!!.fingerprint)
            assertTrue(shown!!.changed)
        }
        // A good authority with the name of another host is asked too, and what the phone knows needs no question even if another was accepted before.
        var shown: ServerCertificate? = null
        refused(attempt(profile("wrong")) { shown = it })
        assertEquals(openssl("wrong.pem"), shown!!.fingerprint)
        assertEquals("", attempt(profile("tls", trusted = openssl("wrong.pem"))))
    }

    @Test fun clientCertificates() {
        val mutual = profile("mutual").copy(certPem = pem("client.pem"))
        assertEquals("", attempt(mutual, pem("client.key")))
        assertTrue(pem("client.pkcs1").startsWith("-----BEGIN RSA PRIVATE KEY"))
        assertEquals("", attempt(mutual, pem("client.pkcs1")))
        assertTrue(pem("ec.key").contains("BEGIN EC PRIVATE KEY"))
        assertEquals("", attempt(mutual.copy(certPem = pem("ec.pem")), pem("ec.key")))
        assertTrue(attempt(profile("mutual")) != "")
    }

    @Test fun webSockets() {
        assertEquals("", attempt(profile("ws", Transport.WS)))
        assertEquals("", attempt(profile("wss", Transport.WSS)))
        refused(attempt(profile("wssWrong", Transport.WSS)))
    }

    @Test fun covers() {
        assertTrue(filterCovers("#", "a/+")); assertTrue(filterCovers("a/#", "a/b/#")); assertTrue(!filterCovers("a/+", "a/#")); assertTrue(!filterCovers("#", "\$SYS/a"))
    }
}

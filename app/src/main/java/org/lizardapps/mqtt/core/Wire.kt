package org.lizardapps.mqtt.core

import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.MqttClientBuilder
import com.hivemq.client.mqtt.MqttGlobalPublishFilter
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish
import com.hivemq.client.mqtt.mqtt5.datatypes.Mqtt5UserProperties
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5PayloadFormatIndicator
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish
import org.lizardapps.mqtt.Outgoing
import org.lizardapps.mqtt.Profile
import org.lizardapps.mqtt.Properties
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.ServerCertificate
import org.lizardapps.mqtt.Transport
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection

private const val SESSION_EXPIRY_S = 3600L
private const val TOPIC_ALIASES = 100
private const val CONNECT_TIMEOUT_S = 10L

/** What arrives, told in a network thread. */
fun interface Incoming {
    fun message(topic: String, payload: ByteArray, qos: Int, retain: Boolean, properties: Properties?)
}

/** One HiveMQ client, used for one connection attempt only: what was in flight in it is never sent again. */
internal interface Wire {
    fun connect(): CompletableFuture<*>
    fun subscribe(filter: String, qos: Int): CompletableFuture<*>
    fun unsubscribe(filter: String): CompletableFuture<*>
    /** Fails also if the broker says no. */
    fun publish(message: Outgoing): CompletableFuture<*>
    fun disconnect(): CompletableFuture<*>
}

/** Everything that is needed to make the clients of a connection. Throws the problems of the certificates when it is made. */
class Options(val profile: Profile, private val password: String?, keyPem: String?, private val texts: Texts, private val verifier: HostnameVerifier? = platformVerifier()) {
    private val tls = profile.transport == Transport.MQTTS || profile.transport == Transport.WSS
    private val trust = if (tls) PinnedTrust(Pem.trust(profile.caPem, texts), profile.trusted) else null
    private val keys = if (tls) Pem.client(profile.certPem, keyPem.orEmpty(), texts) else null
    /** The same in all the attempts, so that the broker finds a persistent session again. */
    val clientId = profile.clientId.ifEmpty { "lizard-mqtt-%08x".format(kotlin.random.Random.nextInt()) }

    /** The last certificate of the broker, for the user to judge it if it was refused. */
    internal val presented: ServerCertificate? get() = trust?.presented?.let {
        ServerCertificate(
            fingerprint(it), it.subjectX500Principal.name, it.issuerX500Principal.name, it.notBefore.time, it.notAfter.time, profile.trusted.isNotEmpty(),
        )
    }

    init {
        if (!password.isNullOrEmpty() && profile.username.isEmpty() && profile.protocolVersion == 4) throw texts.problem(R.string.core_password_needs_user)
    }

    private fun builder(lost: (Throwable) -> Unit): MqttClientBuilder {
        var b = MqttClient.builder().identifier(clientId).serverHost(profile.host).serverPort(profile.port)
            .addDisconnectedListener { lost(it.cause) }
        if (tls) {
            val ssl = b.sslConfig().handshakeTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            trust?.let { ssl.trustManagerFactory(TrustFactory(it)) }
            keys?.let { ssl.keyManagerFactory(it) }
            // Without a verifier HiveMQ asks the TLS engine to check the name of the host. The user accepted one certificate with whatever name it has.
            verifier?.let { usual ->
                ssl.hostnameVerifier { host, session -> trust?.accepts(session.peerCertificates.first()) == true || usual.verify(host, session) }
            }
            b = ssl.applySslConfig()
        }
        if (profile.transport == Transport.WS || profile.transport == Transport.WSS) b = b.webSocketConfig().serverPath(profile.wsPath.removePrefix("/")).applyWebSocketConfig()
        // After TLS: HiveMQ 1.4.2 keeps the transport settings it has built, and sslConfig() does not make it build them again.
        return b.transportConfig().socketConnectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS).mqttConnectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            .applyTransportConfig()
    }

    internal fun wire(incoming: Incoming, lost: (Throwable) -> Unit): Wire =
        if (profile.protocolVersion == 5) wire5(incoming, lost) else wire3(incoming, lost)

    private fun wire5(incoming: Incoming, lost: (Throwable) -> Unit): Wire {
        val client = builder(lost).useMqttVersion5().buildAsync()
        // Never in clear what was meant to be encrypted.
        check(client.config.sslConfig.isPresent == tls)
        client.publishes(MqttGlobalPublishFilter.ALL) { p: Mqtt5Publish ->
            incoming.message(p.topic.toString(), p.payloadAsBytes, p.qos.code, p.isRetain, properties(p))
        }
        return object : Wire {
            override fun connect(): CompletableFuture<*> {
                var c = client.connectWith().cleanStart(profile.clean).restrictions().topicAliasMaximum(TOPIC_ALIASES).applyRestrictions()
                c = if (profile.keepaliveS > 0) c.keepAlive(profile.keepaliveS.coerceAtMost(65535)) else c.noKeepAlive()
                if (!profile.clean) c = c.sessionExpiryInterval(SESSION_EXPIRY_S)
                val user = profile.username
                if (user.isNotEmpty() && !password.isNullOrEmpty()) c = c.simpleAuth().username(user).password(password.toByteArray()).applySimpleAuth()
                else if (user.isNotEmpty()) c = c.simpleAuth().username(user).applySimpleAuth()
                else if (!password.isNullOrEmpty()) c = c.simpleAuth().password(password.toByteArray()).applySimpleAuth()
                profile.will?.let { c = c.willPublish().topic(it.topic).payload(it.payload.toByteArray()).qos(qos(it.qos)).retain(it.retain).applyWillPublish() }
                return c.send()
            }
            override fun subscribe(filter: String, qos: Int) = client.subscribeWith().topicFilter(filter).qos(qos(qos)).send()
            override fun unsubscribe(filter: String) = client.unsubscribeWith().topicFilter(filter).send()
            override fun publish(message: Outgoing): CompletableFuture<*> {
                val b = Mqtt5Publish.builder().topic(message.topic).qos(qos(message.qos)).retain(message.retain).payload(message.payload)
                message.properties?.let { p ->
                    p.contentType?.takeIf { it.isNotEmpty() }?.let { b.contentType(it) }
                    p.responseTopic?.takeIf { it.isNotEmpty() }?.let { b.responseTopic(it) }
                    p.correlationData?.takeIf { it.isNotEmpty() }?.let { b.correlationData(it.hexToByteArray()) }
                    p.messageExpiryInterval?.let { b.messageExpiryInterval(it) }
                    p.payloadFormatIndicator?.let { b.payloadFormatIndicator(if (it) Mqtt5PayloadFormatIndicator.UTF_8 else Mqtt5PayloadFormatIndicator.UNSPECIFIED) }
                    p.userProperties?.takeIf { it.isNotEmpty() }?.let { all ->
                        val user = Mqtt5UserProperties.builder()
                        all.forEach { user.add(it[0], it[1]) }
                        b.userProperties(user.build())
                    }
                }
                return client.publish(b.build()).thenApply { r -> r.error.ifPresent { throw it } }
            }
            override fun disconnect() = client.disconnect()
        }
    }

    private fun wire3(incoming: Incoming, lost: (Throwable) -> Unit): Wire {
        val client = builder(lost).useMqttVersion3().buildAsync()
        check(client.config.sslConfig.isPresent == tls)
        client.publishes(MqttGlobalPublishFilter.ALL) { p: Mqtt3Publish -> incoming.message(p.topic.toString(), p.payloadAsBytes, p.qos.code, p.isRetain, null) }
        return object : Wire {
            override fun connect(): CompletableFuture<*> {
                var c = client.connectWith().cleanSession(profile.clean)
                c = if (profile.keepaliveS > 0) c.keepAlive(profile.keepaliveS.coerceAtMost(65535)) else c.noKeepAlive()
                val user = profile.username
                if (user.isNotEmpty() && !password.isNullOrEmpty()) c = c.simpleAuth().username(user).password(password.toByteArray()).applySimpleAuth()
                else if (user.isNotEmpty()) c = c.simpleAuth().username(user).applySimpleAuth()
                profile.will?.let { c = c.willPublish().topic(it.topic).payload(it.payload.toByteArray()).qos(qos(it.qos)).retain(it.retain).applyWillPublish() }
                return c.send()
            }
            override fun subscribe(filter: String, qos: Int) = client.subscribeWith().topicFilter(filter).qos(qos(qos)).send()
            override fun unsubscribe(filter: String) = client.unsubscribeWith().topicFilter(filter).send()
            override fun publish(message: Outgoing) =
                client.publishWith().topic(message.topic).qos(qos(message.qos)).retain(message.retain).payload(message.payload).send()
            override fun disconnect() = client.disconnect()
        }
    }

    private fun qos(code: Int) = MqttQos.fromCode(code) ?: MqttQos.AT_MOST_ONCE

    private fun properties(p: Mqtt5Publish): Properties? {
        val data = p.correlationData.map { b -> ByteArray(b.remaining()).also { b.duplicate().get(it) }.toHexString() }.orElse(null)
        val user = p.userProperties.asList().map { listOf(it.name.toString(), it.value.toString()) }.ifEmpty { null }
        val result = Properties(
            p.contentType.map { it.toString() }.orElse(null), p.responseTopic.map { it.toString() }.orElse(null), data,
            if (p.messageExpiryInterval.isPresent) p.messageExpiryInterval.asLong else null,
            p.payloadFormatIndicator.map { it == Mqtt5PayloadFormatIndicator.UTF_8 }.orElse(null), user,
        )
        return result.takeIf { it != Properties() }
    }
}

/** Android's own check of host names; elsewhere the TLS engine does it. */
private fun platformVerifier(): HostnameVerifier? = if (System.getProperty("java.vm.name") == "Dalvik") HttpsURLConnection.getDefaultHostnameVerifier() else null

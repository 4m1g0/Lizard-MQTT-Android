package org.lizardapps.mqtt.core

import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3SubAckException
import com.hivemq.client.mqtt.mqtt5.exceptions.Mqtt5ConnAckException
import com.hivemq.client.mqtt.mqtt5.exceptions.Mqtt5DisconnectException
import com.hivemq.client.mqtt.mqtt5.exceptions.Mqtt5PubAckException
import com.hivemq.client.mqtt.mqtt5.exceptions.Mqtt5PubRecException
import com.hivemq.client.mqtt.mqtt5.exceptions.Mqtt5SubAckException
import org.lizardapps.mqtt.Profile
import org.lizardapps.mqtt.R
import java.net.ConnectException
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import java.security.cert.CertificateException
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

private fun chain(e: Throwable) = generateSequence(e) { it.cause }.take(10)

private fun root(e: Throwable) = chain(e).last().let { it.message?.takeIf(String::isNotBlank) ?: it.javaClass.simpleName }

/** CONNACK codes that will not change by trying again: identifier, protocol version, credentials, authorisation and ban. */
internal fun isFinalRefusal(e: Throwable) = chain(e).any {
    it is Mqtt5ConnAckException && it.mqttMessage.reasonCode.code in listOf(132, 133, 134, 135, 138, 140) ||
        it is Mqtt3ConnAckException && it.mqttMessage.returnCode.code in listOf(1, 2, 4, 5)
}

/** The certificate of the broker, or the name in it, was not accepted. */
internal fun isCertificateRefusal(e: Throwable) = chain(e).any { it is CertificateException || it is SSLException && "Hostname verification" in it.message.orEmpty() }

/** The broker said no to a subscription, as opposed to the connection failing. */
internal fun isSubscribeRefusal(e: Throwable) = chain(e).any { it is Mqtt3SubAckException || it is Mqtt5SubAckException }

/** What the broker answered to a subscription or a publication. */
internal fun brokerReason(e: Throwable, texts: Texts): String {
    for (cause in chain(e)) {
        val code = when (cause) {
            is Mqtt5SubAckException -> cause.mqttMessage.reasonCodes.first().toString()
            is Mqtt5PubAckException -> cause.mqttMessage.reasonCode.toString()
            is Mqtt5PubRecException -> cause.mqttMessage.reasonCode.toString()
            is Mqtt3SubAckException -> return texts(R.string.core_reason_refused)
            else -> continue
        }
        return code.lowercase().replace('_', ' ')
    }
    return root(e)
}

/** Why a connection could not be made, or was lost, in words. */
internal fun connectionError(e: Throwable, profile: Profile, wasConnected: Boolean, texts: Texts): String {
    val where = "${profile.host}:${profile.port}"
    for (cause in chain(e)) {
        when (cause) {
            is Mqtt5ConnAckException -> return refusal(cause.mqttMessage.reasonCode.code, cause.mqttMessage.reasonCode.toString(), v5 = true, texts)
            is Mqtt3ConnAckException -> return refusal(cause.mqttMessage.returnCode.code, cause.mqttMessage.returnCode.toString(), v5 = false, texts)
            is Mqtt5DisconnectException -> if (wasConnected && cause.mqttMessage.reasonCode.code >= 128) {
                return texts(R.string.core_broker_closed, cause.mqttMessage.reasonCode.code)
            }
        }
    }
    val all = chain(e).toList()
    return when {
        all.any { it is UnknownHostException || it is UnresolvedAddressException } -> texts(R.string.core_unknown_host, profile.host)
        isCertificateRefusal(e) -> texts(R.string.core_certificate_refused, root(e))
        all.any { it is SSLException } -> texts(R.string.core_tls_failed, root(e))
        wasConnected -> texts(R.string.core_connection_lost)
        all.any { it.javaClass.simpleName == "ConnectTimeoutException" || it is TimeoutException || "imeout" in it.message.orEmpty() } -> texts(R.string.core_no_answer_broker, where)
        all.any { it is ConnectException } -> texts(R.string.core_refused_tcp, where)
        else -> texts(R.string.core_connection_failed, where, root(e))
    }
}

private fun refusal(code: Int, name: String, v5: Boolean, texts: Texts): String {
    val reason = when (code) {
        if (v5) 132 else 1 -> texts(R.string.core_refusal_version)
        if (v5) 133 else 2 -> texts(R.string.core_refusal_client_id)
        if (v5) 134 else 4 -> texts(R.string.core_refusal_credentials)
        if (v5) 135 else 5 -> texts(R.string.core_refusal_not_authorized)
        if (v5) 136 else 3 -> texts(R.string.core_refusal_unavailable)
        else -> name.lowercase().replace('_', ' ')
    }
    return texts(R.string.core_refused, reason, code)
}

package org.lizardapps.mqtt.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.lizardapps.mqtt.LastWill
import org.lizardapps.mqtt.Profile
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Subscription
import org.lizardapps.mqtt.Transport
import org.lizardapps.mqtt.validFilter
import org.lizardapps.mqtt.validTopic
import java.util.Base64

/** Null if the profile can be saved, otherwise what is wrong. */
fun profileProblem(p: Profile, texts: Texts): String? {
    val webSocket = p.transport == Transport.WS || p.transport == Transport.WSS
    return when {
        p.port !in 1..65535 -> texts(R.string.core_bad_port)
        webSocket && !p.wsPath.startsWith("/") -> texts(R.string.core_bad_ws_path)
        p.host.isEmpty() -> texts(R.string.core_no_host)
        "://" in p.host -> texts(R.string.core_host_scheme)
        p.host.any { it.isWhitespace() || it == '/' } -> texts(R.string.core_host_characters)
        // One colon is a port; an IPv6 address has at least two.
        p.host.count { it == ':' } == 1 -> texts(R.string.core_host_port)
        else -> p.subscriptions.firstOrNull { !validFilter(it.topic) }?.let { texts(R.string.core_bad_filter, it.topic) }
            ?: p.will?.takeIf { !validTopic(it.topic) }?.let { texts(R.string.core_bad_will) }
    }
}

/** The connections of the settings.json of MQTT Explorer or of the config.json of the desktop version. */
object ProfileImport {
    class Found(val profile: Profile, val password: String?, val keyPem: String?)
    /** [files] certificates and keys that are only paths of the other computer; [passwords] that cannot be read. */
    class Result(val found: List<Found>, val files: Int = 0, val passwords: Int = 0)

    private fun JsonElement?.obj() = this as? JsonObject
    private fun JsonElement?.list() = (this as? JsonArray).orEmpty()
    private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    private fun JsonElement?.flag(fallback: Boolean) = (this as? JsonPrimitive)?.booleanOrNull ?: fallback
    private fun JsonElement?.number() = (this as? JsonPrimitive)?.content?.toIntOrNull()
    private fun qos(e: JsonElement?) = e.number()?.takeIf { it == 1 || it == 2 } ?: 0

    fun read(content: String, texts: Texts): Result {
        // The message of the parser quotes the file, which may have passwords.
        val data = runCatching { Json.parseToJsonElement(content) as JsonObject }.getOrNull() ?: throw texts.problem(R.string.core_import_not_json)
        data["ConnectionManager_connections"].obj()?.let { all -> return Result(all.values.map { explorer(it.obj() ?: JsonObject(emptyMap())) }) }
        val profiles = data["profiles"] as? JsonArray ?: throw texts.problem(R.string.core_import_unknown)
        var files = 0
        val found = profiles.mapNotNull { it.obj() }.map { p ->
            files += listOf("caPath", "certPath", "keyPath").count { p[it].text().isNotEmpty() }
            Found(desktop(p), null, null)
        }
        return Result(found, files, data["secrets"].obj()?.size ?: 0)
    }

    private fun desktop(p: JsonObject): Profile {
        val transport = Transport.entries.firstOrNull { it.scheme == p["transport"].text() } ?: Transport.MQTT
        val host = p["host"].text().trim()
        val will = p["will"].obj()?.let { LastWill(it["topic"].text(), it["payload"].text(), qos(it["qos"]), it["retain"].flag(false)) }
        return Profile(
            name = p["name"].text().ifEmpty { host }, transport = transport, host = host, port = p["port"].number() ?: transport.port,
            wsPath = p["wsPath"].text().ifEmpty { "/mqtt" }, protocolVersion = if (p["protocolVersion"].number() == 4) 4 else 5,
            clientId = p["clientId"].text(), username = p["username"].text(), clean = p["clean"].flag(true), keepaliveS = p["keepaliveS"].number() ?: 60,
            verifyCertificate = p["verifyCertificate"].flag(true), will = will,
            subscriptions = p["subscriptions"].list().mapNotNull { it.obj() }.map { Subscription(it["topic"].text(), qos(it["qos"])) }.filter { validFilter(it.topic) },
        )
    }

    private fun explorer(c: JsonObject): Found {
        val parts = c["host"].text().trim().replace(Regex("^[a-z]+://", RegexOption.IGNORE_CASE), "").split('/', limit = 2)
        val authority = Regex("^\\[(.*)](?::(\\d+))?$").find(parts[0]) ?: Regex("^([^:]*):(\\d+)$").find(parts[0])
        val host = authority?.groupValues?.get(1) ?: parts[0]
        val webSocket = c["protocol"].text() == "ws"
        val encrypted = c["encryption"].flag(false)
        val transport = if (webSocket) (if (encrypted) Transport.WSS else Transport.WS) else if (encrypted) Transport.MQTTS else Transport.MQTT
        val basePath = c["basePath"].text().ifEmpty { parts.getOrElse(1) { "" } }.trimStart('/')
        val clientId = c["clientId"].text()
        val subscriptions = if ("subscriptions" !in c) listOf(Subscription("#")) else c["subscriptions"].list().mapNotNull {
            if (it is JsonPrimitive) Subscription(it.text()) else it.obj()?.let { s -> Subscription(s["topic"].text(), qos(s["qos"])) }
        }.filter { validFilter(it.topic) }
        fun pem(field: String) = c[field].obj()?.get("data").text().let { runCatching { Base64.getDecoder().decode(it).decodeToString() }.getOrDefault("") }
        val profile = Profile(
            name = c["name"].text().ifEmpty { host }, transport = transport, host = host,
            port = c["port"].number() ?: authority?.groupValues?.get(2)?.toIntOrNull() ?: transport.port,
            wsPath = if (webSocket) "/$basePath" else "/mqtt", protocolVersion = 4,
            // The ids that MQTT Explorer invents would make both programs disconnect each other.
            clientId = if (Regex("mqtt-explorer-[0-9a-f]+", RegexOption.IGNORE_CASE).matches(clientId)) "" else clientId,
            username = c["username"].text(), verifyCertificate = c["certValidation"].flag(true), subscriptions = subscriptions,
            caPem = pem("selfSignedCertificate"), certPem = pem("clientCertificate"),
        )
        return Found(profile, c["password"].text().ifEmpty { null }, pem("clientKey").ifEmpty { null })
    }
}

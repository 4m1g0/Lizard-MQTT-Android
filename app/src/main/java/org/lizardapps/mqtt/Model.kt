package org.lizardapps.mqtt

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// The data of the program. The names are those of src/shared/types.ts of the desktop version: the codec, which is shared, speaks this JSON.

@Serializable data class Subscription(val topic: String, val qos: Int = 0)
@Serializable data class LastWill(val topic: String, val payload: String, val qos: Int = 0, val retain: Boolean = false)

enum class Transport(val scheme: String, val port: Int) { MQTT("mqtt", 1883), MQTTS("mqtts", 8883), WS("ws", 80), WSS("wss", 443) }

@Serializable
data class Profile(
    /** Empty in a new one: it is given when it is saved. */
    val id: String = "",
    val name: String = "",
    val transport: Transport = Transport.MQTT,
    val host: String = "",
    val port: Int = 1883,
    /** Only for ws and wss. */
    val wsPath: String = "/mqtt",
    /** 4 = MQTT 3.1.1, 5 = MQTT 5. */
    val protocolVersion: Int = 5,
    /** Empty: a random one for each connection. */
    val clientId: String = "",
    val username: String = "",
    val clean: Boolean = true,
    val keepaliveS: Int = 60,
    /** SHA-256 of the certificate that the user accepted for this host and port, although the phone does not know it. Empty: none. */
    val trusted: String = "",
    /** Contents of the PEM files, or empty: on a phone the original file may disappear. The key is kept like a password, see [Hub.saveProfile]. */
    val caPem: String = "",
    val certPem: String = "",
    val will: LastWill? = null,
    val subscriptions: List<Subscription> = listOf(Subscription("#")),
    val hasPassword: Boolean = false,
    val hasKey: Boolean = false,
)

enum class Link { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, OFFLINE }

/** What a broker presented and the phone does not trust. Times in ms. [changed]: the user trusted another one before. */
data class ServerCertificate(val fingerprint: String, val subject: String, val issuer: String, val from: Long, val until: Long, val changed: Boolean = false)

/** [error] stays while reconnecting, so that it can be read. [certificate]: the connection waits for the user to accept it, see [Hub.trust]. */
data class Status(
    val link: Link = Link.DISCONNECTED, val error: String? = null, val refused: List<String> = emptyList(), val certificate: ServerCertificate? = null,
)

/** MQTT 5 properties. [correlationData] in lowercase hexadecimal. */
@Serializable
data class Properties(
    val contentType: String? = null, val responseTopic: String? = null, val correlationData: String? = null,
    val messageExpiryInterval: Long? = null, val payloadFormatIndicator: Boolean? = null, val userProperties: List<List<String>>? = null,
)

/** One message. [id] grows by one in each connection and is never used again. [payload] must not be changed. */
class Message(
    val id: Long, val topic: String, val time: Long, val out: Boolean, val qos: Int, val retain: Boolean, val dup: Boolean,
    val payload: ByteArray, val properties: Properties? = null,
)

class Outgoing(val topic: String, val payload: ByteArray, val qos: Int = 0, val retain: Boolean = false, val properties: Properties? = null)

data class RepeatStatus(val id: String, val profileId: String, val topic: String, val sent: Int, val count: Int, val everyMs: Long, val error: String? = null)

// ── Schemas ──

/** The files are copied into the program (its folder is `schemas/<id>/`). [entry] and [files] are paths relative to that folder. */
@Serializable data class Schema(val id: String, val kind: String, val name: String, val entry: String, val files: List<String>) {
    companion object { const val PROTOBUF = "protobuf"; const val KAITAI = "kaitai" }
}
@Serializable data class SchemaInfo(val id: String, val ok: Boolean, val error: String? = null, val types: List<String> = emptyList())

// ── Decoding ──

/** op: skip, truncate (with [bytes]), base64, hex, gunzip, inflate. */
@Serializable data class Transform(val op: String, val bytes: Int? = null)
/** format: auto, hex, text, json, msgpack, cbor, protobuf, protobuf-raw, kaitai. */
@Serializable data class Decoder(val format: String = "auto", val schemaId: String? = null, val typeName: String? = null, val delimited: Boolean? = null)
/** [path] is always the whole path in the final result, also in the steps inside others; `[*]` matches any index. */
@Serializable data class Nested(val path: String, val transforms: List<Transform> = emptyList(), val decoder: Decoder = Decoder(), val nested: List<Nested> = emptyList())
@Serializable data class Step(val transforms: List<Transform> = emptyList(), val decoder: Decoder = Decoder(), val nested: List<Nested> = emptyList())

@Serializable
data class Rule(
    val id: String, val name: String, val enabled: Boolean = true, val topic: String,
    /** null = all. */
    val connectionId: String? = null,
    val transforms: List<Transform> = emptyList(), val decoder: Decoder = Decoder(), val nested: List<Nested> = emptyList(),
)

/** kind: object, array, number, string, boolean, bytes, enum, null. See FieldNode in types.ts. */
@Serializable
data class Field(
    val name: String, val path: String, val typeName: String, val kind: String, val value: JsonElement? = null, val enumNumber: Double? = null,
    /** [start, end) in `buffers[buffer]` of the result; null if it is not known. */
    val range: List<Int>? = null, val buffer: Int = 0, val children: List<Field>? = null, val error: String? = null,
)

/** [root] can hold what was read before the error. `buffers[0]` is the payload as received. */
class Decoded(
    val ok: Boolean, val error: String?, val format: String, val ruleName: String?, val buffers: List<ByteArray>, val mainBuffer: Int,
    val root: Field?, val text: String?, val summary: String,
)

// ── Encoding ──

/** format: text, json, hex, base64, msgpack, cbor, protobuf. The placeholders of the text are replaced by the codec. Files are sent without it. */
@Serializable data class Body(val format: String = "text", val text: String = "", val schemaId: String? = null, val typeName: String? = null)
sealed interface Encoded { class Ok(val payload: ByteArray) : Encoded; class Bad(val error: String) : Encoded }

@Serializable
data class ProtoField(
    val name: String, val number: Int, val typeName: String, val repeated: Boolean, val optional: Boolean, val mapKey: String? = null,
    val oneof: String? = null, val enumValues: List<String>? = null, val messageType: String? = null, val comment: String? = null,
)

@Serializable data class Template(val id: String, val name: String, val topic: String, val qos: Int, val retain: Boolean, val body: Body, val responseTopic: String = "")
@Serializable data class Settings(val maxMessages: Int = 20_000, val maxMemoryMb: Int = 64, val rules: List<Rule> = emptyList(), val templates: List<Template> = emptyList())

/** A problem whose text is for the user. */
class Problem(message: String) : Exception(message)

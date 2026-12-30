package org.lizardapps.mqtt

import android.net.Uri
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonPrimitive

/** Invented data for the tests and pictures of the screens. The functions that change something write their name in [calls]. */
class FakeHub(empty: Boolean = false) : Hub {
    val calls = mutableListOf<String>()
    override val profiles = MutableStateFlow(if (empty) emptyList() else listOf(
        Profile("p1", "Home broker", host = "192.0.2.5"), Profile("p2", "Staging", Transport.MQTTS, "broker.example.test", 8883, hasPassword = true, username = "me")))
    override val status = MutableStateFlow(mapOf("p1" to Status(Link.CONNECTED), "p2" to Status(Link.RECONNECTING, "Connection refused by broker.example.test:8883")))
    override val schemas = MutableStateFlow(if (empty) emptyList() else listOf(
        Schema("s1", Schema.PROTOBUF, "gateway", "gateway.proto", listOf("gateway.proto")), Schema("s2", Schema.KAITAI, "packet", "packet.ksy", listOf("packet.ksy")),
        Schema("s3", Schema.PROTOBUF, "broken", "broken.proto", listOf("broken.proto"))))
    override val schemaInfo = MutableStateFlow(mapOf(
        "s1" to SchemaInfo("s1", true, types = listOf("Status", "Command", "Config")), "s2" to SchemaInfo("s2", true, types = listOf("packet")),
        "s3" to SchemaInfo("s3", false, "broken.proto:12: illegal token '}'")))
    override val settings = MutableStateFlow(Settings(rules = if (empty) emptyList() else listOf(
        Rule("r1", "Gateway status", topic = "site/+/tele/status", decoder = Decoder("protobuf", "s1", "Status")))))
    override val repeats = MutableStateFlow(emptyList<RepeatStatus>())
    override val version = MutableStateFlow(1L)
    override val notices = MutableSharedFlow<String>()
    private val sessions = HashMap<String, Session>()
    private var nextId = 1L

    init { if (!empty) tick(12) }

    /** [n] more rounds of messages. */
    fun tick(n: Int = 1) {
        repeat(n) {
            val i = nextId
            val volts = 3700 + (i * 13 % 200).toInt()
            add("home/kitchen/temperature", "%.1f".format(java.util.Locale.ROOT, 20 + i % 7 / 2.0).toByteArray())
            add("home/kitchen/state", """{"power":"ON","brightness":${i % 100},"color":{"r":255,"g":120}}""".toByteArray(), retain = i == 1L)
            add("site/0A1B2C3D4E5F/tele/status", byteArrayOf(8, (volts and 0x7F or 0x80).toByte(), (volts shr 7).toByte(), 0x12, 3, 8, 0x90.toByte(), 0x1C))
            add("site/0A1B2C3D4E5F/tele/pkg", ByteArray(300) { k -> (k * 37 + i).toByte() })
        }
        version.value++
    }

    fun add(topic: String, payload: ByteArray, retain: Boolean = false, out: Boolean = false, profileId: String = "p1"): Message {
        val m = Message(nextId, topic, 1_790_000_000_000 + nextId * 250, out, 0, retain, false, payload)
        nextId++
        session(profileId).add(listOf(m), 100_000, 1L shl 30)
        return m
    }

    override fun session(profileId: String) = sessions.getOrPut(profileId) { Session() }
    override suspend fun saveProfile(profile: Profile, password: String?, keyPem: String?): Profile {
        calls += "saveProfile"
        val saved = if (profile.id.isEmpty()) profile.copy(id = "new") else profile
        profiles.value = profiles.value.filter { it.id != saved.id } + saved
        return saved
    }
    override suspend fun removeProfile(id: String) { calls += "removeProfile $id"; profiles.value = profiles.value.filter { it.id != id } }
    override suspend fun connect(id: String) { calls += "connect $id"; status.value += id to Status(Link.CONNECTED) }
    override suspend fun trust(id: String, fingerprint: String) { calls += "trust $id $fingerprint"; status.value += id to Status(Link.CONNECTED) }
    override suspend fun disconnect(id: String) { calls += "disconnect $id"; status.value += id to Status() }
    override suspend fun subscribe(id: String, subscription: Subscription) { calls += "subscribe ${subscription.topic}" }
    override suspend fun unsubscribe(id: String, topic: String) { calls += "unsubscribe $topic" }
    override fun clear(id: String) { calls += "clear $id"; sessions.remove(id); version.value++ }
    override suspend fun publish(id: String, message: Outgoing) {
        calls += "publish ${message.topic} ${message.payload.toHexString()}"
        add(message.topic, message.payload, message.retain, true, id); version.value++
    }
    override suspend fun request(id: String, message: Outgoing, answer: String, timeoutMs: Long): Message {
        calls += "request ${message.topic} $answer"
        return add(answer.replace('+', 'x').replace('#', 'x'), "ok".toByteArray(), profileId = id).also { version.value++ }
    }
    override suspend fun repeat(id: String, message: Outgoing, body: Body, everyMs: Long, count: Int) {
        calls += "repeat ${message.topic} $everyMs $count"; repeats.value += RepeatStatus("x${repeats.value.size}", id, message.topic, 1, count, everyMs)
    }
    override fun stopRepeat(repeatId: String) { calls += "stopRepeat"; repeats.value = repeats.value.filter { it.id != repeatId } }

    override suspend fun decode(profileId: String, message: Message, step: Step?): Decoded {
        val p = message.payload
        fun done(format: String, rule: String?, root: Field?, text: String?, summary: String) = Decoded(true, null, format, rule, listOf(p), 0, root, text, summary)
        if (message.topic.endsWith("/status")) {
            val volts = (p[1].toInt() and 0x7F) or (p[2].toInt() shl 7)
            val power = Field("power", "power", "PowerStatus", "object", range = listOf(3, 8), children = listOf(
                Field("rail", "power.rail", "uint32", "number", JsonPrimitive(3600), range = listOf(5, 8))))
            val root = Field("Status", "", "Status", "object", range = listOf(0, 8), children = listOf(
                Field("battVolt", "battVolt", "uint32", "number", JsonPrimitive(volts), range = listOf(0, 3)), power,
                Field("raw", "raw", "bytes", "bytes", JsonPrimitive("0a1b2c"), range = listOf(0, 3)),
                Field("mode", "mode", "Mode", "enum", JsonPrimitive("SLEEP"), 2.0, listOf(0, 1))))
            return done("protobuf", "Gateway status", root, null, "battVolt: $volts, power: {rail: 3600}, mode: SLEEP")
        }
        val text = p.decodeToString()
        return if (message.topic.startsWith("home")) done("json", null, null, text.replace(",", ",\n  "), text) else done("hex", null, null, null, p.take(30).joinToString(" ") { "%02x".format(it) })
    }
    override suspend fun summaries(profileId: String, messages: List<Message>) = messages.associate { it.id to decode(profileId, it).summary }
    override suspend fun extract(profileId: String, path: String, messages: List<Message>) = messages.map { m ->
        if (m.topic.endsWith("/status")) ((m.payload[1].toInt() and 0x7F) or (m.payload[2].toInt() shl 7)).toDouble() else m.payload.decodeToString().toDoubleOrNull() }
    override suspend fun encode(body: Body): Encoded = when {
        body.format == "hex" -> runCatching { Encoded.Ok(body.text.filter { !it.isWhitespace() }.hexToByteArray()) }.getOrElse { Encoded.Bad("Not valid hexadecimal") }
        "bad" in body.text -> Encoded.Bad("bad: this field does not exist in ${body.typeName}")
        else -> Encoded.Ok(body.text.toByteArray())
    }
    override suspend fun describeType(schemaId: String, typeName: String) = listOf(
        ProtoField("timestamp", 1, "uint32", false, true, comment = "Unix time"), ProtoField("mode", 2, "Mode", false, false, enumValues = listOf("OFF", "ON")),
        ProtoField("power", 3, "PowerStatus", false, false, messageType = "PowerStatus"))
    override suspend fun exampleJson(schemaId: String, typeName: String) = "{\n  \"timestamp\": 0,\n  \"mode\": \"OFF\"\n}"
    override suspend fun addSchemas(files: List<Uri>): List<Schema> { calls += "addSchemas"; return emptyList() }
    override suspend fun addSchemaFolder(folder: Uri): List<Schema> { calls += "addSchemaFolder"; return emptyList() }
    override suspend fun removeSchema(id: String) { calls += "removeSchema $id"; schemas.value = schemas.value.filter { it.id != id } }
    override suspend fun saveSettings(settings: Settings) { calls += "saveSettings"; this.settings.value = settings }
    override suspend fun export(profileId: String, messages: List<Message>, to: Uri, csv: Boolean) { calls += "export ${messages.size}" }
    override suspend fun import(from: Uri) = Profile("file", "session")
    override suspend fun importProfiles(from: Uri): Int { calls += "importProfiles"; return 2 }
    override suspend fun readFile(from: Uri) = "file".toByteArray()
    override suspend fun writeFile(to: Uri, bytes: ByteArray) { calls += "writeFile" }
}

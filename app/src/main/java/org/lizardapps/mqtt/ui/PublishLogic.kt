package org.lizardapps.mqtt.ui

import kotlinx.serialization.Serializable
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.Properties
import org.lizardapps.mqtt.TopicNode
import org.lizardapps.mqtt.topicMatches

val FORMATS = listOf("text", "json", "hex", "base64", "msgpack", "cbor", "protobuf", "file")

/** The values that topic, response topic and body of one send share. */
class Values(val uuid: String, val now: Long)

/** The codec replaces the rest of the placeholders, in bodies only. */
fun resolvePlaceholders(text: String, values: Values): String =
    text.replace("{{uuid}}", values.uuid).replace("{{timestampMs}}", values.now.toString()).replace("{{timestamp}}", (values.now / 1000).toString())

/** For previews and checks: the codec counts each {{counter}} it replaces, and only real messages must use numbers up. */
fun withoutCounter(body: Body): Body = body.copy(text = body.text.replace("{{counter}}", "0"))

data class PropertyFields(
    val contentType: String = "", val responseTopic: String = "", val correlationData: String = "", val expiry: String = "",
    val userProperties: List<Pair<String, String>> = emptyList(),
)

enum class PropertyError { CORRELATION, EXPIRY }

class ParsedProperties(val properties: Properties?, val error: PropertyError? = null)

fun parseProperties(fields: PropertyFields, values: Values): ParsedProperties {
    val hex = fields.correlationData.replace(Regex("0x|[\\s:,]", RegexOption.IGNORE_CASE), "").lowercase()
    if (hex.isNotEmpty() && !Regex("([0-9a-f]{2})+").matches(hex)) return ParsedProperties(null, PropertyError.CORRELATION)
    val expiry = fields.expiry.trim().let { if (it.isEmpty()) null else it.toLongOrNull()?.takeIf { s -> s in 0..0xffffffffL } ?: return ParsedProperties(null, PropertyError.EXPIRY) }
    val properties = Properties(
        contentType = fields.contentType.ifEmpty { null }, responseTopic = fields.responseTopic.ifEmpty { null }?.let { resolvePlaceholders(it, values) },
        correlationData = hex.ifEmpty { null }, messageExpiryInterval = expiry,
        userProperties = fields.userProperties.filter { it.first.isNotEmpty() }.map { listOf(it.first, it.second) }.ifEmpty { null },
    )
    return ParsedProperties(properties.takeIf { it != Properties() })
}

/** Topics with messages that contain what is typed (or match it as a filter), at most [limit]. */
fun collectTopics(root: TopicNode, typed: String, limit: Int = 50): List<String> {
    val found = ArrayList<String>()
    fun visit(node: TopicNode) {
        for (child in node.children.values) {
            if (found.size >= limit) return
            if (child.count > 0 && (child.topic.contains(typed, ignoreCase = true) || topicMatches(typed, child.topic))) found += child.topic
            visit(child)
        }
    }
    visit(root)
    return found
}

@Serializable
data class SentEntry(val time: Long, val connectionName: String, val topic: String, val qos: Int, val retain: Boolean, val body: Body, val responseTopic: String = "")

const val HISTORY_SIZE = 30
const val HISTORY_TEXT_LIMIT = 10_000

/** A body that is too long is left out whole: a cut one could be sent again without noticing. */
fun addToHistory(history: List<SentEntry>, entry: SentEntry): List<SentEntry> =
    if (entry.body.text.length > HISTORY_TEXT_LIMIT) history else (listOf(entry) + history).take(HISTORY_SIZE)

fun hexDump(bytes: ByteArray, limit: Int = 64): String =
    bytes.take(limit).joinToString(" ") { "%02x".format(it) } + if (bytes.size > limit) " …" else ""

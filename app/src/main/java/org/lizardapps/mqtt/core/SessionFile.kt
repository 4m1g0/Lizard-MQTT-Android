package org.lizardapps.mqtt.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.Properties
import org.lizardapps.mqtt.R
import java.io.BufferedReader
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/** The session files of the desktop version: a header and one message in each line. And CSV. */
object SessionFile {
    private const val FORMAT = "lizard-mqtt-session"
    /** Of version 0.1 of the desktop, when it had another name. */
    private const val OLD_FORMAT = "mqtt-discovery-session"
    private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    private val json = Json { ignoreUnknownKeys = true }

    fun writeJsonl(out: Writer, name: String, messages: List<Message>) {
        out.write(buildJsonObject { put("format", FORMAT); put("version", 1); put("exportedAt", ISO.format(Instant.now())); put("name", name) }.toString() + "\n")
        for (m in messages) {
            out.write(buildJsonObject {
                put("topic", m.topic); put("time", m.time); put("direction", if (m.out) "out" else "in"); put("qos", m.qos); put("retain", m.retain)
                put("dup", m.dup); put("payload", Base64.getEncoder().encodeToString(m.payload))
                m.properties?.let { put("properties", json.encodeToJsonElement(it)) }
            }.toString() + "\n")
        }
    }

    /** Gives the messages in the order of the file, numbered from 1. Returns the name in the header. */
    fun read(input: BufferedReader, texts: Texts, onMessage: (Message) -> Unit): String? {
        var name: String? = null
        var header = false
        var number = 0
        var id = 0L
        while (true) {
            val line = input.readLine() ?: break
            number++
            if (line.isBlank()) continue
            fun bad(what: Int): Nothing = throw texts.problem(R.string.core_bad_line, number, texts(what))
            val o = runCatching { json.parseToJsonElement(line) as JsonObject }.getOrNull() ?: bad(R.string.core_line_not_json)
            fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun number(key: String) = (o[key] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }
            fun flag(key: String) = (o[key] as? JsonPrimitive)?.booleanOrNull == true
            if (!header) {
                if (text("format") != FORMAT && text("format") != OLD_FORMAT) bad(R.string.core_line_not_session)
                if (number("version") != 1.0) bad(R.string.core_line_newer)
                name = text("name")
                header = true
                continue
            }
            val topic = text("topic")?.takeIf { it.isNotEmpty() } ?: bad(R.string.core_line_topic)
            val time = number("time") ?: bad(R.string.core_line_time)
            val direction = text("direction")?.takeIf { it == "in" || it == "out" } ?: bad(R.string.core_line_direction)
            val qos = number("qos")?.takeIf { it == 0.0 || it == 1.0 || it == 2.0 } ?: bad(R.string.core_line_qos)
            val payload = text("payload")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: bad(R.string.core_line_payload)
            val properties = (o["properties"] as? JsonObject)?.let { runCatching { json.decodeFromJsonElement<Properties>(it) }.getOrNull() }
            onMessage(Message(++id, topic, time.toLong(), direction == "out", qos.toInt(), flag("retain"), flag("dup"), payload, properties))
        }
        if (!header) throw texts.problem(R.string.core_file_empty)
        return name
    }

    private val CONTROL = Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]")
    private val NUMBER = Regex("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?")

    private fun payloadText(payload: ByteArray): String {
        val text = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString() } catch (_: CharacterCodingException) { null }
        return if (text != null && !CONTROL.containsMatchIn(text)) text else payload.toHexString()
    }

    fun csvCell(value: String): String {
        // A spreadsheet runs as a formula what starts like this.
        val safe = if (value.isNotEmpty() && value[0] in "=+-@\t\r" && !NUMBER.matches(value)) "'$value" else value
        return if (safe.any { it in "\",\r\n" }) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }

    fun csvHeader(out: Writer) = out.write("time,topic,direction,qos,retain,size,payload,decoded\r\n")

    fun csvRows(out: Writer, messages: List<Message>, summaries: Map<Long, String>) {
        for (m in messages) {
            val cells = listOf(ISO.format(Instant.ofEpochMilli(m.time)), m.topic, if (m.out) "out" else "in", m.qos.toString(), m.retain.toString(),
                m.payload.size.toString(), payloadText(m.payload), summaries[m.id].orEmpty())
            out.write(cells.joinToString(",", postfix = "\r\n") { csvCell(it) })
        }
    }
}

package org.lizardapps.mqtt.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.Encoded
import org.lizardapps.mqtt.Hub
import org.lizardapps.mqtt.Link
import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.Outgoing
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Schema
import org.lizardapps.mqtt.answerTopic
import org.lizardapps.mqtt.validFilter
import org.lizardapps.mqtt.validTopic
import java.util.UUID
import java.util.WeakHashMap

class FileBody(val name: String, val bytes: ByteArray)
class SentInfo(val time: Long, val size: Int, val topic: String, val connectionName: String)
class Answer(val profileId: String, val message: Message?, val tookMs: Long, val summary: String, val error: String? = null)

enum class Target { TOPIC, BODY, RESPONSE }

private fun field(text: String) = TextFieldValue(text, TextRange(text.length))

/** What is written in the publisher. Kept outside the composition: a rotation or a change of page loses nothing, and a file never goes into a bundle. */
class PublishState {
    var topic by mutableStateOf(field(""))
    var responseTopic by mutableStateOf(field(""))
    var qos by mutableStateOf(0)
    var retain by mutableStateOf(false)
    var format by mutableStateOf("text")
    /** Each format keeps its own text. */
    val texts = mutableStateMapOf<String, TextFieldValue>()
    var file by mutableStateOf<FileBody?>(null)
    /** Empty: the first schema and type loaded. */
    var schemaId by mutableStateOf("")
    var typeName by mutableStateOf("")
    var properties by mutableStateOf(PropertyFields())
    var uuid by mutableStateOf(UUID.randomUUID().toString())
    var timeoutS by mutableStateOf("5")
    var everyMs by mutableStateOf("1000")
    var count by mutableStateOf("0")
    var focused = Target.BODY
    var problem by mutableStateOf<String?>(null)
    var sent by mutableStateOf<SentInfo?>(null)
    var waiting by mutableStateOf(false)
    var answer by mutableStateOf<Answer?>(null)
    var showAnswer by mutableStateOf(false)
    var history by mutableStateOf<List<SentEntry>?>(null)
    /** One send at a time: a double tap must not send twice. */
    var busy by mutableStateOf(false)
        private set
    /** Outlives the page: an answer is waited for even if another one is shown. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var body: TextFieldValue
        get() = texts[format] ?: field("")
        set(value) { texts[format] = value }

    fun setBody(text: String) { body = field(text); problem = null }

    fun protoSchema(schemas: List<Schema>, okIds: Set<String>): String =
        schemaId.ifEmpty { schemas.firstOrNull { it.kind == Schema.PROTOBUF && it.id in okIds }?.id ?: "" }

    fun request(schemaId: String, typeName: String): Body = when (format) {
        "file" -> Body("file", file?.name ?: "")
        "protobuf" -> Body(format, body.text, schemaId, typeName)
        else -> Body(format, body.text)
    }

    fun load(topic: String, qos: Int, retain: Boolean, body: Body?, responseTopic: String) {
        this.topic = field(topic)
        this.qos = qos
        this.retain = retain
        this.responseTopic = field(responseTopic)
        showAnswer = responseTopic.isNotEmpty()
        properties = PropertyFields()
        problem = null
        answer = null
        if (body == null) return
        format = body.format
        // A file is not kept: it must be chosen again, so that another one is not sent in its place.
        if (body.format == "file") { file = null; return }
        texts[body.format] = field(body.text)
        if (body.format == "protobuf") { schemaId = body.schemaId ?: ""; typeName = body.typeName ?: "" }
    }

    fun insert(placeholder: String) {
        fun TextFieldValue.with(): TextFieldValue {
            val next = text.replaceRange(selection.min, selection.max, placeholder)
            return TextFieldValue(next, TextRange(selection.min + placeholder.length))
        }
        when (if (format == "file" && focused == Target.BODY) Target.TOPIC else focused) {
            Target.TOPIC -> topic = topic.with()
            Target.RESPONSE -> responseTopic = responseTopic.with()
            Target.BODY -> body = body.with()
        }
    }

    fun loadHistory(context: Context) {
        if (history != null) return
        val stored = context.getSharedPreferences("publish", Context.MODE_PRIVATE).getString("history", null)
        history = try {
            stored?.let { Json.decodeFromString(ListSerializer(SentEntry.serializer()), it) } ?: emptyList()
        } catch (_: IllegalArgumentException) {
            problem = context.getString(R.string.publish_history_lost)
            emptyList()
        }
    }

    private fun remember(context: Context, connectionName: String, body: Body) {
        uuid = UUID.randomUUID().toString()
        val next = addToHistory(history.orEmpty(), SentEntry(System.currentTimeMillis(), connectionName, topic.text, qos, retain, body, responseTopic.text))
        history = next
        context.getSharedPreferences("publish", Context.MODE_PRIVATE).edit().putString("history", Json.encodeToString(ListSerializer(SentEntry.serializer()), next)).apply()
    }

    /** Why nothing can be sent to this profile, or null. */
    fun unavailable(context: Context, hub: Hub, profileId: String?): String? {
        val profile = hub.profiles.value.firstOrNull { it.id == profileId } ?: return context.getString(R.string.publish_no_connection)
        return if (hub.status.value[profile.id]?.link == Link.CONNECTED) null else context.getString(R.string.publish_not_connected, profile.name)
    }

    /** Everything of one send, with the placeholders of the topics and the body filled with the same values. */
    private inner class Send(val profileId: String, val connectionName: String, val message: Outgoing, val body: Body, val resolved: Body, val answerTopic: String)

    private suspend fun prepare(context: Context, hub: Hub, profileId: String?, schemaId: String, typeName: String): Send? {
        problem = unavailable(context, hub, profileId)
        if (problem != null) return null
        val profile = hub.profiles.value.first { it.id == profileId }
        val values = Values(uuid, System.currentTimeMillis())
        val target = resolvePlaceholders(topic.text, values)
        if (!validTopic(target)) { problem = context.getString(if (target.isEmpty()) R.string.publish_topic_empty else R.string.publish_topic_wildcards); return null }
        val parsed = if (profile.protocolVersion == 5) parseProperties(properties, values) else ParsedProperties(null)
        parsed.error?.let { problem = context.getString(if (it == PropertyError.CORRELATION) R.string.publish_bad_correlation else R.string.publish_bad_expiry); return null }
        val body = request(schemaId, typeName)
        val resolved = if (format == "file") body else body.copy(text = resolvePlaceholders(body.text, values))
        val payload = if (format == "file") {
            file?.bytes ?: run { problem = context.getString(R.string.publish_no_file); return null }
        } else when (val encoded = hub.encode(withoutCounterIf(resolved))) {
            is Encoded.Ok -> encoded.payload
            is Encoded.Bad -> { problem = encoded.error; return null }
        }
        return Send(profile.id, profile.name, Outgoing(target, payload, qos, retain, parsed.properties), body, resolved, resolvePlaceholders(responseTopic.text, values))
    }

    /** A body without {{counter}} can be encoded once and sent; with one, the check must not use a number up. */
    private fun withoutCounterIf(body: Body) = if ("{{counter}}" in body.text) withoutCounter(body) else body

    /** The bytes really sent: those of the check unless it replaced a counter. */
    private suspend fun payload(hub: Hub, send: Send): Outgoing? {
        if ("{{counter}}" !in send.resolved.text || format == "file") return send.message
        return when (val encoded = hub.encode(send.resolved)) {
            is Encoded.Ok -> with(send.message) { Outgoing(topic, encoded.payload, qos, retain, properties) }
            is Encoded.Bad -> { problem = encoded.error; null }
        }
    }

    private fun once(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() } catch (e: Problem) { problem = e.message } finally { busy = false }
        }
    }

    fun publish(context: Context, hub: Hub, profileId: String?, schemaId: String, typeName: String) = once {
        val send = prepare(context, hub, profileId, schemaId, typeName) ?: return@once
        sent = null
        val message = payload(hub, send) ?: return@once
        hub.publish(send.profileId, message)
        sent = SentInfo(System.currentTimeMillis(), message.payload.size, message.topic, send.connectionName)
        remember(context, send.connectionName, send.body)
    }

    fun publishAndWait(context: Context, hub: Hub, profileId: String?, schemaId: String, typeName: String) {
        if (waiting) return
        once {
            val send = prepare(context, hub, profileId, schemaId, typeName) ?: return@once
            val timeoutMs = ((timeoutS.replace(',', '.').toDoubleOrNull() ?: 0.0) * 1000).toLong()
            problem = when {
                send.answerTopic.isEmpty() -> context.getString(R.string.publish_answer_needed)
                !validFilter(send.answerTopic) -> context.getString(R.string.publish_bad_filter)
                timeoutMs <= 0 -> context.getString(R.string.publish_bad_timeout)
                else -> null
            }
            if (problem != null) return@once
            val message = payload(hub, send) ?: return@once
            sent = null
            answer = null
            waiting = true
            remember(context, send.connectionName, send.body)
            // The wait does not keep other messages from being published.
            scope.launch {
                val started = System.nanoTime()
                fun took() = (System.nanoTime() - started) / 1_000_000
                answer = try {
                    val reply = hub.request(send.profileId, message, send.answerTopic, timeoutMs)
                    val took = took()
                    Answer(send.profileId, reply, took, hub.summaries(send.profileId, listOf(reply))[reply.id] ?: "")
                } catch (e: Problem) {
                    Answer(send.profileId, null, took(), "", e.message)
                } finally {
                    waiting = false
                }
            }
        }
    }

    fun repeat(context: Context, hub: Hub, profileId: String?, schemaId: String, typeName: String) = once {
        val send = prepare(context, hub, profileId, schemaId, typeName) ?: return@once
        val every = everyMs.toLongOrNull() ?: 0
        val times = count.toIntOrNull() ?: -1
        problem = if (every < 10) context.getString(R.string.publish_bad_every) else if (times < 0) context.getString(R.string.publish_bad_count) else null
        if (problem != null) return@once
        // The body goes unresolved: each repetition has its own values.
        hub.repeat(send.profileId, send.message, send.body, every, times)
        remember(context, send.connectionName, send.body)
    }

    fun suggestion(): String? = if (responseTopic.text.isEmpty()) answerTopic(topic.text) else null

    companion object {
        private val states = WeakHashMap<UiState, PublishState>()
        fun of(ui: UiState) = states.getOrPut(ui) { PublishState() }
    }
}

package org.lizardapps.mqtt.codec

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.Decoded
import org.lizardapps.mqtt.Encoded
import org.lizardapps.mqtt.Field
import org.lizardapps.mqtt.Language
import org.lizardapps.mqtt.ProtoField
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Rule
import org.lizardapps.mqtt.Schema
import org.lizardapps.mqtt.SchemaInfo
import org.lizardapps.mqtt.Step
import org.lizardapps.mqtt.core.Codec
import org.lizardapps.mqtt.Problem
import java.security.SecureRandom
import java.util.Base64

private val json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

@Serializable private class Reply(val ok: Boolean, val value: JsonElement = JsonNull, val error: String? = null, val counter: Long? = null)

/** DecodeResult of the desktop version, without the first buffer. Bytes are latin1 text, one character each. */
@Serializable private class Result(
    val ok: Boolean, val error: String? = null, val format: String, val ruleName: String? = null, val buffers: List<String>, val mainBuffer: Int,
    val root: Field? = null, val text: String? = null, val summary: String,
)

@Serializable private class Payload(val ok: Boolean, val payload: String? = null, val error: String? = null)

/** A request that could not be served; the text is for the user. */
private class Failed(message: String, val timedOut: Boolean = false) : Exception(message)

private class Job(val method: String, val args: JsonArray, val data: ByteArray?, val timeoutMs: Long) {
    val reply = CompletableDeferred<Reply>()
}

/** Runs the codec of the desktop version, `assets/codec/codec.js`: one request at a time, those of the user before the lists and the charts. */
class JsCodec internal constructor(
    private val start: suspend () -> JsRuntime,
    private val script: suspend () -> String,
    private val text: (Int) -> String,
    private val release: () -> Unit = {},
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val timeoutMs: Long = 5_000,
    private val schemaTimeoutMs: Long = 30_000,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
) : Codec, AutoCloseable {
    constructor(context: Context) : this(context.applicationContext, Unit)

    private constructor(app: Context, unused: Unit) : this(
        start = { Sandbox.runtime(app) },
        script = { withContext(Dispatchers.IO) { app.assets.open("codec/codec.js").bufferedReader().use { it.readText() } } },
        text = { Language.wrap(app).getString(it) },
        release = Sandbox::close,
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val user = Channel<Job>(Channel.UNLIMITED)
    private val background = Channel<Job>(Channel.UNLIMITED)
    private val notices = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val problems: Flow<String> = notices

    // Only the loop touches what follows.
    private var runtime: JsRuntime? = null
    private var rules: JsonArray? = null
    private var schemas: JsonArray? = null
    private var counter = 0L
    private var lost = false
    private var noEngine = false
    private var named = 0L
    private val random = SecureRandom()

    init {
        scope.launch {
            try {
                while (true) serve(select { user.onReceive { it }; background.onReceive { it } })
            } finally {
                drop()
            }
        }
    }

    override fun close() {
        scope.cancel()
        user.close()
        background.close()
        while (true) (user.tryReceive().getOrNull() ?: background.tryReceive().getOrNull() ?: break).reply.cancel()
        release()
    }

    private suspend fun serve(job: Job) {
        if (job.reply.isCompleted) return
        try {
            val reply = send(ready(), job.method, job.args, job.data, job.timeoutMs)
            if (reply.ok) {
                if (job.method == "setRules") rules = job.args
                if (job.method == "setSchemas") schemas = job.args
            }
            job.reply.complete(reply)
        } catch (e: kotlinx.coroutines.CancellationException) {
            job.reply.cancel()
            throw e
        } catch (e: NoEngine) {
            val message = text(R.string.codec_no_engine)
            if (!noEngine) notices.tryEmit(message)
            noEngine = true
            job.reply.completeExceptionally(Failed(message))
        } catch (e: Failed) {
            job.reply.completeExceptionally(e)
        } catch (e: Exception) {
            drop()
            job.reply.completeExceptionally(Failed("${text(R.string.codec_stopped)}: ${e.message ?: e.javaClass.simpleName}"))
        }
    }

    /** A context with the codec, the rules and the schemas. What cannot be loaded again is forgotten, or no context would ever be ready. */
    private suspend fun ready(): JsRuntime {
        while (true) {
            runtime?.let { return it }
            val next = withTimeoutOrNull(schemaTimeoutMs) { try { start() } catch (_: RuntimeLost) { start() } } ?: throw Failed(text(R.string.codec_stopped))
            runtime = next
            evaluate(next, script(), schemaTimeoutMs)
            var restored = "setRules"
            try {
                rules?.let { send(next, restored, it, null, timeoutMs) }
                restored = "setSchemas"
                schemas?.let { send(next, restored, it, null, schemaTimeoutMs) }
            } catch (e: Failed) {
                if (restored == "setRules") rules = null else schemas = null
                if (restored == "setSchemas") notices.tryEmit(text(R.string.codec_schemas_dropped))
                drop()
                continue
            }
            if (lost) notices.tryEmit(text(R.string.codec_restarted))
            lost = false
        }
    }

    private fun drop() {
        runtime?.close()
        runtime = null
    }

    private suspend fun evaluate(on: JsRuntime, code: String, limitMs: Long): String {
        val failure = try {
            val value = withTimeoutOrNull(limitMs) { on.evaluate(code) }
            if (value != null) return value
            Failed(text(R.string.codec_too_long), timedOut = true)
        } catch (e: RuntimeLost) {
            Failed(text(if (e.memory) R.string.codec_no_memory else R.string.codec_stopped))
        } catch (e: ResultTooBig) {
            throw Failed(text(R.string.codec_too_big))
        }
        drop()
        lost = true
        throw failure
    }

    private suspend fun send(on: JsRuntime, method: String, args: JsonArray, data: ByteArray?, limitMs: Long): Reply {
        val request = buildJsonObject {
            put("method", method)
            put("args", args)
            if (method == "encode") {
                put("counter", counter)
                put("seed", ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) })
            }
        }
        // A JSON string is also a literal of JavaScript.
        val literal = json.encodeToString(String.serializer(), request.toString())
        val code = when {
            data == null || data.isEmpty() -> "lizardCodec($literal)"
            on.namedData -> {
                val name = "d${++named}"
                on.provide(name, data)
                "android.consumeNamedDataAsArrayBuffer(\"$name\").then(function(b){return lizardCodec($literal,new Uint8Array(b))})"
            }
            else -> "lizardCodec($literal,\"${Base64.getEncoder().encodeToString(data)}\")"
        }
        val reply = json.decodeFromString(Reply.serializer(), evaluate(on, code, limitMs))
        // Only an encoding is given the counter: the others answer 0.
        if (method == "encode") reply.counter?.let { counter = it }
        return reply
    }

    private suspend fun ask(method: String, args: JsonArray, data: ByteArray? = null, limitMs: Long = timeoutMs, later: Boolean = false): Reply {
        val job = Job(method, args, data, limitMs)
        if (!(if (later) background else user).trySend(job).isSuccess) throw Problem(text(R.string.codec_stopped))
        try {
            return job.reply.await()
        } finally {
            job.reply.cancel()
        }
    }

    private fun <T> Reply.read(serializer: KSerializer<T>): T {
        if (!ok) throw Failed(error ?: text(R.string.codec_stopped))
        return json.decodeFromJsonElement(serializer, value)
    }

    /** What the screens get is a [Problem]; the answers are read off the main thread. */
    private suspend fun <T> work(block: suspend () -> T): T = withContext(worker) {
        try {
            block()
        } catch (e: Failed) {
            throw Problem(e.message!!)
        }
    }

    override suspend fun setRules(rules: List<Rule>) = work {
        ask("setRules", JsonArray(listOf(json.encodeToJsonElement(ListSerializer(Rule.serializer()), rules)))).read(JsonElement.serializer().nullable)
        Unit
    }

    override suspend fun setSchemas(schemas: List<Schema>, read: (Schema, String) -> String): List<SchemaInfo> = work {
        val list = withContext(Dispatchers.IO) {
            buildJsonArray {
                for (schema in schemas) addJsonObject {
                    put("id", schema.id)
                    put("kind", schema.kind)
                    put("name", schema.name)
                    put("entry", schema.entry)
                    putJsonObject("files") {
                        for (file in (schema.files + schema.entry).distinct()) {
                            try {
                                put(file, read(schema, file))
                            } catch (e: Exception) {
                                putJsonObject(file) { put("error", e.message ?: e.javaClass.simpleName) }
                            }
                        }
                    }
                }
            }
        }
        ask("setSchemas", JsonArray(listOf(list)), limitMs = schemaTimeoutMs).read(ListSerializer(SchemaInfo.serializer()))
    }

    override suspend fun decode(topic: String, profileId: String, payload: ByteArray, step: Step?): Decoded = withContext(worker) {
        try {
            val args = buildJsonArray {
                add(topic)
                add(profileId)
                add(step?.let { json.encodeToJsonElement(Step.serializer(), it) } ?: JsonNull)
            }
            val result = ask("decode", args, payload).read(Result.serializer())
            val buffers = listOf(payload) + result.buffers.map { it.toByteArray(Charsets.ISO_8859_1) }
            Decoded(result.ok, result.error, result.format, result.ruleName, buffers, result.mainBuffer, result.root, result.text, result.summary)
        } catch (e: Failed) {
            val message = e.message!!
            Decoded(false, message, step?.decoder?.format ?: "auto", null, listOf(payload), 0, null, null, message)
        }
    }

    override suspend fun summaries(profileId: String, items: List<Codec.Item>): Map<Long, String> = work {
        val all = HashMap<Long, String>()
        for (part in chunks(items, 20, 1 shl 20)) {
            try {
                val args = JsonArray(listOf(JsonPrimitive(profileId), described(part)))
                val reply = ask("summaries", args, joined(part), later = true).read(MapSerializer(String.serializer(), String.serializer()))
                for ((id, summary) in reply) all[id.toLong()] = summary
            } catch (e: Failed) {
                if (noEngine) throw e
                for (item in part) all[item.id] = e.message!!
            }
        }
        all
    }

    // One part at a time: if one cannot be done the series is spoiled and the rest are not worth the wait.
    override suspend fun extract(profileId: String, path: String, items: List<Codec.Item>): List<Double?> = work {
        chunks(items, 200, 2 shl 20).flatMap { part ->
            val args = JsonArray(listOf(JsonPrimitive(profileId), JsonPrimitive(path), described(part)))
            ask("extract", args, joined(part), later = true).read(ListSerializer(Double.serializer().nullable))
        }
    }

    override suspend fun encode(body: Body): Encoded = work {
        try {
            val args = JsonArray(listOf(json.encodeToJsonElement(Body.serializer(), body)))
            val result = ask("encode", args).read(Payload.serializer())
            if (result.ok) Encoded.Ok(result.payload!!.toByteArray(Charsets.ISO_8859_1)) else Encoded.Bad(result.error!!)
        } catch (e: Failed) {
            if (noEngine) throw e
            Encoded.Bad(if (e.timedOut) text(R.string.codec_encode_too_long) else e.message!!)
        }
    }

    override suspend fun describeType(schemaId: String, typeName: String): List<ProtoField> = work {
        ask("describeType", JsonArray(listOf(JsonPrimitive(schemaId), JsonPrimitive(typeName)))).read(ListSerializer(ProtoField.serializer()))
    }

    override suspend fun exampleJson(schemaId: String, typeName: String): String = work {
        ask("exampleJson", JsonArray(listOf(JsonPrimitive(schemaId), JsonPrimitive(typeName)))).read(String.serializer())
    }

    private fun described(items: List<Codec.Item>) = buildJsonArray {
        for (item in items) addJsonObject {
            put("id", item.id)
            put("topic", item.topic)
            put("length", item.payload.size)
        }
    }

    private fun joined(items: List<Codec.Item>): ByteArray {
        val all = ByteArray(items.sumOf { it.payload.size })
        var at = 0
        for (item in items) {
            item.payload.copyInto(all, at)
            at += item.payload.size
        }
        return all
    }

    private fun chunks(items: List<Codec.Item>, count: Int, bytes: Int): List<List<Codec.Item>> {
        val parts = mutableListOf<MutableList<Codec.Item>>()
        var size = 0
        for (item in items) {
            val last = parts.lastOrNull()
            if (last == null || last.size >= count || size + item.payload.size > bytes) {
                parts += mutableListOf(item)
                size = item.payload.size
            } else {
                last += item
                size += item.payload.size
            }
        }
        return parts
    }
}

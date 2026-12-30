package org.lizardapps.mqtt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.codec.JsCodec
import org.lizardapps.mqtt.codec.JsRuntime
import org.lizardapps.mqtt.codec.NoEngine
import org.lizardapps.mqtt.codec.ResultTooBig
import org.lizardapps.mqtt.codec.RuntimeLost
import org.lizardapps.mqtt.core.Codec
import java.util.Base64

/** Queue, watchdog, restarts and parsing, with an engine that answers what the test says. */
@OptIn(ExperimentalCoroutinesApi::class)
class CodecQueueTest {
    private class Call(val method: String, val request: String, val script: String)

    private class Engine(override val namedData: Boolean = true) : JsRuntime {
        val calls = mutableListOf<Call>()
        val provided = mutableListOf<ByteArray>()
        var closed = false
        var answer: suspend (Call) -> String = { reply(it) }

        override fun provide(name: String, bytes: ByteArray) {
            provided += bytes
        }

        override suspend fun evaluate(script: String): String {
            if (script == "SCRIPT") return ""
            val literal = Regex("""lizardCodec\(("(?:[^"\\]|\\.)*")""").find(script)!!.groupValues[1]
            val request = Json.decodeFromString<String>(literal)
            val call = Call(Json.parseToJsonElement(request).jsonObject["method"]!!.jsonPrimitive.content, request, script)
            calls += call
            return answer(call)
        }

        override fun close() {
            closed = true
        }

        val methods get() = calls.map { it.method }
    }

    private companion object {
        fun ok(value: String, counter: Int = 0) = """{"ok":true,"value":$value,"counter":$counter}"""
        fun decoded(summary: String) =
            """{"ok":true,"format":"hex","ruleName":null,"error":null,"buffers":[],"mainBuffer":0,"root":null,"summary":"$summary","more":1}"""

        fun reply(call: Call): String = ok(
            when (call.method) {
                "decode" -> decoded("done")
                "setSchemas" -> """[{"id":"s","kind":"protobuf","name":"a","path":"a.proto","ok":true,"error":null,"types":["A"],"files":[]}]"""
                "summaries" -> "{" + Regex(""""id":(\d+)""").findAll(call.request).joinToString(",") { "\"${it.groupValues[1]}\":\"x\"" } + "}"
                "extract" -> "[1.5,null]"
                else -> "null"
            },
        )
    }

    private val engines = mutableListOf<Engine>()

    private fun TestScope.codec(setUp: (Engine) -> Unit = {}) = JsCodec(
        start = { Engine().also { setUp(it); engines += it } }, script = { "SCRIPT" }, text = { "#$it" },
        dispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun items(n: Int) = (1..n).map { Codec.Item(it.toLong(), "t", byteArrayOf(it.toByte())) }
    private val endless = "hang"

    private val rule = Rule("r", "n", topic = "a/#")
    private val schema = Schema("s", Schema.PROTOBUF, "a", "a.proto", listOf("a.proto", "b.proto"))

    @Test fun rulesKeepTheirNullsAndFilesThatCannotBeReadAreSaid() = runTest {
        val codec = codec()
        codec.setRules(listOf(rule))
        val info = codec.setSchemas(listOf(schema)) { _, file -> if (file == "a.proto") "syntax" else error("gone") }
        assertEquals(listOf("A"), info.single().types)
        val (rules, schemas) = engines.single().calls.map { Json.parseToJsonElement(it.request).jsonObject["args"]!!.jsonArray[0].jsonArray[0].jsonObject }
        assertEquals("null", rules["connectionId"].toString())
        assertEquals("""{"a.proto":"syntax","b.proto":{"error":"gone"}}""", schemas["files"].toString())
        codec.close()
    }

    @Test fun theUserGoesBeforeSummaries() = runTest {
        val serving = CompletableDeferred<Unit>()
        val first = CompletableDeferred<Unit>()
        val engine = Engine().apply {
            answer = { call -> if (calls.size == 1) { serving.complete(Unit); first.await() }; reply(call) }
        }
        val test = StandardTestDispatcher(testScheduler)
        val codec = JsCodec(start = { engine }, script = { "SCRIPT" }, text = { "#$it" }, dispatcher = test, worker = test)
        val lists = async { codec.summaries("p", items(45)) }
        serving.await()                                 // the first part is being served
        val one = async { codec.decode("t", "p", byteArrayOf(1, 2), null) }
        runCurrent()                                    // and this one waits
        first.complete(Unit)
        assertEquals("done", one.await().summary)
        assertEquals(45, lists.await().size)
        assertEquals(listOf("summaries", "decode", "summaries", "summaries"), engine.methods)
        codec.close()
    }

    @Test fun payloadsGoAsNamedDataOrInTheScript() = runTest {
        var named = true
        val codec = JsCodec(
            start = { Engine(named).also { engines += it } }, script = { "SCRIPT" }, text = { "#$it" }, dispatcher = StandardTestDispatcher(testScheduler),
        )
        val payload = byteArrayOf(0, -1, 7)
        assertArrayEquals(payload, codec.decode("t", "p", payload, null).buffers.single())
        assertArrayEquals(payload, engines[0].provided.single())
        assertTrue(engines[0].calls[0].script.startsWith("android.consumeNamedDataAsArrayBuffer(\"d1\")"))
        codec.close()
        named = false
        val second = JsCodec(
            start = { Engine(named).also { engines += it } }, script = { "SCRIPT" }, text = { "#$it" }, dispatcher = StandardTestDispatcher(testScheduler),
        )
        second.decode("t", "p", payload, null)
        assertTrue(engines[1].calls[0].script.endsWith(",\"${Base64.getEncoder().encodeToString(payload)}\")"))
        second.close()
    }

    @Test fun aRequestThatHangsIsStoppedAndTheNextOneFindsEverythingAgain() = runTest {
        val codec = codec { engine -> engine.answer = { if (endless in it.request) awaitCancellation() else reply(it) } }
        codec.setRules(listOf(rule))
        codec.setSchemas(listOf(schema)) { _, _ -> "x" }
        val stuck = codec.decode("t", "p", byteArrayOf(1), Step(decoder = Decoder("kaitai", endless)))
        assertEquals("#${R.string.codec_too_long}", stuck.error)
        assertEquals(false, stuck.ok)
        assertTrue(engines[0].closed)
        assertEquals(5_000, testScheduler.currentTime)
        assertEquals("done", codec.decode("t", "p", byteArrayOf(1), null).summary)
        assertEquals(listOf("setRules", "setSchemas", "decode"), engines[1].methods)
        assertEquals("#${R.string.codec_restarted}", codec.problems.first())
        codec.close()
        runCurrent()
        assertTrue(engines[1].closed)
    }

    @Test fun schemasThatHangWhenLoadedAgainAreForgotten() = runTest {
        var hang = false
        val codec = codec { engine -> engine.answer = { if ((it.method == "setSchemas" && hang) || endless in it.request) awaitCancellation() else reply(it) } }
        codec.setSchemas(listOf(schema)) { _, _ -> "x" }
        hang = true
        codec.decode("t", "p", byteArrayOf(1), Step(decoder = Decoder("kaitai", endless)))
        assertEquals("done", codec.decode("t", "p", byteArrayOf(1), null).summary)
        assertEquals(3, engines.size)
        assertEquals(listOf("setSchemas"), engines[1].methods)
        assertEquals(listOf("decode"), engines[2].methods)
        assertEquals(35_000, testScheduler.currentTime)
        codec.close()
    }

    @Test fun aLostEngineATooBigResultAndTheCounter() = runTest {
        val failures = ArrayDeque(listOf<Exception>(RuntimeLost(memory = true), ResultTooBig()))
        val codec = codec { engine ->
            engine.answer = {
                when {
                    it.method == "encode" -> ok("""{"ok":true,"payload":"Aÿ"}""", counter = engines.sumOf { e -> e.methods.count { m -> m == "encode" } })
                    failures.isEmpty() -> reply(it)
                    else -> throw failures.removeFirst()
                }
            }
        }
        val encoded = codec.encode(Body("text", "{{counter}}")) as Encoded.Ok
        assertArrayEquals(byteArrayOf(65, -1), encoded.payload)
        assertEquals("#${R.string.codec_no_memory}", codec.decode("t", "p", byteArrayOf(1), null).error)
        assertEquals("#${R.string.codec_too_big}", codec.decode("t", "p", byteArrayOf(1), null).error)
        codec.encode(Body("text", "{{counter}}"))
        assertEquals(2, engines.size)
        assertTrue("\"counter\":1," in engines[1].calls.last().request)
        codec.close()
    }

    @Test fun summariesOfAPartThatHangsSayItAndExtractFails() = runTest {
        val codec = codec { engine -> engine.answer = { if ("\"id\":1," in it.request) awaitCancellation() else reply(it) } }
        val lines = codec.summaries("p", items(25))
        assertEquals("#${R.string.codec_too_long}", lines[20L])
        assertEquals("x", lines[21L])
        val series = runCatching { codec.extract("p", "v", items(2)) }
        assertEquals("#${R.string.codec_too_long}", (series.exceptionOrNull() as Problem).message)
        assertEquals(listOf(1.5, null), codec.extract("p", "v", items(3).drop(1)))
        codec.close()
    }

    @Test fun aPhoneWithoutEngineFailsWithAProblemAndShowsThePayload() = runTest {
        val codec = JsCodec(start = { throw NoEngine() }, script = { "SCRIPT" }, text = { "#$it" }, dispatcher = StandardTestDispatcher(testScheduler))
        val message = "#${R.string.codec_no_engine}"
        val result = codec.decode("t", "p", byteArrayOf(9), null)
        assertEquals(listOf(false, message, "auto"), listOf(result.ok, result.error, result.format))
        assertEquals(9, result.buffers.single().single().toInt())
        for (call in listOf<suspend () -> Any>({ codec.setRules(listOf(rule)) }, { codec.summaries("p", items(1)) }, { codec.encode(Body()) })) {
            assertEquals(message, (runCatching { call() }.exceptionOrNull() as Problem).message)
        }
        assertEquals(message, codec.problems.first())
        codec.close()
    }
}

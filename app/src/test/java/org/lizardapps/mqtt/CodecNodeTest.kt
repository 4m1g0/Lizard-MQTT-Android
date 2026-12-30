package org.lizardapps.mqtt

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.lizardapps.mqtt.codec.JsCodec
import org.lizardapps.mqtt.core.Codec
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

/** The real script in `node` instead of the sandbox of Android, so that the Kotlin side is tried with real answers. */
class CodecNodeTest {
    companion object {
        private lateinit var codec: JsCodec

        @BeforeClass @JvmStatic fun start() {
            assumeTrue("there is no node", runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
            val script = File("src/main/assets/codec/codec.js").readText()
            codec = JsCodec(start = { Node() }, script = { script }, text = { "#$it" }, dispatcher = Dispatchers.IO, timeoutMs = 3_000)
        }

        @AfterClass @JvmStatic fun stop() {
            if (::codec.isInitialized) codec.close()
        }

        private val PROTO = """syntax = "proto3";
            package demo;
            message Status {
              // Battery level
              uint64 id = 1; float volt = 2; bytes extra = 3; Mode mode = 4;
            }
            enum Mode { OFF = 0; ON = 1; }"""
        private const val KSY = "meta: {id: point, endian: le}\nseq:\n  - {id: x, type: u2}\n  - {id: name, type: strz, encoding: UTF-8}\n"
        private const val HANG = "meta: {id: hang}\nseq:\n  - {id: forever, type: nothing, repeat: until, repeat-until: 'false'}\ntypes:\n  nothing: {}\n"
        private val schemas = listOf(
            Schema("p", Schema.PROTOBUF, "demo", "demo.proto", listOf("demo.proto")),
            Schema("k", Schema.KAITAI, "point", "point.ksy", listOf("point.ksy")),
            Schema("h", Schema.KAITAI, "hang", "hang.ksy", listOf("hang.ksy")),
            Schema("b", Schema.PROTOBUF, "bad", "bad.proto", listOf("bad.proto")),
        )
        private val files = mapOf("demo.proto" to PROTO, "point.ksy" to KSY, "hang.ksy" to HANG, "bad.proto" to "message {")
    }

    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    @Test fun theRealCodecFromKotlin() = runBlocking {
        val info = codec.setSchemas(schemas) { _, file -> files.getValue(file) }
        assertEquals(listOf(true, true, true, false), info.map { it.ok })
        assertEquals(listOf("demo.Status"), info[0].types)
        assertTrue(info[3].error, info[3].error!!.contains("bad.proto") && !info[3].error!!.contains('/'))
        codec.setRules(listOf(Rule("r", "status", topic = "demo/+", transforms = listOf(Transform("gunzip")),
            decoder = Decoder("protobuf", "p", "demo.Status"), nested = listOf(Nested("extra", decoder = Decoder("json"))))))

        val body = Body("protobuf", """{"id":"18446744073709551615","volt":"NaN","extra":"eyJyc3NpIjotNzB9","mode":"ON"}""", "p", "demo.Status")
        val message = (codec.encode(body) as Encoded.Ok).payload
        val result = codec.decode("demo/a", "c", gzip(message), null)
        assertEquals(listOf(true, "status", "protobuf", 1), listOf(result.ok, result.ruleName, result.format, result.mainBuffer))
        assertArrayEquals(message, result.buffers[1])
        val fields = result.root!!.children!!.associateBy { it.name }
        assertEquals("18446744073709551615", fields.getValue("id").value!!.jsonPrimitive.content)
        assertEquals("NaN", fields.getValue("volt").value!!.jsonPrimitive.content)
        assertEquals(1.0, fields.getValue("mode").enumNumber)
        assertEquals(-70, fields.getValue("extra").children!!.single().value!!.jsonPrimitive.content.toInt())

        val point = codec.decode("x", "c", byteArrayOf(5, 0, 104, 105, 0), Step(decoder = Decoder("kaitai", "k")))
        assertEquals(listOf(0, 2), point.root!!.children!![0].range)
        assertEquals("hi", point.root!!.children!![1].value!!.jsonPrimitive.content)

        val items = listOf(Codec.Item(7, "demo/a", gzip(message)), Codec.Item(8, "other", "41".toByteArray()))
        assertEquals("41", codec.summaries("c", items)[8])
        assertEquals(listOf(1.0, null), codec.extract("c", "mode", items))
        assertEquals("Battery level", codec.describeType("p", "demo.Status")[0].comment)
        assertTrue("\"volt\"" in codec.exampleJson("p", "demo.Status"))
        assertEquals(listOf("OFF", "ON"), codec.describeType("p", "demo.Status")[3].enumValues)
        val first = String((codec.encode(Body("text", "{{counter}} {{uuid}}")) as Encoded.Ok).payload)
        assertTrue(first, first.matches(Regex("1 [0-9a-f-]{36}")))
        assertTrue((codec.encode(Body("hex", "zz")) as Encoded.Bad).error.startsWith("Not hexadecimal"))
        assertEquals(JsonNull, codec.decode("x", "c", "null".toByteArray(), null).root!!.value ?: JsonNull)

        val big = ByteArray(1 shl 20) { (it * 31).toByte() }
        assertArrayEquals(big, codec.decode("x", "c", gzip(big), Step(listOf(Transform("gunzip")), Decoder("hex"))).buffers[1])

        // The watchdog, with a schema that never ends: everything is loaded again.
        val stuck = codec.decode("x", "c", byteArrayOf(1), Step(decoder = Decoder("kaitai", "h")))
        assertEquals("#${R.string.codec_too_long}", stuck.error)
        assertEquals(true, codec.decode("demo/a", "c", gzip(message), null).ok)
        assertEquals("2", String((codec.encode(Body("text", "{{counter}}")) as Encoded.Ok).payload))
    }
}

package org.lizardapps.mqtt

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.codec.JsCodec
import kotlin.random.Random

/** The codec in the real sandbox of a phone. Run with `connectedDebugAndroidTest`. */
class CodecDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val codec = JsCodec(context)

    @After fun close() = codec.close()

    private val files = mapOf(
        "demo.proto" to "syntax = \"proto3\"; package demo; message Status { uint32 id = 1; }",
        "point.ksy" to "meta: {id: point, endian: le}\nseq:\n  - {id: x, type: u2}\n",
        "hang.ksy" to "meta: {id: hang}\nseq:\n  - {id: forever, type: nothing, repeat: until, repeat-until: 'false'}\ntypes:\n  nothing: {}\n",
    )

    private suspend fun load() = codec.setSchemas(
        listOf(
            Schema("p", Schema.PROTOBUF, "demo", "demo.proto", listOf("demo.proto")),
            Schema("k", Schema.KAITAI, "point", "point.ksy", listOf("point.ksy")),
            Schema("h", Schema.KAITAI, "hang", "hang.ksy", listOf("hang.ksy")),
        ),
    ) { _, file -> files.getValue(file) }

    private suspend fun decode(payload: ByteArray, decoder: Decoder) = codec.decode("t", "c", payload, Step(decoder = decoder))

    @Test fun protobufAndKaitai() = runBlocking {
        assertEquals(listOf(true, true, true), load().map { it.ok })
        val message = codec.encode(Body("protobuf", "{\"id\": 7}", "p", "demo.Status")) as Encoded.Ok
        assertEquals("id: 7", decode(message.payload, Decoder("protobuf", "p", "demo.Status")).summary)
        assertEquals("x: 5", decode(byteArrayOf(5, 0), Decoder("kaitai", "k")).summary)
    }

    @Test fun anEndlessSchemaIsStoppedAndTheRestGoesOn() = runBlocking {
        load()
        val stuck = decode(byteArrayOf(1), Decoder("kaitai", "h"))
        // Whichever comes first on this phone: the watchdog or the limit of memory, which takes the whole sandbox with it.
        assertTrue(stuck.error, stuck.error in listOf(R.string.codec_too_long, R.string.codec_no_memory).map(context::getString))
        assertEquals("x: 5", decode(byteArrayOf(5, 0), Decoder("kaitai", "k")).summary)
    }

    @Test fun itOpensAgainRightAfterClosing() = runBlocking {
        repeat(10) {
            JsCodec(context).use { again -> assertEquals("41", again.decode("t", "c", "41".toByteArray(), null).summary) }
        }
    }

    @Test fun oneMegabyte() = runBlocking {
        val payload = Random(1).nextBytes(1 shl 20)
        val result = codec.decode("t", "c", payload, Step(listOf(Transform("skip", 1)), Decoder("hex")))
        assertEquals(true, result.ok)
        assertArrayEquals(payload.copyOfRange(1, payload.size), result.buffers[1])
    }
}

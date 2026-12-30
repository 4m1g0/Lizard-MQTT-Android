package org.lizardapps.mqtt

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.lizardapps.mqtt.ui.ByteDiff
import org.lizardapps.mqtt.ui.DiffLine
import org.lizardapps.mqtt.ui.aroundChanges
import org.lizardapps.mqtt.ui.asText
import org.lizardapps.mqtt.ui.base64String
import org.lizardapps.mqtt.ui.copyValue
import org.lizardapps.mqtt.ui.deepestFieldAt
import org.lizardapps.mqtt.ui.diffBytes
import org.lizardapps.mqtt.ui.diffLines
import org.lizardapps.mqtt.ui.diffTrees
import org.lizardapps.mqtt.ui.fieldRows
import org.lizardapps.mqtt.ui.hexString
import org.lizardapps.mqtt.ui.inRanges
import org.lizardapps.mqtt.ui.inspect
import org.lizardapps.mqtt.ui.nodeToJson
import org.lizardapps.mqtt.ui.pathChain
import org.lizardapps.mqtt.ui.publisherBody
import org.lizardapps.mqtt.ui.rowsOfRange
import org.lizardapps.mqtt.ui.textChunks
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The vectors of tests/ui-message.test.ts of the desktop version. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MessageLogicTest {
    private fun node(path: String, range: List<Int>? = null, kind: String = "number", value: Any? = 1, buffer: Int = 0, children: List<Field>? = null) = Field(
        path.substringAfterLast('.'), path, "t", kind,
        when (value) { is Int -> JsonPrimitive(value); is String -> JsonPrimitive(value); else -> null }, range = range, buffer = buffer, children = children,
    )
    private val tree = node("", listOf(0, 10), "object", children = listOf(
        node("a", listOf(0, 2)), node("data", listOf(2, 10), "bytes", "ff", children = listOf(node("data.x", listOf(0, 4), buffer = 1))),
    ))
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test fun rowsOfARange() {
        assertEquals(0..0, rowsOfRange(0, 16, 16)); assertEquals(0..1, rowsOfRange(15, 17, 16)); assertEquals(2..2, rowsOfRange(32, 32, 16)); assertEquals(1..1, rowsOfRange(8, 9, 8))
    }

    @Test fun inspector() {
        fun values(b: ByteArray, at: Int = 0) = inspect(b, at).associate { it.label to (it.le to it.be) }
        val v = values(bytes(0xfe, 0xff, 0xff, 0xff))
        assertEquals("-2", v["i8"]!!.first); assertNull(v["i8"]!!.second); assertEquals("11111110", v["binary"]!!.first)
        assertEquals("65534" to "65279", v["u16"]); assertEquals("-2" to "-16777217", v["i32"]); assertNull(v["u64"])
        assertEquals("1", values(bytes(0x3f, 0x80, 0, 0))["float32"]!!.second)
        assertEquals("1", values(bytes(0x3f, 0xf0, 0, 0, 0, 0, 0, 0))["float64"]!!.second)
        assertEquals("18446744073709551615", values(bytes(0, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff), 1)["u64"]!!.first)
        assertEquals("2023-11-14T22:13:20.000Z" to "—", values(bytes(0x00, 0xf1, 0x53, 0x65))["time (u32)"])
        assertTrue(inspect(ByteArray(2), 2).isEmpty())
    }

    @Test fun byteDifference() {
        val diff = diffBytes(bytes(1, 2, 3, 4), bytes(1, 9, 9, 4, 5))
        assertEquals(ByteDiff(listOf(1..2, 4..4), 2, 1, 0), diff)
        assertEquals(listOf(1, 2, 4), (0..5).filter { inRanges(diff.ranges, it) })
        assertEquals(1, diffBytes(bytes(1, 2), bytes(1)).removed)
    }

    @Test fun textForms() {
        assertEquals("00 ff 10", hexString(bytes(0, 255, 16))); assertEquals("aGk=", base64String(bytes(104, 105)))
        assertEquals("h\n", asText(bytes(104, 10))); assertNull(asText(bytes(0xff))); assertNull(asText(bytes(1)))
    }

    @Test fun fieldsAtBytesAndRows() {
        assertEquals("a", deepestFieldAt(tree, 0, 1)?.path); assertEquals("data", deepestFieldAt(tree, 0, 5)?.path)
        assertEquals("data.x", deepestFieldAt(tree, 1, 3)?.path); assertNull(deepestFieldAt(tree, 1, 4))
        assertEquals(listOf("", "data", "data.x"), pathChain(tree, "data.x").map { it.path })
        fun paths(toggled: Map<String, Boolean>, filter: String = "") = fieldRows(tree, toggled, filter).map { it.node.path }
        assertEquals(listOf("", "a", "data", "data.x"), paths(emptyMap()))
        assertEquals(listOf("", "a", "data"), paths(mapOf("data" to false)))
        assertEquals(listOf("", "data", "data.x"), paths(mapOf("" to false), "X"))
    }

    @Test fun bigTrees() {
        val root = node("", kind = "array", value = null, children = List(50_000) { node("[$it]") })
        assertEquals(1, fieldRows(root, mapOf("" to false), "").size); assertEquals(50_001, fieldRows(root, emptyMap(), "").size)
    }

    @Test fun differences() {
        fun obj(vararg values: Pair<String, Int>) = node("", kind = "object", value = null, children = values.map { node(it.first, value = it.second) })
        assertEquals(listOf(DiffLine('~', "b: 2 → 3"), DiffLine('+', "c: 4"), DiffLine('-', "a: 1")), diffTrees(obj("a" to 1, "b" to 2), obj("b" to 3, "c" to 4)))
        val lines = diffLines("a\nb\nc\nd", "a\nc\nx\nd")
        assertEquals(listOf(" a", "-b", " c", "+x", " d"), lines.map { "${it.type}${it.text}" })
        val long = List(20) { "$it" }.joinToString("\n")
        assertEquals(listOf("8", "9", "10", "10!", "11", "12"), aroundChanges(diffLines(long, long.replace("\n10\n", "\n10!\n"))).map { it.text })
    }

    @Test fun jsonOfTheTree() {
        val raw = node("", kind = "object", value = null, children = listOf(node("raw", kind = "bytes", value = "0a")))
        assertEquals("""{"raw":"hex:0a"}""", nodeToJson(raw).toString())
        val decoded = node("raw", kind = "bytes", value = "0801", children = listOf(node("raw.id")))
        assertEquals("\"hex:0801\"", nodeToJson(decoded).toString())
        assertEquals("{\n  \"id\": 1\n}", copyValue(decoded))
    }

    @Test fun chunksLoseNothing() {
        val text = "x".repeat(9000) + "\n" + "y\n".repeat(3000)
        assertEquals(text, textChunks(text).joinToString("")); assertTrue(textChunks(text).all { it.length <= 4000 })
    }

    @Test fun whatThePublisherGets() = runBlocking {
        val hub = FakeHub(true)
        suspend fun body(b: ByteArray) = publisherBody(hub, b, null, null).let { it.format to it.text }
        assertEquals("json" to "{\"a\": 1}", body("{\"a\": 1}".toByteArray()))
        assertEquals("text" to "on", body("on".toByteArray()))
        assertEquals("hex" to "00 01", body(bytes(0, 1)))
        assertEquals("hex" to "7b 7b 78 7d 7d", body("{{x}}".toByteArray()))
        // Protobuf as JSON only if encoding it gives the same bytes: FakeHub encodes a text as its own bytes.
        val step = Step(decoder = Decoder("protobuf", "s1", "Status"))
        val tree = node("", kind = "object", value = null, children = listOf(node("a")))
        assertEquals("protobuf", publisherBody(hub, "{\n  \"a\": 1\n}".toByteArray(), step, tree).format)
        assertEquals("hex", publisherBody(hub, bytes(8, 1), step, tree).format)
    }
}

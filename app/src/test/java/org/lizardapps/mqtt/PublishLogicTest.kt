package org.lizardapps.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.ui.HISTORY_SIZE
import org.lizardapps.mqtt.ui.Insertion
import org.lizardapps.mqtt.ui.PropertyError
import org.lizardapps.mqtt.ui.PropertyFields
import org.lizardapps.mqtt.ui.SentEntry
import org.lizardapps.mqtt.ui.Values
import org.lizardapps.mqtt.ui.addToHistory
import org.lizardapps.mqtt.ui.collectTopics
import org.lizardapps.mqtt.ui.formatJson
import org.lizardapps.mqtt.ui.insertField
import org.lizardapps.mqtt.ui.parseProperties
import org.lizardapps.mqtt.ui.resolvePlaceholders
import org.lizardapps.mqtt.ui.withoutCounter

class PublishLogicTest {
    private val values = Values("ID", 1_700_000_123_456)
    private fun field(name: String, type: String = "uint32", repeated: Boolean = false, mapKey: String? = null, enums: List<String>? = null, message: String? = null) =
        ProtoField(name, 1, type, repeated, false, mapKey, null, enums, message)
    private fun inserted(text: String, vararg chain: ProtoField) = (insertField(text, chain.toList()) as Insertion.Ok).text

    @Test fun placeholders() {
        assertEquals("n/ID/1700000123/1700000123456/ID", resolvePlaceholders("n/{{uuid}}/{{timestamp}}/{{timestampMs}}/{{uuid}}", values))
        assertEquals("a/{{counter}}", resolvePlaceholders("a/{{counter}}", values))
        assertEquals("0 {{iso}} 0", withoutCounter(Body("text", "{{counter}} {{iso}} {{counter}}")).text)
    }

    @Test fun formatsJsonAsWritten() {
        assertEquals(
            "{\n  \"a\": 18446744073709551615,\n  \"t\": {{timestamp}},\n  \"s\": \"{{uuid}} 1\",\n  \"f\": 1.50\n}",
            formatJson("""{"a":18446744073709551615,"t":{{timestamp}},"s":"{{uuid}} 1","f":1.50}"""),
        )
        assertEquals("[\n  {},\n  [],\n  null\n]", formatJson("[{},[ ],null]"))
        for (bad in listOf("{1: 2}", "{\"a\":abc}", "[1,]", "\"a", "1 2", "")) assertThrows(bad, IllegalArgumentException::class.java) { formatJson(bad) }
        val long = "\"" + "x".repeat(200_000) + "\""
        assertEquals(long, formatJson(long))
    }

    @Test fun insertsFields() {
        assertEquals("{\n  \"id\": 9007199254740993,\n  \"mode\": \"OFF\"\n}", inserted("""{"id":9007199254740993}""", field("mode", enums = listOf("OFF", "ON"))))
        assertEquals("{\n  \"list\": [\n    {\n      \"name\": \"\"\n    }\n  ]\n}", inserted("", field("list", repeated = true, message = "P"), field("name", "string")))
        assertEquals("{\n  \"m\": {\n    \"key\": {\n      \"on\": false\n    }\n  }\n}", inserted("{}", field("m", mapKey = "string", message = "P"), field("on", "bool")))
        assertTrue(insertField("""{"a":5}""", listOf(field("a"))) is Insertion.Present)
        assertTrue(insertField("""{"a":""", listOf(field("b"))) === Insertion.NotJson)
        assertTrue(insertField("""{"a":5}""", listOf(field("a", message = "P"), field("b"))) is Insertion.NotObject)
    }

    @Test fun properties() {
        assertEquals("0a1b", parseProperties(PropertyFields(correlationData = "0x0A 1b"), values).properties?.correlationData)
        assertEquals(PropertyError.CORRELATION, parseProperties(PropertyFields(correlationData = "abc"), values).error)
        assertEquals(PropertyError.EXPIRY, parseProperties(PropertyFields(expiry = "-1"), values).error)
        assertNull(parseProperties(PropertyFields(), values).properties)
    }

    @Test fun history() {
        fun entry(time: Long, text: String = "x") = SentEntry(time, "c", "t", 0, false, Body("text", text))
        var history = emptyList<SentEntry>()
        for (i in 0..HISTORY_SIZE) history = addToHistory(history, entry(i.toLong()))
        assertEquals(HISTORY_SIZE, history.size)
        assertEquals(HISTORY_SIZE.toLong(), history[0].time)
        assertSame(history, addToHistory(history, entry(99, "x".repeat(10_001))))
    }

    @Test fun suggestions() {
        val session = Session()
        session.add(listOf("a/cmnd/x", "a/stat/x", "b").mapIndexed { i, t -> Message(i + 1L, t, 0, false, 0, false, false, ByteArray(0)) }, 10, 100)
        assertEquals(listOf("a/cmnd/x"), collectTopics(session.root, "CMND"))
        assertEquals(listOf("a/cmnd/x", "a/stat/x"), collectTopics(session.root, "a/+/x"))
        assertEquals(2, collectTopics(session.root, "", 2).size)
    }
}

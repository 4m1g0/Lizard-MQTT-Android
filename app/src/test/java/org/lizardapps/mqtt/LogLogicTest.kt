package org.lizardapps.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.ui.Direction
import org.lizardapps.mqtt.ui.FilteredLog
import org.lizardapps.mqtt.ui.LogFilter
import org.lizardapps.mqtt.ui.formatDelta
import org.lizardapps.mqtt.ui.rate
import org.lizardapps.mqtt.ui.wrongTopicFilter

class LogLogicTest {
    private fun message(id: Long, topic: String = "a/b", out: Boolean = false, retain: Boolean = false, size: Int = 10) =
        Message(id, topic, id * 1000, out, 0, retain, false, "value $id".padEnd(size).toByteArray())
    private fun FilteredLog.ids() = rows.map { it.id }

    @Test fun addsOnlyTheNewAndDropsTheDiscarded() {
        val messages = mutableListOf(message(1, "a/x"), message(2, "b/x"), message(3, "a/y"))
        val log = FilteredLog(LogFilter("a/+"))
        log.update(messages)
        assertEquals(listOf(1L, 3L), log.ids())
        messages += listOf(message(4, "a/z"), message(5, "b/y"))
        messages.subList(0, 2).clear()
        log.update(messages)
        assertEquals(listOf(3L, 4L), log.ids())
        assertEquals(20L, log.bytes)
        assertTrue(log.take(messages).isEmpty())
    }

    @Test fun emptiesWhenClearedAndGoesOn() {
        val log = FilteredLog(LogFilter())
        log.update(listOf(message(1), message(2)))
        log.update(emptyList())
        assertEquals(emptyList<Long>(), log.ids())
        assertEquals(0L, log.bytes)
        log.update(listOf(message(3)))
        assertEquals(listOf(3L), log.ids())
    }

    @Test fun combinesFilters() {
        val log = FilteredLog(LogFilter(direction = Direction.IN, text = "VALUE", hideRetained = true))
        log.update(listOf(message(1), message(2, out = true), message(3, retain = true), Message(4, "t", 0, false, 0, false, false, ByteArray(3))))
        assertEquals(listOf(1L), log.ids())
    }

    @Test fun filtersBySize() {
        val log = FilteredLog(LogFilter(minSize = 10, maxSize = 20))
        log.update(listOf(message(1, size = 9), message(2, size = 10), message(3, size = 20), message(4, size = 21)))
        assertEquals(listOf(2L, 3L), log.ids())
    }

    @Test fun rateDeltaAndWrongFilters() {
        assertEquals(0.2, rate(listOf(message(1), message(95), message(99)), 100_000), 1e-9)
        assertEquals("+999 ms", formatDelta(999)); assertEquals("+1.50 s", formatDelta(1500)); assertEquals("+2 min", formatDelta(150_000))
        assertTrue(wrongTopicFilter("a/#/b")); assertFalse(wrongTopicFilter("a/#")); assertFalse(wrongTopicFilter("abc"))
    }
}

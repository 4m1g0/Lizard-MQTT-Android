package org.lizardapps.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    private fun message(id: Long, topic: String, size: Int) = Message(id, topic, id, false, 0, false, false, ByteArray(size))

    @Test fun whatIsDiscardedLeavesTheMemory() {
        val session = Session()
        session.add((1L..100).map { message(it, "t/$it", 100_000) }, 1000, 1_000_000)
        assertEquals(10, session.messages.size)
        val held = (1..100).sumOf { session.find("t/$it")!!.last!!.payload.size }
        assertEquals(10 * 100_000 + 90 * 256, held)
        assertTrue(session.find("t/1")!!.cut)
        assertFalse(session.find("t/100")!!.cut)
        assertEquals(1L, session.find("t/1")!!.count)
        session.add(listOf(message(101, "t/1", 5)), 1000, 2_000_000)
        assertFalse(session.find("t/1")!!.cut)
        assertEquals(5, session.find("t/1")!!.last!!.payload.size)
    }
}

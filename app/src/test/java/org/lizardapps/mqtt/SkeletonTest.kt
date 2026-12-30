package org.lizardapps.mqtt

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkeletonTest : ScreenTest() {
    @Test fun picture() { show { Button({}) { Text("Hello") } }; picture("skeleton") }

    @Test fun topics() {
        assertTrue(topicMatches("a/+/c", "a/b/c")); assertTrue(topicMatches("a/#", "a")); assertFalse(topicMatches("#", "\$SYS/x")); assertFalse(topicMatches("a/+", "a/b/c"))
        assertTrue(validFilter("a/+/#")); assertFalse(validFilter("a/#/b")); assertFalse(validFilter("a+")); assertEquals("x/stat/cfg/1", answerTopic("x/cmnd/cfg/1"))
    }

    @Test fun limitsAndIds() {
        val s = Session()
        s.add((1L..10L).map { Message(it, "a/b", it, false, 0, false, false, ByteArray(10)) }, 4, 1000)
        assertEquals(listOf(7L, 8L, 9L, 10L), s.messages.map { it.id }); assertEquals(8L, s.get(8)?.id); assertEquals(null, s.get(3)); assertEquals(10L, s.find("a/b")?.count); assertEquals(40L, s.bytes)
    }
}

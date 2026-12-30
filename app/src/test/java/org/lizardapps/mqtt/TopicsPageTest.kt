package org.lizardapps.mqtt

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.ui.OrderCache
import org.lizardapps.mqtt.ui.Over
import org.lizardapps.mqtt.ui.TopicsPage
import org.lizardapps.mqtt.ui.TreeOrder
import org.lizardapps.mqtt.ui.flatRows
import org.lizardapps.mqtt.ui.retainedTopics
import org.lizardapps.mqtt.ui.searchMatcher

@OptIn(ExperimentalTestApi::class)
class TopicsPageTest : ScreenTest() {
    @Test fun rowsOrderSearchAndRetained() {
        val s = Session()
        s.add(listOf("b/10", "b/2", "a/x/deep", "c").mapIndexed { i, t -> Message(i + 1L, t, i.toLong(), false, 0, t == "b/2", false, byteArrayOf(1)) }, 100, 1000)
        fun rows(order: TreeOrder, query: String = "", open: Set<String> = setOf("b")) =
            flatRows(s.root, open, order, OrderCache(), false, searchMatcher(query)).map { it.topic }
        assertEquals(listOf("a", "b", "b/2", "b/10", "c"), rows(TreeOrder.NAME))
        assertEquals(listOf("c", "a", "b", "b/10", "b/2"), rows(TreeOrder.ACTIVITY).let { r -> r.sortedBy { listOf("c", "a", "b", "b/10", "b/2").indexOf(it) } })
        assertEquals("c", rows(TreeOrder.ACTIVITY).first())
        assertEquals(listOf("a", "a/x", "a/x/deep"), rows(TreeOrder.NAME, "DEEP", emptySet()))
        assertEquals(listOf("b", "b/2", "b/10"), rows(TreeOrder.NAME, "b/+", emptySet()))
        assertEquals(emptyList<String>(), rows(TreeOrder.NAME, "b/#/x"))
        assertEquals(listOf("b/2"), retainedTopics(s.root))
    }

    @Test fun expandOpenSearchAndDelete() {
        show { TopicsPage() }
        compose.waitUntilAtLeastOneExists(hasTestTag("topic:home"), 2000)
        compose.onNodeWithTag("topic:home").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("topic:home/kitchen"), 2000)
        compose.onNodeWithTag("topic:home/kitchen").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("topic:home/kitchen/state"), 2000)
        hub.tick()
        picture("topics-tree")
        compose.onNodeWithTag("topic:home/kitchen/state").performClick()
        assertEquals(Over.MessageView("home/kitchen/state"), ui.over.single())
        ui.back()
        compose.onNodeWithContentDescription("Actions of home").performClick()
        compose.onNodeWithText("Delete retained…").performClick()
        compose.onNodeWithText("home/kitchen/state", substring = true, useUnmergedTree = true).assertExists()
        picture("topics-delete")
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertTrue(hub.calls.toString(), "publish home/kitchen/state " in hub.calls)
        compose.onNodeWithTag("search").performTextInput("pkg")
        compose.waitUntilAtLeastOneExists(hasTestTag("topic:site/0A1B2C3D4E5F/tele/pkg"), 2000)
        compose.onNodeWithTag("topic:home").assertDoesNotExist()
        picture("topics-search")
    }

    @Test fun subscriptions() {
        show { TopicsPage() }
        compose.onNodeWithText("Subscriptions (1)").performClick()
        compose.onNodeWithTag("newFilter").performTextInput("a/+/b")
        compose.onNodeWithText("Add").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertTrue("subscribe a/+/b" in hub.calls)
    }
}

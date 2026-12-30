package org.lizardapps.mqtt

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextContains
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.ui.LogPage
import org.lizardapps.mqtt.ui.Over
import org.robolectric.annotation.Config

class LogScreenTest : ScreenTest() {
    private fun statistics(count: Int) = compose.onNodeWithTag("log_statistics").assertTextContains("$count msgs", substring = true)

    @Test fun showsFiltersAndOpens() {
        show { LogPage() }
        statistics(48)
        picture("log")
        ui.logFilter = "home/+/state"
        compose.waitForIdle()
        statistics(12)
        assertNull(ui.logFilter)
        picture("log_filtered")
        hub.tick(1)
        compose.waitForIdle()
        statistics(13)
        compose.onNodeWithText("Pause").performClick()
        hub.tick(1)
        compose.waitForIdle()
        statistics(13)
        compose.onNodeWithText("Resume").performClick()
        compose.waitForIdle()
        statistics(14)
        compose.onAllNodes(androidx.compose.ui.test.hasText("home/kitchen/state")).apply { get(fetchSemanticsNodes().lastIndex).performClick() }
        assertTrue(ui.over.single() is Over.MessageView)
        assertEquals("home/kitchen/state", (ui.over.single() as Over.MessageView).topic)
    }

    @Test fun textFilterWithoutMatches() {
        show { LogPage() }
        compose.onNodeWithTag("log_filters").performClick()
        compose.onNodeWithTag("log_text").performTextInput("nothing like this")
        compose.onNodeWithText("No message matches the filters").assertExists()
    }

    @Test @Config(fontScale = 1.3f, qualifiers = "ja-w400dp-h860dp-xhdpi") fun largeFontInJapanese() {
        show { LogPage() }
        compose.onNodeWithTag("log_filters").performClick()
        picture("log_large")
    }
}

package org.lizardapps.mqtt

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Test
import org.lizardapps.mqtt.ui.ChartPage
import org.lizardapps.mqtt.ui.Series
import org.robolectric.annotation.Config

class ChartScreenTest : ScreenTest() {
    private fun two() {
        ui.chart += Series("p1", "home/kitchen/temperature", "")
        ui.chart += Series("p1", "site/0A1B2C3D4E5F/tele/status", "battVolt")
    }
    private fun shown(text: String) = compose.waitUntil(5000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun empty() {
        show { ChartPage() }
        compose.onNodeWithText("Nothing to plot yet", substring = true).assertExists()
    }

    @Test fun drawsZoomsAndRemoves() {
        two()
        show { ChartPage() }
        shown("max 23")
        picture("chart")
        compose.onNodeWithTag("chart_plot").performTouchInput { click(center) }
        shown("cursor ")
        compose.onNodeWithTag("chart_plot").performTouchInput {
            down(0, center.copy(x = center.x - 40)); down(1, center.copy(x = center.x + 40))
            moveTo(0, center.copy(x = center.x - 200)); moveTo(1, center.copy(x = center.x + 200))
            up(0); up(1)
        }
        compose.onNodeWithText("Panels").performClick()
        compose.waitForIdle()
        assertEquals(2, compose.onAllNodesWithTag("chart_plot").fetchSemanticsNodes().size)
        picture("chart_zoomed_split")
        compose.onNodeWithContentDescription("Remove home/kitchen/temperature · value").performClick()
        assertEquals(1, ui.chart.size)
    }

    @Test @Config(fontScale = 1.3f, qualifiers = "w860dp-h400dp-xhdpi") fun landscapeWithLargeFont() {
        two()
        show { ChartPage() }
        shown("max 23")
        picture("chart_landscape")
    }
}

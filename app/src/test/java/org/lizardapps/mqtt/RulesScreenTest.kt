package org.lizardapps.mqtt

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Test
import org.lizardapps.mqtt.ui.Over
import org.lizardapps.mqtt.ui.RuleEditorScreen
import org.lizardapps.mqtt.ui.RulesScreen
import org.robolectric.annotation.Config

private const val TOPIC = "site/0A1B2C3D4E5F/tele/status"

class RulesScreenTest : ScreenTest() {
    private fun editor(over: Over.RuleEditor) { ui.open(over); show { RuleEditorScreen(over) } }

    @Test fun listMovesAndDeletes() {
        hub.settings.value = Settings(rules = hub.settings.value.rules + Rule("r2", "Everything", topic = "#", decoder = Decoder("kaitai", "gone")))
        show { RulesScreen() }
        picture("rules-list")
        compose.onNodeWithContentDescription("Options of Everything").performClick()
        compose.onNodeWithText("Move up").performClick()
        compose.waitForIdle()
        assertEquals(listOf("r2", "r1"), hub.settings.value.rules.map { it.id })
        compose.onNodeWithContentDescription("Enable Everything").performClick()
        compose.waitForIdle()
        assertEquals(false, hub.settings.value.rules[0].enabled)
        compose.onNodeWithContentDescription("Options of Everything").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf("r1"), hub.settings.value.rules.map { it.id })
    }

    @Test fun aNewRuleForATopicGoesFirst() {
        editor(Over.RuleEditor(topic = TOPIC, step = Step(decoder = Decoder("protobuf", "s1", "Status"))))
        compose.mainClock.advanceTimeBy(600)
        picture("rules-editor")
        compose.onNodeWithTag("preview").performScrollTo()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("field-battVolt").fetchSemanticsNodes().isNotEmpty() }
        picture("rules-preview")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals(listOf(TOPIC, "site/+/tele/status"), hub.settings.value.rules.map { it.topic })
        assertEquals(emptyList<Over>(), ui.over.toList())
    }

    @Test fun nestedStepsAndSavingOverTheRule() {
        editor(Over.RuleEditor("r1", TOPIC, nestedPath = "items[3].raw"))
        compose.onNodeWithTag("nested-path").performScrollTo()
        picture("rules-nested")
        compose.onNodeWithTag("nested-path").performTextReplacement("")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithTag("nested-path").performTextReplacement("items[*].raw")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("items[*].raw"), hub.settings.value.rules.single().nested.map { it.path })
    }

    @Test fun leavingWithChangesAsks() {
        editor(Over.RuleEditor("r1"))
        compose.onNodeWithTag("rule-name").performTextReplacement("Other")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Discard the changes?").assertExists()
        assertEquals(1, ui.over.size)
        compose.onNodeWithText("Discard").performClick()
        assertEquals(0, ui.over.size)
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 1.3f)
    fun narrowWithLargeFont() {
        editor(Over.RuleEditor("r1", nestedPath = "raw", topic = TOPIC))
        picture("rules-narrow")
    }
}

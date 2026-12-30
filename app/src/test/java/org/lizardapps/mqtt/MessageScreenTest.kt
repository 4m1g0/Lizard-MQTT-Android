package org.lizardapps.mqtt

import android.content.ClipboardManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Test
import org.lizardapps.mqtt.ui.MessageScreen
import org.lizardapps.mqtt.ui.Over
import org.lizardapps.mqtt.ui.Page
import org.robolectric.annotation.Config

private const val STATUS = "site/0A1B2C3D4E5F/tele/status"

class MessageScreenTest : ScreenTest() {
    private fun open(topic: String, id: Long? = null) {
        ui.open(Over.MessageView(topic, id))
        show { MessageScreen(Over.MessageView(topic, id)) }
    }
    private fun await(tag: String) = compose.waitUntil(5000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun awaitText(text: String) = compose.waitUntil(5000) { compose.onAllNodesWithText(text, true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun fieldsAndBytesAreLinked() {
        open(STATUS)
        await("field-battVolt")
        picture("message-fields")
        compose.onNodeWithTag("field-power.rail").performClick()
        await("hex-strip")
        picture("message-field")
        compose.onNodeWithText("Show in bytes").performClick()
        await("inspector")
        picture("message-bytes")
        // The second byte of the first row belongs to battVolt: after 8 characters of offset, 3 for each byte.
        compose.onNodeWithTag("hex-0").performTouchInput {
            val char = 7.2f * density
            click(Offset(8 * density + char * 11.5f, centerY))
        }
        await("picked-field")
        compose.onNodeWithText("battVolt =", true).assertIsDisplayed()
        compose.onNodeWithText("Go to field").performClick()
        await("field-detail")
    }

    @Test fun followsOrStaysAndMovesBetweenMessages() {
        open("home/kitchen/temperature")
        awaitText("Following")
        val session = hub.session("p1")
        val first = session.find("home/kitchen/temperature")!!.last!!
        compose.onNodeWithContentDescription("Previous message").performClick()
        awaitText("Paused on this one")
        hub.tick(1)
        compose.waitForIdle()
        compose.onNodeWithText("Paused", true).assertIsDisplayed()
        compose.onNodeWithTag("follow").performClick()
        awaitText("Following")
        assertEquals(true, first.id < session.find("home/kitchen/temperature")!!.last!!.id)
    }

    @Test fun differenceAndHistory() {
        open(STATUS)
        await("field-battVolt")
        compose.onNodeWithText("Difference").performClick()
        await("diff")
        awaitText("battVolt: ")
        picture("message-diff")
        compose.onNodeWithText("History").performClick()
        await("history")
        awaitText("mode: SLEEP")
        picture("message-history")
    }

    @Test fun textOfJsonAndCopyToPublisher() {
        open("home/kitchen/state")
        await("text")
        compose.onAllNodesWithText("Fields").assertCountEquals(0)
        picture("message-text")
        compose.onNodeWithContentDescription("Message actions").performClick()
        compose.onNodeWithText("Copy as hex").performClick()
        val clip = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text
        assertEquals("7b 22", clip.take(5).toString())
        compose.onNodeWithContentDescription("Message actions").performClick()
        compose.onNodeWithText("Copy to the publisher").performClick()
        compose.waitUntil(5000) { ui.page == Page.PUBLISH }
        assertEquals("json", ui.draft?.body?.format)
    }

    @Test fun decodeAsOpensTheRule() {
        open(STATUS)
        await("field-raw")
        compose.onNodeWithTag("field-raw").performClick()
        compose.onNodeWithText("Decode as…").performClick()
        assertEquals(Over.RuleEditor("r1", STATUS, null, "raw"), ui.over.last())
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 1.3f)
    fun largeFont() {
        hub.settings.value = Settings()
        open("site/0A1B2C3D4E5F/tele/pkg")
        await("hex")
        compose.onNodeWithTag("hex-0").performTouchInput { click(Offset(width * 0.3f, centerY)) }
        await("inspector")
        picture("message-large-font")
    }

    @Test @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun landscape() {
        open(STATUS)
        await("field-battVolt")
        compose.onNodeWithTag("field-battVolt").performClick()
        await("hex-strip")
        picture("message-landscape")
    }
}

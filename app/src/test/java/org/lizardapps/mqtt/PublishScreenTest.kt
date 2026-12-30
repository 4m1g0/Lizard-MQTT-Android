package org.lizardapps.mqtt

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.ui.Draft
import org.lizardapps.mqtt.ui.PublishPage
import org.lizardapps.mqtt.ui.PublishState
import org.robolectric.annotation.Config

class PublishScreenTest : ScreenTest() {
    private fun sends() = hub.calls.filter { it.startsWith("publish ") }

    @Test fun publishesToTheNamedBroker() {
        show { PublishPage() }
        compose.onNodeWithText("Publish to Home broker").assertIsEnabled()
        compose.onNodeWithTag("publish_topic").performTextInput("n/{{uuid}}")
        compose.onNodeWithTag("publish_body").performTextInput("{{uuid}}")
        compose.onNodeWithTag("publish_send").performClick()
        compose.waitForIdle()
        val (_, topic, hex) = sends().single().split(" ")
        assertEquals(topic.removePrefix("n/"), hex.hexToByteArray().decodeToString())
        assertEquals("n/{{uuid}}", PublishState.of(ui).history!!.first().topic)
        picture("publish_sent")
    }

    @Test fun cannotSendWhenNotConnected() {
        ui.profileId = "p2"
        show { PublishPage() }
        compose.onNodeWithText("Publish to Staging").assertIsNotEnabled()
        compose.onNodeWithText("Staging is not connected").assertExists()
    }

    @Test fun takesTheDraftAndWaitsForTheAnswer() {
        ui.draft = Draft("site/x/cmnd/cfg", 1, false, Body("hex", "0a 1b"), "site/x/stat/cfg")
        show { PublishPage() }
        compose.waitForIdle()
        assertNull(ui.draft)
        compose.onNodeWithTag("publish_wait").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("request site/x/cmnd/cfg site/x/stat/cfg" in hub.calls)
        compose.onNodeWithText("Open the answer").performScrollTo()
        picture("publish_answer")
    }

    @Test fun repeatsAndStops() {
        ui.draft = Draft("a/b", body = Body("text", "n={{counter}}"))
        show { PublishPage() }
        compose.onNodeWithText("Repeat").performScrollTo().performClick()
        compose.onNodeWithTag("publish_repeat").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("repeat a/b 1000 0" in hub.calls)
        picture("publish_repeating")
        compose.onNodeWithText("Stop").performClick()
        assertTrue(hub.repeats.value.isEmpty())
    }

    @Test fun protobufAndTemplates() {
        ui.draft = Draft("a/b", body = Body("protobuf", "", "s1", "Status"))
        show { PublishPage() }
        compose.onNodeWithText("Insert example").performScrollTo().performClick()
        compose.onNodeWithText("Fields of Status").performScrollTo().performClick()
        compose.onNodeWithText("power").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(PublishState.of(ui).body.text.contains("\"power\": {}"))
        picture("publish_proto")
        compose.onNodeWithText("Templates").performScrollTo().performClick()
        compose.onNodeWithTag("publish_template_name").performScrollTo().performTextInput("status")
        compose.onNodeWithTag("publish_template_save").performClick()
        compose.waitForIdle()
        assertEquals("Status", hub.settings.value.templates.single().body.typeName)
    }

    @Test fun emptyRetainedWarns() {
        ui.draft = Draft("a/b", retain = true, body = Body("text", ""))
        show { PublishPage() }
        compose.waitUntil(3000) { compose.onAllNodes(hasText("deletes the retained", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test @Config(qualifiers = "w860dp-h400dp-xhdpi") fun landscape() {
        ui.draft = Draft("site/0A1B2C3D4E5F/cmnd/cfg", body = Body("json", """{"power":"ON"}"""))
        show { PublishPage() }
        picture("publish_landscape")
    }

    @Test @Config(fontScale = 1.3f, qualifiers = "es-w400dp-h860dp-xhdpi") fun largeFontInSpanish() {
        ui.draft = Draft("site/0A1B2C3D4E5F/cmnd/cfg", retain = true, body = Body("json", """{"power":"ON"}"""))
        show { PublishPage() }
        compose.mainClock.advanceTimeBy(500)
        picture("publish_large")
    }
}

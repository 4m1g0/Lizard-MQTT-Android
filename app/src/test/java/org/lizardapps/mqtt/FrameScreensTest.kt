package org.lizardapps.mqtt

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.ui.ConnectionEditorScreen
import org.lizardapps.mqtt.ui.ConnectionForm
import org.lizardapps.mqtt.ui.MainScreen
import org.lizardapps.mqtt.ui.OptionsScreen
import org.lizardapps.mqtt.ui.Over
import org.lizardapps.mqtt.ui.Page
import org.lizardapps.mqtt.ui.SchemasScreen
import org.lizardapps.mqtt.ui.fromUrl
import org.lizardapps.mqtt.ui.preview
import org.robolectric.annotation.Config

class FrameScreensTest : ScreenTest() {
    @Test fun main() {
        compose.setContent { MainScreen(hub, ui) }
        compose.onNodeWithText("Home broker", substring = true).assertIsDisplayed()
        picture("frame-main")
        compose.onNodeWithText("Disconnect").performClick()
        compose.waitForIdle()
        assertTrue("disconnect p1" in hub.calls)
        compose.onNodeWithTag("connections").performClick()
        compose.onNodeWithText("Staging").assertIsDisplayed()
        picture("frame-main-after")
        compose.onNodeWithText("Staging").performClick()
        compose.onNodeWithTag("error").assertIsDisplayed()
        assertEquals("p2", ui.profileId)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Schemas").performClick()
        assertEquals(Over.Schemas, ui.over.single())
        compose.waitForIdle()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertTrue(ui.over.isEmpty())
        compose.onNodeWithTag("page-LOG").performClick()
        assertEquals(Page.LOG, ui.page)
    }

    @Test @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun wide() {
        compose.setContent { MainScreen(hub, ui) }
        ui.open(Over.MessageView("home/kitchen/state"))
        picture("frame-wide")
        compose.onNodeWithTag("topics").assertIsDisplayed()
    }

    @Test fun editorValidatesAndSaves() {
        show { ConnectionEditorScreen(null) }
        compose.onNodeWithText("Save and connect").performScrollTo().performClick()
        compose.onNodeWithText("Write only the host, without spaces or slashes").performScrollTo().assertIsDisplayed()
        assertTrue(hub.calls.isEmpty())
        compose.onNodeWithTag("host").performTextInput("mqtts://me:secret@broker.example.test:9999")
        compose.onNodeWithText("broker.example.test").assertIsDisplayed()
        compose.onNodeWithText("9999").assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Discard changes?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Save and connect").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("saveProfile", "connect new"), hub.calls)
    }

    @Test fun editorPicture() {
        show { ConnectionEditorScreen("p2") }
        picture("frame-editor")
        compose.onNodeWithText("TLS").performScrollTo().performClick()
        compose.onNodeWithText("you will see its fingerprint", substring = true).performScrollTo()
        compose.onNodeWithText("Last will").performScrollTo().performClick()
        compose.onNodeWithText("Send a last will").performScrollTo()
        picture("frame-editor-tls")
    }

    @Test @Config(qualifiers = "es-w360dp-h740dp-xhdpi", fontScale = 1.3f)
    fun editorSpanishLarge() {
        show { ConnectionEditorScreen("p2") }
        picture("frame-editor-es")
    }

    private val print = List(32) { "%02X".format(it * 7) }.joinToString(":")

    private fun ask(changed: Boolean) {
        val certificate = ServerCertificate(print, "CN=broker.example.test", "CN=My own CA", 1_798_000_000_000, 1_829_000_000_000, changed)
        hub.status.value += "p2" to Status(Link.DISCONNECTED, "not accepted", certificate = certificate)
        compose.setContent { MainScreen(hub, ui) }
        compose.onNodeWithText(print).assertIsDisplayed()
        val file = java.io.File("build/pictures/frame-certificate${if (changed) "-changed" else ""}.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun trustsACertificate() {
        ask(false)
        compose.onNodeWithText("Trust and connect").performClick()
        compose.waitForIdle()
        assertEquals(listOf("trust p2 $print"), hub.calls)
        compose.onNodeWithText(print).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "es-w360dp-h740dp-xhdpi")
    fun refusesACertificateThatChanged() {
        ask(true)
        compose.onNodeWithText("El certificado ha cambiado").assertIsDisplayed()
        compose.onNodeWithText("Cancelar").performClick()
        compose.waitForIdle()
        assertEquals(listOf("disconnect p2"), hub.calls)
        compose.onNodeWithText(print).assertDoesNotExist()
    }

    @Test fun options() {
        show { OptionsScreen() }
        compose.onNodeWithTag("maxMessages").performTextReplacement("50")
        compose.onNodeWithText("A number from 100 to 1000000").assertIsDisplayed()
        compose.onNodeWithTag("maxMessages").performTextReplacement("5000")
        compose.onNodeWithText("Apply limits").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(5000, hub.settings.value.maxMessages)
        picture("frame-options")
    }

    @Test fun schemas() {
        show { SchemasScreen() }
        compose.onNodeWithText("Status").assertDoesNotExist()
        compose.onNodeWithText("gateway").performClick()
        compose.onNodeWithText("Status").performClick()
        compose.onNodeWithText("3  power: PowerStatus").assertIsDisplayed()
        picture("frame-schemas")
        compose.onNodeWithContentDescription("Remove gateway").performClick()
        compose.onNodeWithText("Gateway status", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("Remove")[0].performClick()
        compose.waitForIdle()
        assertTrue("removeSchema s1" in hub.calls)
    }

    @Test fun welcome() {
        val empty = FakeHub(empty = true)
        compose.setContent { MainScreen(empty, ui) }
        compose.onNodeWithText("Add a connection").assertIsDisplayed()
        picture("frame-welcome")
    }

    @Test fun urlsAndPreviews() {
        val form = ConnectionForm(Profile()).fromUrl("wss://u%40x:p%+w@[::1]/broker")!!
        assertEquals("::1", form.profile.host); assertEquals("443", form.port); assertEquals("u@x", form.profile.username)
        assertEquals("p%+w", form.password); assertEquals("/broker", form.profile.wsPath)
        assertEquals(null, ConnectionForm(Profile()).fromUrl("broker.example.test"))
        assertEquals("a b", "a\nb".toByteArray().preview(10)); assertEquals("00 ff", byteArrayOf(0, -1).preview(10)); assertEquals("é…", "éé".toByteArray().preview(3))
    }
}

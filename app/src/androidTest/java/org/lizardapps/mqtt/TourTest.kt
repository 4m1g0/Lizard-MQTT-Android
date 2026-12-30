package org.lizardapps.mqtt

import android.graphics.Bitmap
import android.graphics.Color
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.lizardapps.mqtt.codec.JsCodec
import org.lizardapps.mqtt.core.RealHub
import org.lizardapps.mqtt.ui.Draft
import org.lizardapps.mqtt.ui.MainScreen
import org.lizardapps.mqtt.ui.Over
import org.lizardapps.mqtt.ui.Page
import org.lizardapps.mqtt.ui.Series
import org.lizardapps.mqtt.ui.UiState
import java.io.File

private const val NORTH = "greenhouse/north/tele/status"
private const val SOUTH = "greenhouse/south/tele/status"

/** Goes through the program with the devices of demo/sim.mjs. Leaves the pictures of the README and the shop in cache/pictures. */
class TourTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val scope = MainScope()
    private val codec = JsCodec(Demo.context())
    private val ui = UiState()
    private val pictures by lazy { Demo.folder("pictures") }
    private lateinit var hub: RealHub

    @Before fun start() = Demo.assumeRunning()

    @After fun stop() {
        if (::hub.isInitialized) Demo.onMain { hub.disconnectAll() }
        scope.cancel()
        codec.close()
    }

    private fun text(id: Int) = compose.activity.getString(id)
    private fun main(block: () -> Unit) = compose.runOnUiThread(block)

    private fun until(what: String, seconds: Int = 20, condition: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        var before = System.nanoTime()
        while (!condition()) {
            if (System.nanoTime() > end) { shoot("failed"); error("never: $what") }
            Thread.sleep(20)
            // The clock of Compose does not move by itself in a test.
            compose.mainClock.advanceTimeBy((System.nanoTime() - before) / 1_000_000)
            before = System.nanoTime()
        }
    }

    private fun seen(text: String) = until("the text $text") { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun tagged(tag: String) = until("the tag $tag") { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun click(tag: String) { tagged(tag); compose.onNodeWithTag(tag).performClick() }
    private fun press(text: String) { seen(text); compose.onAllNodes(hasText(text)).onFirst().performClick() }

    private fun rest(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; until("a rest") { System.nanoTime() > end } }

    private fun picture(name: String) {
        rest(900)                                                   // ripples and flashes end
        compose.waitForIdle()
        Thread.sleep(300)
        shoot(name)
    }

    private fun shoot(name: String) {
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(pictures, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun tour() {
        hub = Demo.hub(Demo.folder("tour"), scope, codec)
        main {
            compose.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            compose.activity.enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
            compose.activity.setContent { MainScreen(hub, ui) }
        }
        seen("Lizard MQTT")
        picture("welcome")
        val (id, proto) = Demo.onMain {
            val added = hub.addSchemas(Demo.schemas())
            val proto = added.first { it.kind == Schema.PROTOBUF }.id
            val soil = added.first { it.kind == Schema.KAITAI }.id
            fun rule(id: String, name: String, topic: String, type: String, nested: List<Nested> = emptyList()) =
                Rule(id, name, topic = topic, decoder = Decoder("protobuf", proto, "greenhouse.$type"), nested = nested)
            hub.saveSettings(hub.settings.value.copy(rules = listOf(
                rule("r1", "Greenhouse", "greenhouse/+/tele/status", "Status", listOf(Nested("soil", decoder = Decoder("kaitai", soil)))),
                rule("r2", "Command", "greenhouse/+/cmnd/#", "Command"),
                rule("r3", "Answer", "greenhouse/+/stat/#", "Answer"),
            )))
            val id = hub.saveProfile(Profile(name = "Greenhouses", host = "localhost", port = Demo.PLAIN,
                subscriptions = listOf(Subscription("greenhouse/#"), Subscription("house/#")))).id
            hub.connect(id)
            id to proto
        }
        until("messages") { Demo.onMain { hub.session(id).find("house/garage/door") != null && hub.session(id).find(SOUTH) != null } }

        for (topic in listOf("greenhouse", "greenhouse/north", "greenhouse/north/tele", "greenhouse/south", "greenhouse/south/tele", "house",
            "house/garage", "house/kitchen", "house/roof")) click("topic:$topic")
        tagged("topic:$NORTH")
        picture("topics")

        click("topic:$NORTH")
        tagged("field-soil.moisture")
        picture("fields")
        click("field-battery.volts")
        tagged("field-detail")
        picture("field")
        press(text(R.string.message_show_bytes))
        tagged("inspector")
        picture("bytes")
        press(text(R.string.message_diff))
        tagged("diff")
        picture("difference")
        press(text(R.string.message_history))
        tagged("history")
        picture("history")

        main { ui.open(Over.RuleEditor("r1")) }
        tagged("preview")
        rest(1000)
        picture("rule")
        main { ui.back() }

        main { ui.publish(Draft("greenhouse/north/cmnd/run", 1, body = Body("protobuf", "{\n  \"mode\": \"WATERING\",\n  \"minutes\": 15,\n  \"valve\": 3\n}",
            proto, "greenhouse.Command"), responseTopic = "greenhouse/north/stat/run")) }
        tagged("publish_wait")
        rest(1500)                                                  // the preview of the bytes moves what is below
        picture("publish")
        compose.onNodeWithTag("publish_wait").performScrollTo().performClick()
        seen(text(R.string.publish_open_answer))
        compose.onAllNodes(hasText(text(R.string.publish_open_answer))).onFirst().performScrollTo()
        picture("answer")

        main { ui.go(Page.LOG) }
        tagged("log_list")
        picture("log")

        main {
            ui.addToChart(Series(id, NORTH, "temperature"))
            ui.addToChart(Series(id, SOUTH, "temperature"))
        }
        seen(text(R.string.log_chart_max).substringBefore('%'))
        until("a long line", 110) { Demo.onMain { hub.session(id).find(NORTH)!!.count > 120 } }
        rest(1500)
        picture("chart")
        main { ui.addToChart(Series(id, NORTH, "soil.moisture")) }
        press(text(R.string.log_chart_split))
        rest(2000)
        picture("panels")
        main { ui.open(Over.Schemas) }
        tagged("schemas")
        picture("schemas")
    }
}

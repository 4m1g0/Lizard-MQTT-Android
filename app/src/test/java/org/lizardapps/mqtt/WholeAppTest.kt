package org.lizardapps.mqtt

import android.net.Uri
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.hivemq.client.mqtt.MqttClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.lizardapps.mqtt.codec.JsCodec
import org.lizardapps.mqtt.core.RealHub
import org.lizardapps.mqtt.core.SecretBox
import org.lizardapps.mqtt.ui.Draft
import org.lizardapps.mqtt.ui.MainScreen
import org.lizardapps.mqtt.ui.Over
import org.lizardapps.mqtt.ui.Page
import org.lizardapps.mqtt.ui.Series
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

private const val PROTO = """syntax = "proto3";
message Status { uint32 id = 1; float volt = 2; bytes extra = 3; }
message Order { string name = 1; uint32 seconds = 2; }"""
private const val KSY = "meta: {id: point, endian: le}\nseq:\n  - {id: x, type: u2}\n  - {id: label, type: strz, encoding: UTF-8}\n"
private const val STATUS = "site/a1/tele/status"

/** Nothing invented but the device: the real hub, the real codec (in node) and the screens, with a broker on this computer. */
class WholeAppTest : ScreenTest() {
    @get:Rule val folder = TemporaryFolder()
    private val scope = MainScope()
    private val brokers = mutableListOf<CoreBroker>()
    private val codec = JsCodec(start = { Node() }, script = { File("src/main/assets/codec/codec.js").readText() }, text = { "#$it" }, dispatcher = Dispatchers.IO, timeoutMs = 10_000)
    private val plain = object : SecretBox {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private lateinit var real: RealHub

    @After fun stop() {
        scope.cancel()
        codec.close()
        brokers.forEach { it.close() }
    }

    private fun start() {
        assumeTrue("there is no node", runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
        real = RealHub(RuntimeEnvironment.getApplication(), codec, scope, plain, folder.newFolder())
        ui.profileId = null
        compose.setContent { MainScreen(real, ui) }
    }

    /** Neither the clock of Android nor that of Compose moves by itself here. */
    private fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        var before = System.nanoTime()
        while (!condition()) {
            if (System.nanoTime() > end) {
                picture("whole-failed")
                val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
                    .joinToString(" | ") { n -> n.config[SemanticsProperties.Text].joinToString() }
                error("never: $what; ${real.status.value}; ${ui.profileId?.let { id -> real.session(id).messages.map { it.topic } }}; $texts")
            }
            // No faster than the real time, which is that of the broker and the codec: the limits of the program would be shorter.
            val passed = ((System.nanoTime() - before) / 1_000_000).coerceAtLeast(1)
            before = System.nanoTime()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(passed))
            compose.mainClock.advanceTimeBy(passed)
            compose.waitForIdle()
            Thread.sleep(5)
        }
    }

    private fun <T> ask(block: suspend () -> T): T {
        val answer = scope.async { runCatching { block() } }
        until("an answer") { answer.isCompleted }
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        return answer.getCompleted().getOrThrow()
    }

    private fun seen(text: String) = until("the text $text") { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun tagged(tag: String) = until("the tag $tag") { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun broker() = CoreBroker().also { brokers += it }.start()

    private fun device(broker: CoreBroker) = MqttClient.builder().useMqttVersion5().serverHost("127.0.0.1").serverPort(broker.port).buildBlocking().apply { connect() }

    private fun connection(broker: CoreBroker, name: String): String {
        val id = ask { real.saveProfile(Profile(name = name, host = "127.0.0.1", port = broker.port, subscriptions = listOf(Subscription("#")))).id }
        ask { real.connect(id) }
        until("$name connected") { real.status.value[id]?.link == Link.CONNECTED }
        until("subscribed") { broker.dir.resolve("log").exists().also { Thread.sleep(100) } }
        return id
    }

    @Test fun fromTheBrokerToTheScreenAndBack() {
        start()
        val broker = broker()
        picture("whole-welcome")
        ui.open(Over.ConnectionEditor(null))
        compose.waitForIdle()
        compose.onNodeWithTag("host").performTextInput("mqtt://127.0.0.1:${broker.port}")
        compose.onNodeWithText("Save and connect").performScrollTo().performClick()
        until("connected") { real.status.value.values.any { it.link == Link.CONNECTED } }
        val id = real.profiles.value.single().id
        until("the subscription") { Thread.sleep(200); true }

        val files = mapOf("status.proto" to PROTO, "point.ksy" to KSY).map { (name, text) -> File(folder.root, name).apply { writeText(text) } }
        val added = ask { real.addSchemas(files.map(Uri::fromFile)) }
        val proto = added.first { it.kind == Schema.PROTOBUF }.id
        val kaitai = added.first { it.kind == Schema.KAITAI }.id
        assertTrue(real.schemaInfo.value.toString(), real.schemaInfo.value.values.all { it.ok })
        ask {
            real.saveSettings(real.settings.value.copy(rules = listOf(Rule("r", "status", topic = "site/+/tele/status",
                decoder = Decoder("protobuf", proto, "Status"), nested = listOf(Nested("extra", decoder = Decoder("kaitai", kaitai)))))))
        }

        val device = device(broker)
        device.toAsync().subscribeWith().topicFilter("site/a1/cmnd/order").callback {
            device.toAsync().publishWith().topic("site/a1/stat/order").payload(it.payloadAsBytes.reversedArray()).send()
        }.send().get()
        for (i in 1..5) {
            val body = """{"id": $i, "volt": ${3 + i / 8.0}, "extra": "BQBoaQA="}"""      // 5, "hi"
            val payload = (ask { real.encode(Body("protobuf", body, proto, "Status")) } as Encoded.Ok).payload
            device.toAsync().publishWith().topic(STATUS).payload(payload).send().get()
        }
        until("5 messages") { real.session(id).find(STATUS)?.count == 5L }
        ui.go(Page.TOPICS)
        seen("site")
        picture("whole-topics")

        ui.open(Over.MessageView(STATUS))
        tagged("field-extra.label")
        seen("3.625")
        picture("whole-message")

        ui.addToChart(Series(id, STATUS, "volt"))
        seen("max 3.625")
        picture("whole-chart")

        ui.go(Page.LOG)
        seen("volt: 3.625")
        picture("whole-log")

        ui.publish(Draft("site/a1/cmnd/order", 1, body = Body("protobuf", """{"name": "go", "seconds": 7}""", proto, "Order"), responseTopic = "site/a1/stat/order"))
        tagged("publish_wait")
        seen("6 B")                                   // its line moves what is below
        compose.onNodeWithTag("publish_wait").performScrollTo().performClick()
        seen("Open the answer")
        picture("whole-publish")
        val sent = real.session(id).find("site/a1/cmnd/order")!!.last!!
        assertEquals("0a02676f1007", sent.payload.toHexString())
        assertEquals("0710" + "6f67020a", real.session(id).find("site/a1/stat/order")!!.last!!.payload.toHexString())

        brokers.single().stop()
        until("the drop") { real.status.value[id]?.link == Link.RECONNECTING }
        brokers.single().start()
        until("connected again") { real.status.value[id]?.link == Link.CONNECTED }
        until("subscribed again") { Thread.sleep(200); true }
        val again = device(broker)
        again.toAsync().publishWith().topic("after").payload("x".toByteArray()).send().get()
        until("a message after the drop") { real.session(id).find("after") != null }
        again.disconnect()
        ask { real.disconnectAll() }
    }

    @Test @Config(qualifiers = "w1000dp-h700dp-land-mdpi")
    fun changingTheConnectionWithAMessageOpen() {
        start()
        val ids = listOf("one", "two").map { name -> broker().let { b -> connection(b, name).also { device(b).apply { publishWith().topic("t").payload("from $name".toByteArray()).send(); disconnect() } } } }
        until("both messages") { ids.all { real.session(it).find("t") != null } }
        ui.profileId = ids[0]
        ui.open(Over.MessageView("t", real.session(ids[0]).find("t")!!.last!!.id))
        tagged("header")
        until("one, twice") { compose.onAllNodes(hasText("from one", substring = true)).fetchSemanticsNodes().size >= 2 }
        ui.profileId = ids[1]
        until("two, twice") { compose.onAllNodes(hasText("from two", substring = true)).fetchSemanticsNodes().size >= 2 }
        assertEquals(0, compose.onAllNodes(hasText("from one", substring = true)).fetchSemanticsNodes().size)
        picture("whole-wide")
        ask { real.disconnectAll() }
    }
}

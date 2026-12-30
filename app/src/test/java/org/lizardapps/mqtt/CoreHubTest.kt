package org.lizardapps.mqtt

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.lizardapps.mqtt.core.Codec
import org.lizardapps.mqtt.core.RealHub
import org.lizardapps.mqtt.core.SecretBox
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

private class CoreCodec : Codec {
    var schemas = emptyList<Schema>()
    val sources = HashMap<String, String>()
    override suspend fun setRules(rules: List<Rule>) {}
    override suspend fun setSchemas(schemas: List<Schema>, read: (Schema, String) -> String): List<SchemaInfo> {
        this.schemas = schemas
        sources.clear()
        for (s in schemas) for (f in s.files) sources["${s.name}/$f"] = read(s, f)
        return schemas.map { SchemaInfo(it.id, true) }
    }
    override suspend fun decode(topic: String, profileId: String, payload: ByteArray, step: Step?) = error("not used")
    override suspend fun summaries(profileId: String, items: List<Codec.Item>) = items.associate { it.id to "=${it.payload.size}" }
    override suspend fun extract(profileId: String, path: String, items: List<Codec.Item>) = items.map { null }
    override suspend fun encode(body: Body): Encoded = if (body.text == "bad") Encoded.Bad("bad body") else Encoded.Ok(body.text.toByteArray())
    override suspend fun describeType(schemaId: String, typeName: String) = emptyList<ProtoField>()
    override suspend fun exampleJson(schemaId: String, typeName: String) = ""
    override val problems = MutableSharedFlow<String>()
}

/** As on a phone whose WebView is too old. */
private class CoreBrokenCodec : Codec {
    private fun fail(): Nothing = throw Problem("update the WebView")
    override suspend fun setRules(rules: List<org.lizardapps.mqtt.Rule>) = fail()
    override suspend fun setSchemas(schemas: List<Schema>, read: (Schema, String) -> String) = fail()
    override suspend fun decode(topic: String, profileId: String, payload: ByteArray, step: Step?) =
        Decoded(false, "update the WebView", "hex", null, listOf(payload), 0, null, null, "")
    override suspend fun summaries(profileId: String, items: List<Codec.Item>) = fail()
    override suspend fun extract(profileId: String, path: String, items: List<Codec.Item>) = fail()
    override suspend fun encode(body: Body) = fail()
    override suspend fun describeType(schemaId: String, typeName: String) = fail()
    override suspend fun exampleJson(schemaId: String, typeName: String) = fail()
    override val problems = MutableSharedFlow<String>(replay = 1).apply { tryEmit("update the WebView") }
}

/** Not a secret keeper: Robolectric has no Keystore. */
private class CoreBox : SecretBox {
    override fun seal(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor 0x5A).toByte() }
    override fun open(sealed: ByteArray) = seal(sealed)
}

/** A folder of the system picker over a real one: the id of a document is its path. */
class CoreTreeProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val cursor = MatrixCursor(projection!!)
        val folder = File(DocumentsContract.getDocumentId(uri))
        for (f in folder.listFiles().orEmpty().sorted()) {
            cursor.addRow(arrayOf<Any>(f.path, f.name, if (f.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"))
        }
        return cursor
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(File(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}

@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class CoreHubTest {
    @get:org.junit.Rule val folder = TemporaryFolder()
    private val main = newSingleThreadContext("main")
    private val scope = CoroutineScope(main)
    private val context get() = RuntimeEnvironment.getApplication()
    private val codec = CoreCodec()
    private val brokers = mutableListOf<CoreBroker>()

    @After fun tearDown() {
        scope.cancel()
        main.close()
        brokers.forEach { it.close() }
    }

    private fun broker(extra: (CoreBroker) -> String = { "allow_anonymous true" }) = CoreBroker(extra).also { brokers += it }.start()
    private fun hub(dir: File = folder.newFolder()) = runBlocking(main) { RealHub(context, codec, scope, CoreBox(), dir) }
    private fun <T> onMain(block: suspend () -> T): T = runBlocking(main) { withTimeout(20_000) { block() } }
    private suspend fun until(what: String = "", condition: () -> Boolean) {
        for (i in 1..1000) { if (condition()) return; delay(10) }
        error("never: $what")
    }

    private suspend fun RealHub.open(broker: CoreBroker, version: Int = 5, subscriptions: List<Subscription> = listOf(Subscription("#", 2)),
        change: (Profile) -> Profile = { it }, password: String? = null): String {
        val p = saveProfile(change(Profile(host = "127.0.0.1", port = broker.port, protocolVersion = version, subscriptions = subscriptions)), password)
        connect(p.id)
        return p.id
    }

    private suspend fun RealHub.up(id: String) {
        until("connected: ${status.value[id]}") { status.value[id]?.link == Link.CONNECTED }
        delay(100)                                                    // the subscriptions
    }

    private fun RealHub.received(id: String) = session(id).messages.filter { !it.out }

    private suspend fun fails(block: suspend () -> Unit): String = try {
        block(); error("it did not fail")
    } catch (e: Problem) { e.message!! }

    @Test fun theUserDecidesAboutUnknownCertificates() {
        val tls = CoreBroker.freePort()
        fun CoreBroker.certificate() = run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", "s.key", "-out", "s.pem", "-days", "2", "-subj", "/CN=mine")
        val broker = broker { it.certificate(); "allow_anonymous true\nlistener $tls 127.0.0.1\ncertfile ${it.dir}/s.pem\nkeyfile ${it.dir}/s.key" }
        val dir = folder.newFolder()
        val hub = hub(dir)
        onMain {
            val id = hub.open(broker, change = { it.copy(transport = Transport.MQTTS, port = tls) })
            until("asked") { hub.status.value[id]?.certificate != null }
            val first = hub.status.value[id]!!
            // It waits for the answer instead of trying again and again.
            assertEquals(Link.DISCONNECTED, first.link)
            hub.trust(id, "00:11")
            assertEquals("", hub.profiles.value.single().trusted)
            hub.disconnect(id)
            assertEquals(Status(), hub.status.value[id])
            hub.trust(id, first.certificate!!.fingerprint)
            assertEquals("nothing is asked now", "", hub.profiles.value.single().trusted)

            hub.connect(id)
            until("asked again") { hub.status.value[id]?.certificate != null }
            hub.trust(id, first.certificate!!.fingerprint)
            hub.up(id)
            assertEquals(null, hub.status.value[id]!!.certificate)
            hub.disconnect(id)
        }
        // It is remembered when the program starts again.
        val again = hub(dir)
        onMain {
            val p = again.profiles.value.single()
            again.connect(p.id)
            again.up(p.id)
            // The broker comes back with another certificate while it was connected: it goes on trying, and asks.
            broker.stop()
            broker.start()
            until("changed") { again.status.value[p.id]?.certificate?.changed == true }
            assertEquals(Link.RECONNECTING, again.status.value[p.id]!!.link)
            again.trust(p.id, again.status.value[p.id]!!.certificate!!.fingerprint)
            again.up(p.id)
            // What was accepted belongs to that host and port.
            assertTrue(again.saveProfile(again.profiles.value.single().copy(name = "other name")).trusted.isNotEmpty())
            assertEquals("", again.saveProfile(again.profiles.value.single().copy(host = "localhost")).trusted)
            again.disconnect(p.id)
        }
    }

    @Test fun payloadsQosVersionsAndProperties() {
        val broker = broker()
        val hub = hub()
        onMain {
            val all = ByteArray(256) { it.toByte() }
            for (version in listOf(4, 5)) {
                val id = hub.open(broker, version)
                hub.up(id)
                for (qos in 0..2) {
                    hub.publish(id, Outgoing("v$version/q$qos", all, qos))
                    hub.publish(id, Outgoing("v$version/empty$qos", ByteArray(0), qos))
                }
                until { hub.received(id).size == 6 && hub.session(id).messages.size == 12 }
                for (m in hub.received(id)) assertArrayEquals(if ("empty" in m.topic) ByteArray(0) else all, m.payload)
                assertEquals(listOf(0, 0, 1, 1, 2, 2), hub.received(id).map { it.qos })
                assertEquals((1L..12L).toList(), hub.session(id).messages.map { it.id })
                val properties = Properties("text/x", "r/t", "00ff10", 60, true, listOf(listOf("a", "1"), listOf("a", "2")))
                hub.publish(id, Outgoing("v$version/p", all, 1, false, properties))
                until { hub.received(id).size == 7 }
                val got = hub.received(id).last().properties
                if (version == 5) assertEquals(properties, got!!.copy(messageExpiryInterval = 60)) else assertEquals(null, got)
                hub.disconnect(id)
                assertEquals(Link.DISCONNECTED, hub.status.value[id]!!.link)
                fails { hub.publish(id, Outgoing("x", all)) }
            }
        }
        assertNotNull(shadowOf(context).nextStartedService)
    }

    @Test fun noFastAnswerIsMissed() {
        val broker = broker()
        val hub = hub()
        val device = com.hivemq.client.mqtt.MqttClient.builder().useMqttVersion5().serverHost("127.0.0.1").serverPort(broker.port).buildAsync()
        device.connect().get()
        device.subscribeWith().topicFilter("d/cmnd").callback { device.publishWith().topic("d/stat").payload(it.payloadAsBytes.reversedArray()).send() }.send().get()
        onMain {
            // With a subscription that covers the answer, and with one only for it. Not both at once: each would see the answers of the other.
            for (subscriptions in listOf(listOf(Subscription("#")), emptyList())) {
                val id = hub.open(broker, subscriptions = subscriptions)
                hub.up(id)
                for (i in 0 until 150) {
                    val answer = hub.request(id, Outgoing("d/cmnd", byteArrayOf(1, i.toByte()), i % 2), "d/stat", 5000)
                    assertArrayEquals(byteArrayOf(i.toByte(), 1), answer.payload)
                }
                hub.disconnect(id)
            }
        }
        device.disconnect().get()
    }

    @Test fun refusalsStopOrAreListed() {
        val broker = broker {
            File(it.dir, "acl").writeText("user ada\ntopic readwrite open/#\n")
            it.run("mosquitto_passwd", "-b", "-c", "${it.dir}/passwords", "ada", "right")
            "allow_anonymous false\npassword_file ${it.dir}/passwords\nacl_file ${it.dir}/acl"
        }
        val hub = hub()
        onMain {
            for (version in listOf(4, 5)) {
                val id = hub.open(broker, version, change = { it.copy(username = "ada") }, password = "wrong")
                until { hub.status.value[id]?.link == Link.DISCONNECTED }
                val error = hub.status.value[id]!!.error!!
                assertTrue(error, "refused" in error)
            }
            val id = hub.open(broker, 5, listOf(Subscription("open/#")), { it.copy(username = "ada") }, "right")
            hub.up(id)
            hub.publish(id, Outgoing("open/a", byteArrayOf(1), 1))
            until { hub.received(id).size == 1 }
            val denied = fails { hub.publish(id, Outgoing("closed/a", byteArrayOf(1), 1)) }
            assertTrue(denied, "not authorized" in denied)
            hub.disconnect(id)
        }
    }

    @Test fun refusedSubscriptions() {
        CoreRefusingBroker("closed/").use { broker ->
            val hub = hub()
            onMain {
                val p = hub.saveProfile(Profile(host = "127.0.0.1", port = broker.port, subscriptions = listOf(Subscription("closed/a"), Subscription("open/a"))))
                hub.connect(p.id)
                until { hub.status.value[p.id]?.refused == listOf("closed/a") }
                assertEquals(Link.CONNECTED, hub.status.value[p.id]!!.link)
                val refused = fails { hub.subscribe(p.id, Subscription("closed/b")) }
                assertTrue(refused, "refused the subscription" in refused)
                val response = fails { hub.request(p.id, Outgoing("q", ByteArray(1)), "closed/r", 2000) }
                assertTrue(response, "response topic" in response)
                hub.subscribe(p.id, Subscription("open/b"))
                assertEquals(listOf("closed/a", "open/a", "open/b"), hub.profiles.value.single().subscriptions.map { it.topic })
                hub.disconnect(p.id)
            }
        }
    }

    @Test fun brokerRestart() {
        val broker = broker()
        val hub = hub()
        onMain {
            val id = hub.open(broker)
            hub.up(id)
            hub.repeat(id, Outgoing("r", ByteArray(0)), Body(text = "x"), 20, 0)
            broker.stop()
            until { hub.status.value[id]?.link == Link.RECONNECTING }
            assertEquals("The connection to the broker was lost", hub.status.value[id]!!.error)
            until { hub.repeats.value.single().error != null }
            fails { hub.publish(id, Outgoing("x", ByteArray(1), 1)) }
            delay(3300)
            val error = hub.status.value[id]!!.error!!
            assertTrue(error, "Nothing accepts" in error)
            broker.start()
            hub.up(id)
            assertEquals(null, hub.status.value[id]!!.error)
            val before = hub.received(id).size
            hub.publish(id, Outgoing("again", ByteArray(1), 1))
            until { hub.received(id).size == before + 1 }
            hub.disconnect(id)
        }
    }

    @Test fun requestRepeatAndOverlaps() {
        val broker = broker()
        val hub = hub()
        onMain {
            // The other side answers what is asked in cmnd.
            val device = hub.open(broker, subscriptions = listOf(Subscription("d/cmnd/#")))
            val id = hub.open(broker, subscriptions = emptyList())
            hub.up(device); hub.up(id)
            hub.publish(device, Outgoing("d/stat/x", "old".toByteArray(), 1, true))
            val answerer = scope.launch {
                until("request") { hub.received(device).isNotEmpty() }
                hub.publish(device, Outgoing("d/stat/x", "new".toByteArray(), 1))
            }
            val answer = hub.request(id, Outgoing("d/cmnd/x", "?".toByteArray(), 1), "d/stat/x", 3000)
            assertEquals("new", answer.payload.decodeToString())
            assertEquals(answer, hub.session(id).get(answer.id))
            answerer.join()
            val timeout = fails { hub.request(id, Outgoing("d/cmnd/y", ByteArray(0)), "d/stat/y", 200) }
            assertTrue(timeout, "within 200 ms" in timeout)
            // The temporary subscription is gone.
            delay(100)
            val count = hub.received(id).size
            hub.publish(device, Outgoing("d/stat/x", "late".toByteArray(), 1))
            delay(400)
            assertEquals(count, hub.received(id).size)

            hub.subscribe(id, Subscription("o/#"))
            hub.repeat(id, Outgoing("o/a", ByteArray(0), 1), Body(text = "tick"), 1, 5)
            assertEquals(10L, hub.repeats.value.single().everyMs)
            until { hub.repeats.value.isEmpty() && hub.received(id).count { it.topic == "o/a" } == 5 }
            hub.repeat(id, Outgoing("o/a", ByteArray(0)), Body(text = "bad"), 50, 0)
            until { hub.repeats.value.singleOrNull()?.error == "bad body" }
            hub.stopRepeat(hub.repeats.value.single().id)
            assertTrue(hub.repeats.value.isEmpty())

            // A file is sent again as it is, without the codec (which would refuse this body).
            val bytes = byteArrayOf(0, -1, 7)
            hub.repeat(id, Outgoing("o/file", bytes, 1), Body("file", "bad"), 10, 3)
            until { hub.repeats.value.isEmpty() && hub.received(id).count { it.topic == "o/file" } == 3 }
            for (m in hub.received(id).filter { it.topic == "o/file" }) assertArrayEquals(bytes, m.payload)

            // Each message that the broker sends is stored once, however many filters of the client match it.
            hub.subscribe(id, Subscription("o/+"))
            val before = hub.received(id).size
            hub.publish(device, Outgoing("o/b", ByteArray(1), 1))
            delay(500)
            val stored = hub.received(id).size - before
            assertTrue("$stored", stored in 1..2)
            hub.disconnect(id); hub.disconnect(device)
        }
    }

    @Test fun burstAndPersistentSession() {
        val broker = broker()
        val hub = hub()
        onMain {
            // Robolectric has the heap of a very old phone, which would cap the messages kept.
            shadowOf(context.getSystemService(android.app.ActivityManager::class.java)).setMemoryClass(256)
            hub.saveSettings(Settings(maxMessages = 30_000))
            val keep = { p: Profile -> p.copy(clean = false, clientId = "keeper") }
            val id = hub.open(broker, subscriptions = listOf(Subscription("load", 1)), change = keep)
            hub.up(id)
            broker.run("mosquitto_pub", "-p", "${broker.port}", "-t", "load", "-l", input = (1..20_000).joinToString("") { "$it\n" })
            until("burst: ${hub.received(id).size}") { hub.received(id).size == 20_000 }
            assertEquals((1..20_000).map { "$it" }, hub.received(id).map { it.payload.decodeToString() })
            hub.disconnect(id)
            // Waiting in the broker: they arrive as soon as it connects, before anything is subscribed.
            broker.run("mosquitto_pub", "-p", "${broker.port}", "-t", "load", "-q", "1", "-m", "while away")
            hub.clear(id)
            hub.unsubscribe(id, "load")
            hub.connect(id)
            until("queued") { hub.received(id).any { it.payload.decodeToString() == "while away" } }
            assertEquals(20_001L, hub.session(id).messages.first().id)
            hub.disconnect(id)
        }
    }

    @Test fun codecThatCannotWork() {
        val broker = broker()
        val dir = folder.newFolder()
        val rules = listOf(org.lizardapps.mqtt.Rule("r", "n", topic = "#"))
        File(dir, "settings.json").writeText(kotlinx.serialization.json.Json.encodeToString(Settings.serializer(), Settings(rules = rules)))
        File(dir, "schemas.json").writeText("""[{"id":"s","kind":"protobuf","name":"a","entry":"a.proto","files":["a.proto"]}]""")
        onMain {
            val hub = RealHub(context, CoreBrokenCodec(), scope, CoreBox(), dir)
            val notices = mutableListOf<String>()
            val job = scope.launch { hub.notices.collect { notices += it } }
            val id = hub.open(broker)
            hub.up(id)
            hub.publish(id, Outgoing("a", byteArrayOf(1, 2), 1))
            hub.repeat(id, Outgoing("f", byteArrayOf(3), 1), Body("file", "x"), 10, 2)
            until { hub.received(id).size == 3 }
            repeat(3) {
                assertEquals(emptyMap<Long, String>(), hub.summaries(id, hub.received(id)))
                assertEquals(listOf(null, null, null), hub.extract(id, "x", hub.received(id)))
                assertEquals("update the WebView", (hub.encode(Body(text = "a")) as Encoded.Bad).error)
            }
            assertFalse(hub.decode(id, hub.received(id)[0]).ok)
            hub.saveSettings(hub.settings.value.copy(maxMessages = 100))
            assertEquals("update the WebView", hub.schemaInfo.value["s"]!!.error)
            assertEquals(rules, hub.settings.value.rules)
            assertEquals("s", hub.schemas.value.single().id)
            delay(200)
            assertEquals(listOf("update the WebView"), notices)
            job.cancel()
            hub.disconnect(id)
        }
        assertTrue("\"rules\"" in File(dir, "settings.json").readText() && "a.proto" in File(dir, "schemas.json").readText())
    }

    @Test fun storage() {
        val dir = folder.newFolder()
        val profile = onMain {
            val hub = RealHub(context, codec, scope, CoreBox(), dir)
            val p = hub.saveProfile(Profile(host = "broker.example.test", username = "u"), "s3cret-pass")
            assertTrue(p.hasPassword && p.id.isNotEmpty())
            assertEquals("broker.example.test", p.name)
            hub.saveSettings(Settings(maxMessages = 7, rules = listOf(Rule("r", "n", topic = "a/#", decoder = Decoder("hex")))))
            fails { hub.saveProfile(Profile(host = "mqtt://x")) }
            fails { hub.saveProfile(Profile(host = "x", subscriptions = listOf(Subscription("a/#/b")))) }
            p
        }
        for (f in dir.listFiles()!!) assertFalse(f.name, "s3cret-pass" in f.readText())
        onMain {
            val again = RealHub(context, codec, scope, CoreBox(), dir)
            assertEquals(listOf(profile), again.profiles.value)
            assertEquals(7, again.settings.value.maxMessages)
            assertEquals("hex", again.settings.value.rules.single().decoder.format)
            assertFalse(again.saveProfile(profile, "").hasPassword)
        }
        File(dir, "settings.json").writeText("{ not json")
        onMain {
            val broken = RealHub(context, codec, scope, CoreBox(), dir)
            assertEquals(Settings(), broken.settings.value)
            val notice = kotlinx.coroutines.CompletableDeferred<String>()
            val job = scope.launch { broken.notices.collect { notice.complete(it) } }
            assertTrue("settings.json" in withTimeout(2000) { notice.await() })
            job.cancel()
        }
        assertTrue(dir.list()!!.any { it.startsWith("settings.json.broken-") })
    }

    @Test fun sessionFilesAndImports() {
        val hub = hub()
        onMain {
            val desktop = folder.newFile("desktop.jsonl")
            val line = """{"topic":"a/b","time":1790000000123,"direction":"in","qos":1,"retain":false,"dup":false,"payload":"AP8=",""" +
                """"properties":{"contentType":"x","userProperties":[["k","v"]]}}"""
            val out = """{"topic":"=1","time":1790000000124,"direction":"out","qos":0,"retain":true,"dup":false,"payload":"aGk="}"""
            desktop.writeText("""{"format":"mqtt-discovery-session","version":1,"exportedAt":"2026-01-01T00:00:00.000Z","name":"Lab"}""" + "\n$line\n\n$out\n")
            val p = hub.import(Uri.fromFile(desktop))
            assertEquals("Lab (desktop.jsonl)", p.name)
            assertEquals(Link.OFFLINE, hub.status.value[p.id]!!.link)
            val messages = hub.session(p.id).messages
            assertArrayEquals(byteArrayOf(0, -1), messages[0].payload)
            assertEquals("x", messages[0].properties!!.contentType)
            assertTrue(messages[1].out && messages[1].retain)
            val jsonl = folder.newFile()
            hub.export(p.id, messages, Uri.fromFile(jsonl), false)
            val lines = jsonl.readText().trimEnd('\n').split("\n")
            assertTrue(lines[0], lines[0].startsWith("""{"format":"lizard-mqtt-session","version":1,"exportedAt":""""))
            assertEquals(listOf(line, out), lines.drop(1))
            val csv = folder.newFile()
            hub.export(p.id, messages, Uri.fromFile(csv), true)
            assertEquals("time,topic,direction,qos,retain,size,payload,decoded\r\n" +
                "2026-09-21T14:13:20.123Z,a/b,in,1,false,2,00ff,'=2\r\n2026-09-21T14:13:20.124Z,'=1,out,0,true,2,hi,'=2\r\n", csv.readText())
            desktop.appendText("{\"topic\":\"\"}\n")
            assertTrue("Line 5" in fails { hub.import(Uri.fromFile(desktop)) })
            fails { hub.connect(p.id) }
            hub.removeProfile(p.id)
            assertTrue(hub.profiles.value.isEmpty())

            val explorer = folder.newFile("settings.json")
            explorer.writeText("""{"ConnectionManager_connections":{"1":{"name":"Plant","protocol":"mqtt","host":"10.0.0.2","port":1884,"encryption":true,
                "certValidation":false,"username":"u","password":"pw","clientId":"mqtt-explorer-1a2b","subscriptions":["a/#",{"topic":"b","qos":1}]}}}""")
            assertEquals(1, hub.importProfiles(Uri.fromFile(explorer)))
            assertEquals(0, hub.importProfiles(Uri.fromFile(explorer)))
            val plant = hub.profiles.value.single()
            assertEquals(Profile(plant.id, "Plant", Transport.MQTTS, "10.0.0.2", 1884, protocolVersion = 4, username = "u",
                subscriptions = listOf(Subscription("a/#"), Subscription("b", 1)), hasPassword = true), plant)
            val config = folder.newFile("config.json")
            config.writeText("""{"version":1,"profiles":[{"id":"1","name":"Desk","transport":"ws","host":"h.example.test","port":8080,"caPath":"/x/ca.pem"}],
                "secrets":{"1":"abc"}}""")
            val notices = mutableListOf<String>()
            val job = scope.launch { hub.notices.collect { notices += it } }
            assertEquals(1, hub.importProfiles(Uri.fromFile(config)))
            until("$notices") { notices.size == 2 }
            job.cancel()
            fails { hub.importProfiles(Uri.fromFile(jsonl)) }
        }
    }

    @Test fun schemas() {
        val provider = Robolectric.setupContentProvider(CoreTreeProvider::class.java, "tree.test")
        assertNotNull(provider)
        val picked = folder.newFolder("picked")
        fun file(path: String, text: String) = File(picked, path).apply { parentFile!!.mkdirs(); writeText(text) }
        val main = file("main.proto", "syntax = \"proto3\";\nimport \"a/b.proto\";\nimport \"google/protobuf/any.proto\";\n// import \"no.proto\";\n")
        val b = file("b.proto", "syntax = \"proto3\";\n")
        val ksy = file("p.ksy", "meta:\n  id: p\n  imports:\n    - common/c\n")
        val c = file("c.ksy", "meta:\n  id: c\n")
        val dir = folder.newFolder()
        val hub = hub(dir)
        onMain {
            val added = hub.addSchemas(listOf(main, b, ksy, c).map(Uri::fromFile))
            assertEquals(listOf("main" to listOf("main.proto", "a/b.proto"), "p" to listOf("p.ksy", "common/c.ksy")), added.map { it.name to it.files })
            assertEquals("meta:\n  id: c\n", codec.sources["p/common/c.ksy"])
            // Again, without what it imports: the same id, and the codec is left to say what is missing.
            main.writeText("import \"gone.proto\";\n")
            val again = hub.addSchemas(listOf(Uri.fromFile(main))).single()
            assertEquals(added[0].id, again.id)
            assertEquals(listOf("main.proto"), again.files)
            assertFalse(File(dir, "schemas/${again.id}/a/b.proto").exists())
            hub.removeSchema(again.id)
            hub.removeSchema(added[1].id)
            assertTrue(hub.schemas.value.isEmpty())

            // A folder above the one the imports are written for.
            val tree = folder.newFolder("tree")
            fun inTree(path: String, text: String) = File(tree, path).apply { parentFile!!.mkdirs(); writeText(text) }
            inTree("proto/x/y.proto", "import \"a/z.proto\";\nimport \"../../../out.proto\";\n")
            inTree("proto/a/z.proto", "")
            inTree("readme.txt", "no")
            val folderUri = DocumentsContract.buildTreeDocumentUri("tree.test", tree.path)
            val schema = hub.addSchemaFolder(folderUri).single()
            assertEquals("x/y.proto", schema.entry)
            assertEquals(listOf("x/y.proto", "a/z.proto"), schema.files)
        }
    }
}

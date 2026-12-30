package org.lizardapps.mqtt

import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.lizardapps.mqtt.codec.JsCodec
import org.lizardapps.mqtt.core.RealHub

/** What depends on Android: its TLS, its check of host names, its key store, and clear text. */
class ConnectDeviceTest {
    private val scope = MainScope()
    private val codec = JsCodec(Demo.context())
    private val dir = Demo.folder("connect")
    private lateinit var hub: RealHub

    @Before fun start() {
        Demo.assumeRunning()
        hub = Demo.hub(dir, scope, codec)
    }

    @After fun stop() {
        if (::hub.isInitialized) Demo.onMain { hub.disconnectAll() }
        scope.cancel()
        codec.close()
    }

    private suspend fun connect(on: RealHub, id: String): Status {
        on.connect(id)
        Demo.until({ "${on.status.value[id]}" }) { on.status.value[id].let { it?.link == Link.CONNECTED || it?.error != null } }
        return on.status.value.getValue(id).also { if (it.link != Link.CONNECTED) on.disconnect(id) }
    }

    private suspend fun connect(profile: Profile, password: String? = null) = connect(hub, hub.saveProfile(profile.copy(host = "localhost"), password).id)

    private suspend fun authority(): String {
        val id = hub.saveProfile(Profile(host = "localhost", port = Demo.PLAIN, subscriptions = listOf(Subscription("test/ca")))).id
        assertEquals(null, connect(hub, id).error)
        Demo.until({ "the authority" }) { hub.session(id).messages.isNotEmpty() }
        return hub.session(id).messages.first().payload.decodeToString()
    }

    @Test fun tlsTrustsOnlyWhatItMust() = Demo.onMain {
        val ca = authority()
        val good = Profile(transport = Transport.MQTTS, port = Demo.TLS, caPem = ca)
        assertEquals(Status(Link.CONNECTED), connect(good))
        assertNotNull("an unknown authority", connect(good.copy(caPem = "")).error)
        assertNotNull("the name of another host", connect(good.copy(port = Demo.OTHER_NAME)).error)
        val id = hub.saveProfile(good.copy(host = "localhost", port = Demo.OTHER_NAME, caPem = "")).id
        hub.connect(id)
        Demo.until({ "the question about the certificate" }) { hub.status.value[id]?.certificate != null }
        hub.trust(id, hub.status.value.getValue(id).certificate!!.fingerprint)
        Demo.until({ "${hub.status.value[id]}" }) { hub.status.value[id]?.link == Link.CONNECTED }
    }

    @Test fun webSocket() = Demo.onMain {
        assertEquals(Status(Link.CONNECTED), connect(Profile(transport = Transport.WS, port = Demo.WEBSOCKET, wsPath = "/")))
    }

    @Test fun thePasswordIsKeptEncrypted() {
        val profile = Profile(port = Demo.PASSWORD, username = "ada")
        Demo.onMain {
            assertNotNull(connect(profile, "wrong").error)
            assertEquals(Status(Link.CONNECTED), connect(profile, "right one"))
        }
        for (file in dir.walk().filter { it.isFile }) assertFalse(file.name, "right one" in file.readBytes().toString(Charsets.ISO_8859_1))
        // As when the program starts again.
        val again = Demo.hub(dir, scope, codec)
        Demo.onMain {
            val id = again.profiles.value.last().id
            assertTrue(again.profiles.value.last().hasPassword)
            assertEquals(Status(Link.CONNECTED), connect(again, id))
            again.disconnectAll()
        }
    }
}

package org.lizardapps.mqtt

import android.app.ActivityManager
import android.os.PowerManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.lizardapps.mqtt.core.ConnectionService

private const val NAME = "Test: screen off"

/**
 * The connection goes on with the screen off. It waits for somebody, or the phone itself, to turn it off, so it only runs when it is asked for:
 * `-e screenOff true`. It uses the connections of the application, and removes the one it makes.
 */
class BackgroundDeviceTest {
    @Test fun messagesArriveWithTheScreenOff() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("screenOff") == "true")
        Demo.assumeRunning()
        val app = Demo.context().applicationContext as App
        val power = app.getSystemService(PowerManager::class.java)
        ActivityScenario.launch(MainActivity::class.java)
        val hub = app.hub
        // Left by a run that was cut.
        Demo.onMain { hub.profiles.value.filter { it.name in listOf(NAME, "Screen off") && it.port == Demo.PLAIN }.forEach { hub.removeProfile(it.id) } }
        val id = Demo.onMain { hub.saveProfile(Profile(name = NAME, host = "localhost", port = Demo.PLAIN)).id.also { hub.connect(it) } }
        try {
            Demo.onMain { Demo.until({ "${hub.status.value[id]}" }) { hub.status.value[id]?.link == Link.CONNECTED && hub.session(id).messages.size > 10 } }
            // Not its notification: that needs a permission that the user may have refused.
            @Suppress("DEPRECATION")
            val services = app.getSystemService(ActivityManager::class.java).getRunningServices(10)
            assertTrue("the service is not in the foreground", services.any { it.service.className == ConnectionService::class.java.name && it.foreground })
            var waited = 0
            while (power.isInteractive) { check(waited++ < 1700) { "the screen does not turn off" }; Thread.sleep(1000) }
            Thread.sleep(10_000)
            repeat(8) { i ->
                val before = Demo.onMain { hub.session(id).messages.last().id }
                Thread.sleep(10_000)
                val after = Demo.onMain { hub.session(id).messages.last().id }
                check(!power.isInteractive) { "somebody turned the screen on" }
                check(after - before > 20) { "only ${after - before} messages in 10 s, after ${10 + i * 10} s with the screen off" }
            }
        } finally {
            Demo.onMain { hub.removeProfile(id) }
        }
    }
}

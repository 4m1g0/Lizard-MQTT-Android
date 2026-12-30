package org.lizardapps.mqtt

import android.content.Context
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.lizardapps.mqtt.codec.JsCodec
import org.lizardapps.mqtt.core.RealHub
import java.io.File
import java.net.Socket

/** The brokers of demo/sim.mjs, seen through `adb reverse`. The folder of each test is its own: what the user has is not touched. */
object Demo {
    const val PLAIN = 18935
    const val TLS = 18936
    const val OTHER_NAME = 18937
    const val PASSWORD = 18938
    const val WEBSOCKET = 18939

    fun context(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    fun assumeRunning() = assumeTrue("demo/sim.mjs is not running", runCatching { Socket("127.0.0.1", PLAIN).close() }.isSuccess)

    fun folder(name: String) = File(context().cacheDir, name).apply { deleteRecursively(); mkdirs() }

    fun <T> onMain(block: suspend () -> T): T = runBlocking(Dispatchers.Main) { block() }

    fun hub(dir: File, scope: CoroutineScope, codec: JsCodec) = onMain { RealHub(context(), codec, scope, dir = dir) }

    suspend fun until(what: () -> String, condition: () -> Boolean) {
        repeat(400) { if (condition()) return; delay(50) }
        error("never: " + what())
    }

    /** From the assets of the tests, as if the user had chosen them. */
    fun schemas(): List<Uri> = listOf("greenhouse.proto", "soil.ksy").map { name ->
        val file = File(folder("schemas-$name"), name)
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { from -> file.outputStream().use { from.copyTo(it) } }
        Uri.fromFile(file)
    }
}

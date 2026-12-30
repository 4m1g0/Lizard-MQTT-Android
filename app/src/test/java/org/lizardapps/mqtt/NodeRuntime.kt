package org.lizardapps.mqtt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.lizardapps.mqtt.codec.JsRuntime
import org.lizardapps.mqtt.codec.RuntimeLost
import java.util.Base64
import kotlin.concurrent.thread

/** One line in, one line out: each script runs in a context that has only the language and `android.consumeNamedDataAsArrayBuffer`. */
private const val HARNESS = """
const vm = require('node:vm')
const context = vm.createContext({})
const data = new Map()
const make = vm.runInContext('(n) => new Uint8Array(n)', context)
context.android = vm.runInContext('({})', context)
context.android.consumeNamedDataAsArrayBuffer = (name) => {
  const bytes = make(data.get(name).length)
  bytes.set(data.get(name))
  data.delete(name)
  return Promise.resolve(bytes.buffer)
}
require('node:readline').createInterface({ input: process.stdin }).on('line', async (line) => {
  const request = JSON.parse(line)
  for (const [name, text] of Object.entries(request.data)) data.set(name, Buffer.from(text, 'base64'))
  try {
    const value = await vm.runInContext(request.script, context, { timeout: 20000 })
    console.log(JSON.stringify({ value: typeof value === 'string' ? value : '' }))
  } catch (error) {
    console.log(JSON.stringify({ error: String(error) }))
  }
})
"""

/** The codec script in `node`, in place of the sandbox of Android. */
internal class Node : JsRuntime {
    private val process = ProcessBuilder("node", "-e", HARNESS).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val input = process.outputStream.bufferedWriter()
    private val output = process.inputStream.bufferedReader()
    private val data = mutableMapOf<String, ByteArray>()
    override val namedData = true

    override fun provide(name: String, bytes: ByteArray) {
        data[name] = bytes
    }

    override suspend fun evaluate(script: String): String {
        val line = buildJsonObject {
            put("script", script)
            putJsonObject("data") { data.forEach { (name, bytes) -> put(name, Base64.getEncoder().encodeToString(bytes)) } }
        }
        data.clear()
        // Cancellation by the watchdog kills the process, which ends the read.
        return kotlinx.coroutines.suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { close() }
            thread {
                val answer = runCatching {
                    input.write("$line\n")
                    input.flush()
                    Json.parseToJsonElement(output.readLine()!!).jsonObject
                }
                waiting.resumeWith(answer.mapCatching { it["value"]?.jsonPrimitive?.content ?: error(it["error"].toString()) }
                    .recoverCatching { throw if (process.isAlive) it else RuntimeLost(cause = it) })
            }
        }
    }

    override fun close() {
        process.destroyForcibly()
    }
}

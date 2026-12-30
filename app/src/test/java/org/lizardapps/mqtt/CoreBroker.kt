package org.lizardapps.mqtt

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/** A mosquitto of the test, on 127.0.0.1 and a free port. [extra] is added to its configuration. */
class CoreBroker(private val extra: (CoreBroker) -> String = { "allow_anonymous true" }) : AutoCloseable {
    val dir: File = Files.createTempDirectory("broker").toFile()
    /** Fixed once it has started, so that it can stop and come back. */
    var port = freePort()
        private set
    private var started = false
    private var process: Process? = null

    fun start(): CoreBroker {
        for (attempt in 1..5) {
            val config = File(dir, "m.conf")
            config.writeText("listener $port 127.0.0.1\n${extra(this)}\nmax_queued_messages 0\npersistence false\n")
            val p = ProcessBuilder("mosquitto", "-c", config.path).redirectErrorStream(true).redirectOutput(File(dir, "log")).start()
            process = p
            for (i in 1..200) {
                if (!p.isAlive) break
                if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess && p.isAlive) { started = true; return this }
                Thread.sleep(20)
            }
            stop()
            // Somebody took the port after it was chosen.
            if (started || "Address already in use" !in File(dir, "log").readText()) break
            port = freePort()
        }
        error("mosquitto did not start: " + File(dir, "log").readText())
    }

    fun stop() {
        process?.apply { destroy(); waitFor() }
        process = null
    }

    override fun close() {
        stop()
        dir.deleteRecursively()
    }

    fun run(vararg command: String, input: String? = null) {
        val p = ProcessBuilder(*command).directory(dir).redirectErrorStream(true).redirectOutput(File(dir, "out")).start()
        p.outputStream.use { if (input != null) it.write(input.toByteArray()) }
        check(p.waitFor() == 0) { command.joinToString(" ") + ": " + File(dir, "out").readText() }
    }

    companion object {
        fun freePort() = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }
}

/** mosquitto never refuses a subscription by its ACL: this one, for MQTT 5, refuses the filters that begin with [refused]. */
class CoreRefusingBroker(private val refused: String) : AutoCloseable {
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val port = server.localPort

    init {
        kotlin.concurrent.thread(isDaemon = true) { runCatching { server.accept().use { serve(it) } } }
    }

    private fun serve(socket: Socket) {
        val input = java.io.DataInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        while (true) {
            val type = input.readUnsignedByte() shr 4
            var length = 0
            var shift = 0
            do { val b = input.readUnsignedByte(); length += (b and 127) shl shift; shift += 7 } while (b > 127)
            val body = ByteArray(length).also(input::readFully)
            when (type) {
                1 -> out.write(byteArrayOf(0x20, 3, 0, 0, 0))                                   // CONNACK
                // SUBSCRIBE: packet id, properties (shorter than 128 bytes here), one filter.
                8 -> {
                    val at = 3 + body[2]
                    val filter = String(body, at + 2, body[at + 1].toInt())
                    out.write(byteArrayOf(0x90.toByte(), 4, body[0], body[1], 0, if (filter.startsWith(refused)) 0x87.toByte() else 0))
                }
                12 -> out.write(byteArrayOf(0xD0.toByte(), 0))
                14 -> return
            }
        }
    }

    override fun close() = server.close()
}

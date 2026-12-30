package org.lizardapps.mqtt.codec

/** One JavaScript context with nothing in it but the language. */
internal interface JsRuntime {
    /** Whether [provide] can be used. */
    val namedData: Boolean

    /** For `android.consumeNamedDataAsArrayBuffer(name)` in the next script. */
    fun provide(name: String, bytes: ByteArray)

    /** The value of the script, waiting for it if it is a promise. */
    suspend fun evaluate(script: String): String

    /** Stops whatever is running and frees the context. */
    fun close()
}

/** This phone cannot run the codec. */
internal class NoEngine : Exception()

/** The context does not exist any more: another one is needed. */
internal class RuntimeLost(val memory: Boolean = false, cause: Throwable? = null) : Exception(cause)

/** The answer does not fit in the limit of the engine. The context goes on working. */
internal class ResultTooBig(cause: Throwable? = null) : Exception(cause)

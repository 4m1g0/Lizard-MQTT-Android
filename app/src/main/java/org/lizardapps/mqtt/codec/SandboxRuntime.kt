package org.lizardapps.mqtt.codec

import android.content.Context
import androidx.javascriptengine.EvaluationResultSizeLimitExceededException
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.IsolateTerminatedException
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.MemoryLimitExceededException
import androidx.javascriptengine.SandboxDeadException
import androidx.javascriptengine.SandboxUnsupportedException
import com.google.common.util.concurrent.ListenableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

private const val MAX_HEAP_BYTES = 256L shl 20
private const val MAX_RESULT_BYTES = 64 shl 20

/** `androidx.javascriptengine`, that is, the V8 of the Android System WebView in a process of its own. */
internal object Sandbox {
    private val lock = Mutex()

    /** Android allows only one for each process. */
    private var sandbox: JavaScriptSandbox? = null

    suspend fun runtime(context: Context): JsRuntime {
        if (!JavaScriptSandbox.isSupported()) throw NoEngine()
        val box = try {
            lock.withLock { sandbox ?: JavaScriptSandbox.createConnectedInstanceAsync(context).await().also { sandbox = it } }
        } catch (e: SandboxUnsupportedException) {
            throw NoEngine()
        }
        // Without them the script cannot be sent, or its answers, which are promises, cannot be read.
        if (!box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN) ||
            !box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)
        ) {
            throw NoEngine()
        }
        val parameters = IsolateStartupParameters()
        parameters.maxEvaluationReturnSizeBytes = MAX_RESULT_BYTES
        if (box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) parameters.maxHeapSizeBytes = MAX_HEAP_BYTES
        return Isolate(box, box.createIsolate(parameters))
    }

    fun close() {
        sandbox?.close()
        sandbox = null
    }

    private class Isolate(private val box: JavaScriptSandbox, private val isolate: JavaScriptIsolate) : JsRuntime {
        override val namedData = box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER)
        private var dead = false

        override fun provide(name: String, bytes: ByteArray) = isolate.provideNamedData(name, bytes)

        override suspend fun evaluate(script: String): String = try {
            isolate.evaluateJavaScriptAsync(script).await()
        } catch (e: EvaluationResultSizeLimitExceededException) {
            throw ResultTooBig(e)
        } catch (e: MemoryLimitExceededException) {
            throw RuntimeLost(memory = true, e)
        } catch (e: SandboxDeadException) {
            dead = true
            throw RuntimeLost(cause = e)
        } catch (e: IsolateTerminatedException) {
            throw RuntimeLost(cause = e)
        }

        override fun close() {
            isolate.close()
            // Where an isolate cannot be terminated, closing it leaves its script running: only the death of the sandbox stops it.
            if ((dead || !box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION)) && sandbox === box) Sandbox.close()
        }
    }
}

private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { waiting ->
    addListener({
        try {
            waiting.resume(get())
        } catch (e: ExecutionException) {
            waiting.resumeWithException(e.cause ?: e)
        } catch (e: CancellationException) {
            waiting.cancel(e)
        }
    }, Runnable::run)
    waiting.invokeOnCancellation { cancel(false) }
}

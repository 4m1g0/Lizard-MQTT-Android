package org.lizardapps.mqtt.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.lizardapps.mqtt.Link.CONNECTED
import org.lizardapps.mqtt.Link.CONNECTING
import org.lizardapps.mqtt.Link.DISCONNECTED
import org.lizardapps.mqtt.Link.RECONNECTING
import org.lizardapps.mqtt.Outgoing
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.ServerCertificate
import org.lizardapps.mqtt.Status
import org.lizardapps.mqtt.Subscription
import org.lizardapps.mqtt.validFilter
import org.lizardapps.mqtt.validTopic
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArraySet

private const val RETRY_MS = 3000L
private const val END_TIMEOUT_MS = 1000L

/** One connection, from [start] to [stop], with its reconnections. Everything here runs in the thread of [scope], which is a single one. */
class MqttLink(
    private val options: Options, subscriptions: List<Subscription>, private val scope: CoroutineScope, private val texts: Texts,
    private val incoming: Incoming, private val onStatus: (Status) -> Unit,
) {
    private class Temporary(val ready: CompletableFuture<*>) { var count = 0 }

    private val wanted = LinkedHashMap<String, Int>().apply { subscriptions.forEach { put(it.topic, it.qos) } }
    private val refused = LinkedHashSet<String>()
    private val temporary = HashMap<String, Temporary>()
    private val publishing = HashSet<CompletableDeferred<Unit>>()
    /** Told, with the reason, when the connection drops or is closed. */
    val drops = CopyOnWriteArraySet<(String) -> Unit>()
    private val retry = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private var wire: Wire? = null
    private var state = CONNECTING
    private var error: String? = null
    private var certificate: ServerCertificate? = null

    val connected get() = state == CONNECTED
    val protocolVersion get() = options.profile.protocolVersion

    private fun emit() = onStatus(Status(state, error, refused.toList(), certificate))

    fun start() {
        emit()
        job = scope.launch { run() }
    }

    private suspend fun run() {
        var ever = false
        while (true) {
            val lost = CompletableDeferred<Throwable>()
            var up = false
            val attempt = options.wire(incoming) { lost.complete(it) }
            try {
                val done = CompletableDeferred<Unit>()
                val connecting = attempt.connect()
                connecting.whenComplete { _, e -> if (e == null) done.complete(Unit) else done.completeExceptionally(e) }
                try {
                    done.await()
                } finally {
                    // Stopped while connecting: it is closed as soon as it is open.
                    if (!done.isCompleted) connecting.whenComplete { _, e -> if (e == null) attempt.disconnect() }
                }
                up = true
                ever = true
                wire = attempt
                state = CONNECTED
                error = null
                certificate = null
                emit()
                for ((filter, qos) in wanted) scope.launch { resubscribe(attempt, filter, qos) }
                throw lost.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                wire = null
                refused.clear()
                error = connectionError(e, options.profile, up, texts)
                certificate = if (!up && isCertificateRefusal(e)) options.presented else null
                // Once it has been connected it may be the network of a hotel: it goes on trying.
                val final = !up && (isFinalRefusal(e) || certificate != null && !ever)
                state = if (final) DISCONNECTED else RECONNECTING
                if (up) abort(texts(R.string.core_dropped_lost))
                emit()
                if (final) return
            }
            retry.tryReceive()
            withTimeoutOrNull(RETRY_MS) { retry.receive() }
        }
    }

    /** The network changed: there is no reason to wait. */
    fun retryNow() {
        if (state == RECONNECTING) retry.trySend(Unit)
    }

    suspend fun stop() {
        job?.cancel()
        val open = wire
        wire = null
        state = DISCONNECTED
        abort(texts(R.string.core_dropped_closed))
        open?.let { w -> withTimeoutOrNull(END_TIMEOUT_MS) { runCatching { w.disconnect().await() } } }
    }

    private fun abort(reason: String) {
        temporary.clear()
        drops.toList().forEach { it(reason) }
        publishing.toList().forEach { it.completeExceptionally(texts.problem(R.string.core_not_confirmed, reason)) }
        publishing.clear()
    }

    private suspend fun resubscribe(on: Wire, filter: String, qos: Int) {
        try {
            on.subscribe(filter, qos).await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // If the connection dropped, the status says so and the next connection tries again.
            if (wire !== on || filter !in wanted) return
            refused += filter
            if (!isSubscribeRefusal(e)) error = texts(R.string.core_subscribe_failed, filter, brokerReason(e, texts))
            emit()
        }
    }

    /** While it is not connected it is only remembered. */
    suspend fun subscribe(subscription: Subscription) {
        val (filter, qos) = subscription
        if (!validFilter(filter)) throw texts.problem(R.string.core_bad_filter, filter)
        wanted[filter] = qos
        val on = wire ?: return
        try {
            on.subscribe(filter, qos).await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isSubscribeRefusal(e)) throw texts.problem(R.string.core_subscribe_lost, filter)
            wanted.remove(filter)
            throw texts.problem(R.string.core_subscribe_refused, filter, brokerReason(e, texts))
        }
        if (refused.remove(filter)) emit()
    }

    suspend fun unsubscribe(filter: String) {
        wanted.remove(filter)
        if (refused.remove(filter)) emit()
        val on = wire ?: return
        if (filter in temporary) return
        try {
            on.unsubscribe(filter).await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // After a drop there is nothing left to undo: it will not be subscribed again.
            if (wire === on) throw texts.problem(R.string.core_unsubscribe_failed, filter, brokerReason(e, texts))
        }
    }

    /** Makes sure that what matches [filter] arrives. Returns what undoes it. */
    suspend fun borrow(filter: String, qos: Int): () -> Unit {
        val on = wire ?: throw texts.problem(R.string.core_not_connected)
        var entry = temporary[filter]
        if (entry == null) {
            if (wanted.keys.any { it !in refused && !it.startsWith("\$share/") && filterCovers(it, filter) }) return {}
            entry = Temporary(on.subscribe(filter, qos)).also { temporary[filter] = it }
        }
        entry.count++
        val mine = entry
        val release = {
            if (temporary[filter] === mine && --mine.count == 0) {
                temporary.remove(filter)
                if (filter !in wanted) wire?.unsubscribe(filter)
            }
            Unit
        }
        var ready = false
        try {
            // A copy of the future: giving up here must not cancel what others wait for.
            mine.ready.thenApply { }.await()
            ready = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw texts.problem(R.string.core_subscribe_response, filter, brokerReason(e, texts))
        } finally {
            if (!ready) release()
        }
        return release
    }

    suspend fun publish(message: Outgoing) {
        if (!validTopic(message.topic)) throw texts.problem(R.string.core_bad_topic, message.topic)
        val on = wire ?: throw texts.problem(R.string.core_not_connected)
        val done = CompletableDeferred<Unit>()
        publishing += done
        try {
            val sent = try { on.publish(message) } catch (e: IllegalArgumentException) { throw texts.problem(R.string.core_not_published, message.topic, e.message.orEmpty()) }
            sent.whenComplete { _, e ->
                if (e == null) done.complete(Unit) else done.completeExceptionally(texts.problem(R.string.core_not_published, message.topic, brokerReason(e, texts)))
            }
            done.await()
        } finally {
            publishing -= done
        }
    }
}

/** True if every topic that matches the filter [inner] also matches the filter [outer]. Both must be valid. */
fun filterCovers(outer: String, inner: String): Boolean {
    if (inner.startsWith("$") && (outer.startsWith("#") || outer.startsWith("+"))) return false
    // '#' and '+/#' both match every topic that does not start with '$'.
    if (inner == "#") return outer == "#" || outer == "+/#"
    val o = outer.split("/")
    val i = inner.split("/")
    for ((level, part) in o.withIndex()) {
        if (part == "#") return true
        if (level >= i.size || i[level] == "#" || part != "+" && part != i[level]) return false
    }
    return o.size == i.size
}

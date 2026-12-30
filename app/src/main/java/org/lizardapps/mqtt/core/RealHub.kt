package org.lizardapps.mqtt.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.Decoded
import org.lizardapps.mqtt.Encoded
import org.lizardapps.mqtt.Hub
import org.lizardapps.mqtt.Language
import org.lizardapps.mqtt.Link
import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.Outgoing
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.Profile
import org.lizardapps.mqtt.ProtoField
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.RepeatStatus
import org.lizardapps.mqtt.Schema
import org.lizardapps.mqtt.SchemaInfo
import org.lizardapps.mqtt.Session
import org.lizardapps.mqtt.Settings
import org.lizardapps.mqtt.Status
import org.lizardapps.mqtt.Step
import org.lizardapps.mqtt.Subscription
import org.lizardapps.mqtt.topicMatches
import org.lizardapps.mqtt.validFilter
import org.lizardapps.mqtt.validTopic
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private const val BATCH_MS = 200L
private const val MIN_PERIOD_MS = 10L
private const val MAX_SESSION_FILE = 512L * 1024 * 1024
private const val MAX_READ = 16L * 1024 * 1024
private const val CSV_CHUNK = 500

/** The hub of the program: it lives as long as the process. [scope] runs in the main thread. */
class RealHub(
    context: Context, private val codec: Codec, private val scope: CoroutineScope, box: SecretBox = KeystoreBox(), dir: File = context.filesDir,
) : Hub {
    private val app = context.applicationContext
    private val texts = Texts { id, args -> Language.wrap(app).getString(id, *args) }
    private val store = Store(dir, box, texts)
    private val disk = Mutex()

    /** What a connection has, apart from the profile. The messages wait in [pending] until the next batch. */
    private class Conn {
        var session = Session()
        var link: MqttLink? = null
        private var nextId = 1L
        private var pending = ArrayList<Message>()
        /** Told of each message as it arrives, in a network thread. */
        val listeners = CopyOnWriteArrayList<(Message) -> Unit>()

        @Synchronized fun add(make: (Long) -> Message): Message = make(nextId++).also { pending.add(it) }
        @Synchronized fun take(): List<Message> = pending.also { pending = ArrayList() }
    }

    private val conns = HashMap<String, Conn>()
    @Volatile private var scheduled = false
    /** Messages received since the start, for the notification. */
    @Volatile var received = 0L
        private set

    override val profiles = MutableStateFlow(store.profiles().map { it.withSecrets() })
    override val status = MutableStateFlow(emptyMap<String, Status>())
    override val schemas = MutableStateFlow(store.schemas())
    override val schemaInfo = MutableStateFlow(emptyMap<String, SchemaInfo>())
    override val settings = MutableStateFlow(store.settings())
    override val repeats = MutableStateFlow(emptyList<RepeatStatus>())
    override val version = MutableStateFlow(0L)
    override val notices = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** Rules and schemas are in the codec when this ends. */
    private val codecReady: Job

    init {
        store.notices.forEach(::notice)
        codecReady = scope.launch {
            giveRules()
            loadSchemas()
        }
        scope.launch { codec.problems.collect { codecNotice(it) } }
        app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch { conns.values.forEach { it.link?.retryNow() } }
            }
        })
    }

    private fun Profile.withSecrets() = copy(hasPassword = store.hasSecret(id, PASSWORD), hasKey = store.hasSecret(id, KEY))

    private var codecSaid: String? = null

    /** The codec can fail on every batch, on a phone with an old WebView: it is said once. */
    private fun codecNotice(text: String) {
        if (text == codecSaid) return
        codecSaid = text
        notice(text)
    }

    /** What the codec answers, or [otherwise] if it cannot work, which is told in a notice. */
    private suspend fun <T> withCodec(otherwise: (String) -> T, ask: suspend () -> T): T = try {
        ask()
    } catch (e: Exception) {
        rethrowCancel(e)
        val error = e.message ?: e.javaClass.simpleName
        codecNotice(error)
        otherwise(error)
    }

    private suspend fun giveRules() = withCodec({}) { codec.setRules(settings.value.rules) }

    private fun rethrowCancel(e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }

    /** A notice is kept until somebody is there to show it. */
    private fun notice(text: String) {
        scope.launch {
            notices.subscriptionCount.first { it > 0 }
            notices.emit(text)
        }
    }

    private suspend fun <T> onDisk(block: () -> T): T = disk.withLock {
        withContext(Dispatchers.IO) {
            try { block() } catch (e: IOException) { throw texts.problem(R.string.core_file_write, e.message.orEmpty()) }
        }
    }

    // ── Messages ──

    private fun conn(id: String) = conns.getOrPut(id) { Conn() }

    override fun session(profileId: String) = conn(profileId).session

    private fun schedule() {
        if (scheduled) return
        scheduled = true
        scope.launch { delay(BATCH_MS); flush() }
    }

    /** Puts what has arrived in the sessions. */
    private fun flush() {
        scheduled = false
        var changed = false
        for (c in conns.values) {
            val batch = c.take()
            if (batch.isEmpty()) continue
            add(c, batch)
            changed = true
        }
        if (changed) version.value++
    }

    private fun add(c: Conn, batch: List<Message>) {
        val (messages, bytes) = limits()
        c.session.add(batch, messages, bytes)
    }

    /** Those of the settings, and no more than what the heap of this phone can hold among all the connections. */
    private fun limits(): Pair<Int, Long> {
        val heapMb = app.getSystemService(ActivityManager::class.java).memoryClass
        val used = conns.values.count { it.session.messages.isNotEmpty() || it.link != null }.coerceAtLeast(1)
        val s = settings.value
        return minOf(s.maxMessages, heapMb * 500) to minOf(s.maxMemoryMb * MB, heapMb * MB / 3 / used)
    }

    override fun clear(id: String) {
        val c = conn(id)
        c.take()
        c.session = Session()
        version.value++
    }

    // ── Profiles and connections ──

    private fun profile(id: String) = profiles.value.firstOrNull { it.id == id } ?: throw texts.problem(R.string.core_no_profile)
    private fun isOffline(id: String) = status.value[id]?.link == Link.OFFLINE

    private fun saved(id: String): Profile = profile(id).also { if (isOffline(id)) throw texts.problem(R.string.core_offline_profile) }

    private suspend fun persistProfiles() {
        val all = profiles.value.filterNot { isOffline(it.id) }
        onDisk { store.saveProfiles(all) }
    }

    private fun put(profile: Profile) = profiles.update { all ->
        if (all.any { it.id == profile.id }) all.map { if (it.id == profile.id) profile else it } else all + profile
    }

    override suspend fun saveProfile(profile: Profile, password: String?, keyPem: String?): Profile {
        if (profile.id.isNotEmpty() && isOffline(profile.id)) throw texts.problem(R.string.core_offline_profile)
        val host = profile.host.trim()
        val old = profiles.value.firstOrNull { it.id == profile.id }
        val clean = profile.copy(
            id = profile.id.ifEmpty { UUID.randomUUID().toString() }, host = host, name = profile.name.trim().ifEmpty { host },
            // What was accepted was the certificate of another broker.
            trusted = if (old != null && (old.host != host || old.port != profile.port)) "" else profile.trusted,
        )
        profileProblem(clean, texts)?.let { throw Problem(it) }
        if (clean.caPem.isNotBlank()) Pem.certificates(clean.caPem, texts)
        if (clean.certPem.isNotBlank()) Pem.certificates(clean.certPem, texts)
        if (!keyPem.isNullOrEmpty()) Pem.privateKey(keyPem, texts)
        val before = profiles.value.firstOrNull { it.id == clean.id }
        onDisk { store.setSecret(clean.id, PASSWORD, password); store.setSecret(clean.id, KEY, keyPem) }
        val result = clean.withSecrets()
        put(result)
        persistProfiles()
        val link = conns[result.id]?.link
        if (link != null && before != null) {
            for (gone in before.subscriptions.filter { old -> result.subscriptions.none { it.topic == old.topic } }) link.unsubscribe(gone.topic)
            for (new in result.subscriptions - before.subscriptions.toSet()) link.subscribe(new)
        }
        return result
    }

    override suspend fun removeProfile(id: String) {
        val offline = isOffline(id)
        stopLink(id)
        repeats.value.filter { it.profileId == id }.forEach { stopRepeat(it.id) }
        conns.remove(id)
        status.update { it - id }
        profiles.update { all -> all.filterNot { it.id == id } }
        if (!offline) {
            onDisk { store.setSecret(id, PASSWORD, ""); store.setSecret(id, KEY, "") }
            persistProfiles()
        }
        version.value++
    }

    private suspend fun stopLink(id: String) {
        val c = conns[id] ?: return
        val link = c.link ?: return
        c.link = null
        link.stop()
    }

    override suspend fun connect(id: String) {
        val profile = saved(id)
        val options = withContext(Dispatchers.IO) { Options(profile, store.secret(id, PASSWORD), store.secret(id, KEY), texts) }
        stopLink(id)
        // Removed or connected again while the certificates were read.
        if (profiles.value.none { it.id == id } || conns[id]?.link != null) return
        val c = conn(id)
        lateinit var link: MqttLink
        val incoming = Incoming { topic, payload, qos, retain, properties ->
            val m = c.add { Message(it, topic, System.currentTimeMillis(), false, qos, retain, false, payload, properties) }
            synchronized(this) { received++ }
            c.listeners.forEach { it(m) }
            schedule()
        }
        link = MqttLink(options, profile(id).subscriptions, scope, texts, incoming) { s -> if (c.link === link) status.update { it + (id to s) } }
        c.link = link
        link.start()
        startService()
    }

    private fun startService() {
        try {
            app.startService(Intent(app, ConnectionService::class.java))
        } catch (_: IllegalStateException) {
            // In the background Android does not allow it: the connection goes on while the process does.
        }
    }

    override suspend fun disconnect(id: String) {
        if (isOffline(id)) return
        stopLink(id)
        if (id in status.value) status.update { it + (id to Status()) }
    }

    override suspend fun trust(id: String, fingerprint: String) {
        // Only what the user has in front.
        if (status.value[id]?.certificate?.fingerprint != fingerprint) return
        put(saved(id).copy(trusted = fingerprint))
        persistProfiles()
        connect(id)
    }

    suspend fun disconnectAll() = conns.keys.toList().forEach { disconnect(it) }

    private suspend fun saveSubscriptions(id: String, change: (List<Subscription>) -> List<Subscription>) {
        put(profile(id).let { it.copy(subscriptions = change(it.subscriptions)) })
        persistProfiles()
    }

    override suspend fun subscribe(id: String, subscription: Subscription) {
        saved(id)
        if (!validFilter(subscription.topic)) throw texts.problem(R.string.core_bad_filter, subscription.topic)
        conns[id]?.link?.subscribe(subscription)
        saveSubscriptions(id) { all -> all.filterNot { it.topic == subscription.topic } + subscription }
    }

    override suspend fun unsubscribe(id: String, topic: String) {
        saved(id)
        conns[id]?.link?.unsubscribe(topic)
        saveSubscriptions(id) { all -> all.filterNot { it.topic == topic } }
    }

    // ── Publishing ──

    private fun link(id: String) = conns[id]?.link?.takeIf { it.connected } ?: throw texts.problem(R.string.core_not_connected)

    private fun check(message: Outgoing) {
        if (!validTopic(message.topic)) throw texts.problem(R.string.core_bad_topic, message.topic)
        val data = message.properties?.correlationData.orEmpty()
        if (data.length % 2 != 0 || data.any { it.digitToIntOrNull(16) == null }) throw texts.problem(R.string.core_bad_correlation)
    }

    private suspend fun send(c: Conn, link: MqttLink, message: Outgoing) {
        val time = System.currentTimeMillis()
        link.publish(message)
        val properties = message.properties.takeIf { link.protocolVersion == 5 }
        c.add { Message(it, message.topic, time, true, message.qos, message.retain, false, message.payload.copyOf(), properties) }
        schedule()
    }

    override suspend fun publish(id: String, message: Outgoing) {
        check(message)
        send(conn(id), link(id), message)
    }

    override suspend fun request(id: String, message: Outgoing, answer: String, timeoutMs: Long): Message {
        check(message)
        if (!validFilter(answer)) throw texts.problem(R.string.core_bad_filter, answer)
        val link = link(id)
        val c = conn(id)
        val result = CompletableDeferred<Message>()
        val listener = { m: Message ->
            // Retained ones are old answers; the request coming back through a wider filter is not one either.
            if (!m.retain && topicMatches(answer, m.topic) && !(m.topic == message.topic && answer != message.topic && m.payload.contentEquals(message.payload))) {
                result.complete(m)
            }
            Unit
        }
        val drop = { reason: String -> result.completeExceptionally(texts.problem(R.string.core_no_response_dropped, reason)); Unit }
        var release: (() -> Unit)? = null
        link.drops.add(drop)
        try {
            return withTimeoutOrNull(timeoutMs) {
                release = link.borrow(answer, message.qos)
                c.listeners.add(listener)
                send(c, link, message)
                result.await()
            }?.also { flush() } ?: throw texts.problem(R.string.core_no_response, answer, timeoutMs.toInt())
        } finally {
            c.listeners.remove(listener)
            link.drops.remove(drop)
            release?.invoke()
        }
    }

    // ── Repeating ──

    private val repeating = HashMap<String, Job>()

    override suspend fun repeat(id: String, message: Outgoing, body: Body, everyMs: Long, count: Int) {
        check(message)
        val link = link(id)
        val c = conn(id)
        val repeatId = UUID.randomUUID().toString()
        val period = everyMs.coerceAtLeast(MIN_PERIOD_MS)
        repeats.update { it + RepeatStatus(repeatId, id, message.topic, 0, count, period) }
        var sent = 0
        var drop: (String) -> Unit = {}
        fun finish(error: String?) {
            link.drops.remove(drop)
            repeating.remove(repeatId)
            repeats.update { all ->
                if (error == null) all.filterNot { it.id == repeatId } else all.map { if (it.id == repeatId) it.copy(sent = sent, error = error) else it }
            }
        }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                codecReady.join()
                var due = System.nanoTime()
                var told = 0L
                while (true) {
                    // A file goes as it was read: there is nothing to encode again.
                    val payload = if (body.format == "file") message.payload else when (val encoded = codec.encode(body)) {
                        is Encoded.Ok -> encoded.payload
                        is Encoded.Bad -> return@launch finish(encoded.error)
                    }
                    send(c, link, Outgoing(message.topic, payload, message.qos, message.retain, message.properties))
                    sent++
                    if (count > 0 && sent >= count) return@launch finish(null)
                    if (System.nanoTime() - told >= BATCH_MS * 1_000_000) {
                        told = System.nanoTime()
                        repeats.update { all -> all.map { if (it.id == repeatId) it.copy(sent = sent) else it } }
                    }
                    // The next one is timed only now, so two sends never overlap.
                    due = maxOf(due + period * 1_000_000, System.nanoTime())
                    delay((due - System.nanoTime()) / 1_000_000)
                }
            } catch (e: Exception) {
                rethrowCancel(e)
                finish(e.message ?: e.javaClass.simpleName)
            }
        }
        drop = { reason -> job.cancel(); finish(texts(R.string.core_repeat_stopped, reason)) }
        link.drops.add(drop)
        repeating[repeatId] = job
        job.start()
    }

    override fun stopRepeat(repeatId: String) {
        repeating.remove(repeatId)?.cancel()
        repeats.update { all -> all.filterNot { it.id == repeatId } }
    }

    // ── Codec ──

    override suspend fun decode(profileId: String, message: Message, step: Step?): Decoded {
        codecReady.join()
        return codec.decode(message.topic, profileId, message.payload, step)
    }

    private fun items(messages: List<Message>) = messages.map { Codec.Item(it.id, it.topic, it.payload) }

    override suspend fun summaries(profileId: String, messages: List<Message>): Map<Long, String> {
        val items = items(messages)
        codecReady.join()
        return withCodec({ emptyMap() }) { codec.summaries(profileId, items) }
    }

    override suspend fun extract(profileId: String, path: String, messages: List<Message>): List<Double?> {
        val items = items(messages)
        codecReady.join()
        return withCodec({ List(items.size) { null } }) { codec.extract(profileId, path, items) }
    }

    override suspend fun encode(body: Body): Encoded {
        codecReady.join()
        return withCodec({ Encoded.Bad(it) }) { codec.encode(body) }
    }

    override suspend fun describeType(schemaId: String, typeName: String): List<ProtoField> {
        codecReady.join()
        return codec.describeType(schemaId, typeName)
    }

    override suspend fun exampleJson(schemaId: String, typeName: String): String {
        codecReady.join()
        return codec.exampleJson(schemaId, typeName)
    }

    override suspend fun saveSettings(settings: Settings) {
        onDisk { store.saveSettings(settings) }
        this.settings.value = settings
        for (c in conns.values) add(c, emptyList())
        codecReady.join()
        giveRules()
        version.value++
    }

    // ── Schemas ──

    private val adding = Mutex()

    private suspend fun loadSchemas() {
        val all = schemas.value
        schemaInfo.value = withCodec({ error -> all.associate { it.id to SchemaInfo(it.id, false, error) } }) {
            codec.setSchemas(all) { schema, path -> File(File(store.schemaDir, schema.id), path).readText() }.associateBy { it.id }
        }
        version.value++
    }

    override suspend fun addSchemas(files: List<Uri>): List<Schema> = addFound {
        val chosen = LinkedHashMap<String, ByteArray>()
        var total = 0L
        for (uri in files) {
            val name = displayName(uri).substringAfterLast('/')
            if (SchemaFiles.kindOf(name) == null) continue
            val bytes = read(uri, SchemaFiles.MAX_BYTES - total)
            total += bytes.size
            chosen[name] = bytes
        }
        if (chosen.size > SchemaFiles.MAX_FILES) throw tooMany()
        chosen
    }

    override suspend fun addSchemaFolder(folder: Uri): List<Schema> = addFound {
        val chosen = LinkedHashMap<String, ByteArray>()
        var total = 0L
        var seen = 0
        fun walk(document: String, prefix: String, depth: Int) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, document)
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE)
            val all = app.contentResolver.query(children, columns, null, null, null)?.use { c ->
                buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getString(1).orEmpty(), c.getString(2))) }
            }.orEmpty()
            for ((id, name, type) in all) {
                // A folder that holds far more than schemas, such as the whole storage, is not walked to its end.
                if (++seen > SchemaFiles.MAX_FILES * 10 || depth > 32) throw tooMany()
                if ('/' in name || name == "." || name == "..") continue
                if (type == DocumentsContract.Document.MIME_TYPE_DIR) walk(id, "$prefix$name/", depth + 1)
                else if (SchemaFiles.kindOf(name) != null) {
                    val bytes = read(DocumentsContract.buildDocumentUriUsingTree(folder, id), SchemaFiles.MAX_BYTES - total)
                    total += bytes.size
                    chosen[prefix + name] = bytes
                    if (chosen.size > SchemaFiles.MAX_FILES) throw tooMany()
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(folder), "", 0)
        chosen
    }

    private fun tooMany() = texts.problem(R.string.core_schema_limits, SchemaFiles.MAX_FILES, (SchemaFiles.MAX_BYTES / MB).toInt())

    private suspend fun addFound(gather: () -> Map<String, ByteArray>): List<Schema> {
        codecReady.join()
        adding.withLock {
            val found = withContext(Dispatchers.IO) { reading { SchemaFiles.build(gather()) } }
            if (found.isEmpty()) throw texts.problem(R.string.core_schema_none)
            val all = schemas.value.toMutableList()
            val added = ArrayList<Schema>()
            onDisk {
                for (f in found) {
                    // One with the same name takes its place and its id, so that the rules go on working.
                    val old = all.indexOfFirst { s -> s.kind == f.kind && s.name == f.name && added.none { it.id == s.id } }
                    val id = if (old < 0) UUID.randomUUID().toString() else all[old].id
                    val schema = Schema(id, f.kind, f.name, f.entry, f.files.keys.toList())
                    val temporary = File(store.schemaDir, "$id.new")
                    temporary.deleteRecursively()
                    for ((path, content) in f.files) File(temporary, path).apply { parentFile!!.mkdirs() }.writeBytes(content)
                    val target = File(store.schemaDir, id)
                    target.deleteRecursively()
                    if (!temporary.renameTo(target)) throw IOException(target.name)
                    if (old < 0) all.add(schema) else all[old] = schema
                    added.add(schema)
                }
                store.saveSchemas(all)
            }
            schemas.value = all
            loadSchemas()
            return added
        }
    }

    override suspend fun removeSchema(id: String) {
        codecReady.join()
        adding.withLock {
            val all = schemas.value.filterNot { it.id == id }
            if (all.size == schemas.value.size) return
            onDisk { store.saveSchemas(all); File(store.schemaDir, id).deleteRecursively() }
            schemas.value = all
            loadSchemas()
        }
    }

    // ── Files ──

    private fun <T> reading(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw texts.problem(R.string.core_file_read, e.message.orEmpty())
    } catch (e: SecurityException) {
        throw texts.problem(R.string.core_file_read, e.message.orEmpty())
    }

    private fun displayName(uri: Uri): String = reading {
        val queried = if (uri.scheme == "content") app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } else null
        queried ?: uri.lastPathSegment.orEmpty()
    }

    private fun open(uri: Uri) = app.contentResolver.openInputStream(uri) ?: throw IOException(uri.lastPathSegment)

    private fun read(uri: Uri, max: Long): ByteArray = reading {
        open(uri).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > max) throw texts.problem(R.string.core_file_too_large, (max / MB).toInt().coerceAtLeast(1))
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    }

    private fun writing(to: Uri, block: (java.io.OutputStream) -> Unit) {
        try {
            (app.contentResolver.openOutputStream(to, "wt") ?: throw IOException(to.lastPathSegment)).use(block)
        } catch (e: IOException) {
            throw texts.problem(R.string.core_file_write, e.message.orEmpty())
        } catch (e: SecurityException) {
            throw texts.problem(R.string.core_file_write, e.message.orEmpty())
        }
    }

    override suspend fun readFile(from: Uri): ByteArray = withContext(Dispatchers.IO) { read(from, MAX_READ) }

    override suspend fun writeFile(to: Uri, bytes: ByteArray) = withContext(Dispatchers.IO) { writing(to) { it.write(bytes) } }

    override suspend fun export(profileId: String, messages: List<Message>, to: Uri, csv: Boolean) {
        // The list may be a view of the session, which changes.
        val all = messages.toList()
        val name = profiles.value.firstOrNull { it.id == profileId }?.name.orEmpty()
        if (!csv) return withContext(Dispatchers.IO) { writing(to) { out -> out.bufferedWriter().use { SessionFile.writeJsonl(it, name, all) } } }
        val summaries = HashMap<Long, String>()
        for (chunk in all.chunked(CSV_CHUNK)) summaries += summaries(profileId, chunk)
        withContext(Dispatchers.IO) {
            writing(to) { out -> out.bufferedWriter().use { SessionFile.csvHeader(it); SessionFile.csvRows(it, all, summaries) } }
        }
    }

    override suspend fun import(from: Uri): Profile {
        val id = "session-" + UUID.randomUUID()
        val c = Conn()
        var total = 0
        val (messages, bytes) = limits()
        val (name, file) = withContext(Dispatchers.IO) {
            reading {
                val size = app.contentResolver.openAssetFileDescriptor(from, "r")?.use { it.length } ?: -1
                if (size > MAX_SESSION_FILE) throw texts.problem(R.string.core_file_too_large, (MAX_SESSION_FILE / MB).toInt())
                open(from).bufferedReader().use { input ->
                    val chunk = ArrayList<Message>(1000)
                    val name = SessionFile.read(input, texts) {
                        chunk.add(it)
                        total++
                        // The session is not yet anybody's: it can be filled here.
                        if (chunk.size == 1000) { c.session.add(chunk, messages, bytes); chunk.clear() }
                    }
                    c.session.add(chunk, messages, bytes)
                    name
                } to displayName(from)
            }
        }
        val kept = c.session.messages.size
        val title = if (name.isNullOrEmpty()) file else "$name ($file)"
        val profile = Profile(id, if (kept < total) texts(R.string.core_session_partial, title, kept, total) else title, subscriptions = emptyList())
        conns[id] = c
        status.update { it + (id to Status(Link.OFFLINE)) }
        put(profile)
        version.value++
        return profile
    }

    override suspend fun importProfiles(from: Uri): Int {
        val result = withContext(Dispatchers.IO) { ProfileImport.read(read(from, MAX_READ).decodeToString(), texts) }
        var added = 0
        var broken = 0
        for (found in result.found) {
            val p = found.profile
            val known = profiles.value.any { !isOffline(it.id) && it.host.equals(p.host, true) && it.port == p.port && it.username == p.username }
            if (known) continue
            profileProblem(p, texts)?.let { notice("${p.name}: $it"); continue }
            // A certificate or key that cannot be read is left out, not the whole connection.
            fun <T> readable(value: T?, check: (T) -> Unit): T? = value?.takeIf { runCatching { check(it) }.isSuccess }.also { if (value != null && it == null) broken++ }
            val ca = readable(p.caPem.ifEmpty { null }) { Pem.certificates(it, texts) }.orEmpty()
            val cert = readable(p.certPem.ifEmpty { null }) { Pem.certificates(it, texts) }.orEmpty()
            val key = readable(found.keyPem) { Pem.privateKey(it, texts) }
            saveProfile(p.copy(id = "", caPem = ca, certPem = cert), found.password, key)
            added++
        }
        if (result.files + broken > 0) notice(texts(R.string.core_import_files, result.files + broken))
        if (result.passwords > 0) notice(texts(R.string.core_import_passwords, result.passwords))
        return added
    }

    private companion object {
        const val MB = 1024L * 1024
        const val PASSWORD = "password"
        const val KEY = "key"
    }
}

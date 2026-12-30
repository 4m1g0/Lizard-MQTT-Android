package org.lizardapps.mqtt

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * All that the screens can see and ask. The real one is `core.RealHub`; `FakeHub` (debug) invents data for tests and pictures.
 * The suspend functions throw [Problem], whose message is for the user. Everything is called from the main thread and never blocks it.
 */
interface Hub {
    val profiles: StateFlow<List<Profile>>
    val status: StateFlow<Map<String, Status>>
    val schemas: StateFlow<List<Schema>>
    val schemaInfo: StateFlow<Map<String, SchemaInfo>>
    val settings: StateFlow<Settings>
    val repeats: StateFlow<List<RepeatStatus>>
    /** Grows with each batch of messages (at most 5 a second): read [session] again. */
    val version: StateFlow<Long>
    /** Notices that belong to no screen. */
    val notices: SharedFlow<String>

    fun session(profileId: String): Session

    /** [password] and [keyPem]: null = as it was, "" = remove it. Returns it with its id. The changes of a live connection wait for the next one, except the subscriptions. */
    suspend fun saveProfile(profile: Profile, password: String? = null, keyPem: String? = null): Profile
    suspend fun removeProfile(id: String)
    /** Returns when the attempt has begun: the result is in [status]. */
    suspend fun connect(id: String)
    suspend fun disconnect(id: String)
    /** Accepts the certificate in [status], only this one and only for this host and port, and connects again. */
    suspend fun trust(id: String, fingerprint: String)
    /** Changes the live connection and the profile. */
    suspend fun subscribe(id: String, subscription: Subscription)
    suspend fun unsubscribe(id: String, topic: String)

    fun clear(id: String)
    /** Fails at once if it is not connected: nothing is queued. */
    suspend fun publish(id: String, message: Outgoing)
    /** Publishes and gives the first message in [answer] (a filter) that is not retained. */
    suspend fun request(id: String, message: Outgoing, answer: String, timeoutMs: Long): Message
    /** Encodes again for each send. [count] 0 = until it is stopped. */
    suspend fun repeat(id: String, message: Outgoing, body: Body, everyMs: Long, count: Int)
    fun stopRepeat(repeatId: String)

    /** [step] null: by the rules. Never throws because of the content. */
    suspend fun decode(profileId: String, message: Message, step: Step? = null): Decoded
    /** One line for each message, by id, using the rules. */
    suspend fun summaries(profileId: String, messages: List<Message>): Map<Long, String>
    /** The number at [path] in each message, null where there is none. */
    suspend fun extract(profileId: String, path: String, messages: List<Message>): List<Double?>
    suspend fun encode(body: Body): Encoded
    suspend fun describeType(schemaId: String, typeName: String): List<ProtoField>
    suspend fun exampleJson(schemaId: String, typeName: String): String

    /** Files or a folder chosen by the user (`OpenMultipleDocuments`, `OpenDocumentTree`), copied into the program. Each file that nobody imports is an entry. */
    suspend fun addSchemas(files: List<Uri>): List<Schema>
    suspend fun addSchemaFolder(folder: Uri): List<Schema>
    suspend fun removeSchema(id: String)
    suspend fun saveSettings(settings: Settings)

    /** The session file of the desktop version (JSON Lines), or CSV. */
    suspend fun export(profileId: String, messages: List<Message>, to: Uri, csv: Boolean)
    /** Opens a session file as an offline connection. */
    suspend fun import(from: Uri): Profile
    /** The settings.json of MQTT Explorer or the config.json of the desktop version. Returns how many were new. */
    suspend fun importProfiles(from: Uri): Int
    suspend fun readFile(from: Uri): ByteArray
    suspend fun writeFile(to: Uri, bytes: ByteArray)
}

val LocalHub = staticCompositionLocalOf<Hub> { error("no hub") }

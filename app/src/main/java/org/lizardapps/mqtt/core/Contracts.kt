package org.lizardapps.mqtt.core

import kotlinx.coroutines.flow.Flow
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.Decoded
import org.lizardapps.mqtt.Encoded
import org.lizardapps.mqtt.ProtoField
import org.lizardapps.mqtt.Rule
import org.lizardapps.mqtt.Schema
import org.lizardapps.mqtt.SchemaInfo
import org.lizardapps.mqtt.Step

/** Encodes and decodes with the JavaScript codec of the desktop version. Implemented by `codec.JsCodec`. Can be called from any thread. */
interface Codec {
    class Item(val id: Long, val topic: String, val payload: ByteArray)

    suspend fun setRules(rules: List<Rule>)
    /** [read] gives the text of a file of a schema. One that fails does not affect the rest. */
    suspend fun setSchemas(schemas: List<Schema>, read: (Schema, String) -> String): List<SchemaInfo>
    suspend fun decode(topic: String, profileId: String, payload: ByteArray, step: Step?): Decoded
    suspend fun summaries(profileId: String, items: List<Item>): Map<Long, String>
    suspend fun extract(profileId: String, path: String, items: List<Item>): List<Double?>
    suspend fun encode(body: Body): Encoded
    suspend fun describeType(schemaId: String, typeName: String): List<ProtoField>
    suspend fun exampleJson(schemaId: String, typeName: String): String
    /** Told when the engine had to be started again, or that this phone has none. */
    val problems: Flow<String>
}

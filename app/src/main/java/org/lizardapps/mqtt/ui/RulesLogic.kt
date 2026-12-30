package org.lizardapps.mqtt.ui

import org.lizardapps.mqtt.Decoder
import org.lizardapps.mqtt.Nested
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Rule
import org.lizardapps.mqtt.Schema
import org.lizardapps.mqtt.SchemaInfo
import org.lizardapps.mqtt.Session
import org.lizardapps.mqtt.Step
import org.lizardapps.mqtt.TopicNode
import org.lizardapps.mqtt.topicMatches
import org.lizardapps.mqtt.validFilter
import org.lizardapps.mqtt.validTopic
import java.util.UUID

// The pure logic of the rules, as ruleLogic.ts of the desktop version.

fun matchingRule(rules: List<Rule>, connectionId: String, topic: String): Rule? =
    rules.firstOrNull { it.enabled && (it.connectionId == null || it.connectionId == connectionId) && topicMatches(it.topic, topic) }

fun newRule(topic: String, step: Step = Step(), name: String = topic): Rule =
    Rule(UUID.randomUUID().toString(), name, true, topic, null, step.transforms, step.decoder, step.nested)

val Rule.step get() = Step(transforms, decoder, nested)

fun anyIndex(path: String) = path.replace(Regex("\\[\\d+]"), "[*]")

/** True if the field is inside what a nested step with that path decodes. */
private fun isInside(path: String, outer: String) = anyIndex(outer).let { path.startsWith("$it.") || path.startsWith("$it[") }

/**
 * Adds a nested step for that field (any index of the arrays) unless there is one. Paths are always those of the final result, and a field that a
 * nested decoding produced needs its step inside that one.
 */
fun addNested(steps: List<Nested>, fieldPath: String): List<Nested> {
    val path = anyIndex(fieldPath)
    if (steps.any { anyIndex(it.path) == path }) return steps
    val parent = steps.filter { isInside(path, it.path) }.maxByOrNull { it.path.length } ?: return steps + Nested(path)
    return steps.map { if (it === parent) it.copy(nested = addNested(it.nested, path)) else it }
}

fun Rule.withNested(fieldPath: String) = copy(nested = addNested(nested, fieldPath))

/** A text of the resources with its arguments. */
data class RuleProblem(val text: Int, val args: List<String> = emptyList())

private fun usesSchema(decoder: Decoder) = decoder.format == Schema.PROTOBUF || decoder.format == Schema.KAITAI

/** What is missing in a decoder, or null. */
fun decoderProblem(decoder: Decoder, schemas: List<Schema>, info: Map<String, SchemaInfo>): RuleProblem? {
    if (!usesSchema(decoder)) return null
    if (decoder.schemaId.isNullOrEmpty()) return RuleProblem(R.string.rules_choose_schema)
    val schema = schemas.firstOrNull { it.id == decoder.schemaId } ?: return RuleProblem(R.string.rules_schema_removed)
    // Not loaded yet: nothing to say.
    val loaded = info[schema.id] ?: return null
    if (!loaded.ok) return RuleProblem(R.string.rules_schema_errors, listOf(schema.name, loaded.error.orEmpty()))
    if (decoder.format != Schema.PROTOBUF || decoder.typeName in loaded.types) return null
    return if (decoder.typeName.isNullOrEmpty()) RuleProblem(R.string.rules_choose_type) else RuleProblem(R.string.rules_no_type, listOf(schema.name,
        decoder.typeName))
}

fun stepProblems(step: Step, schemas: List<Schema>, info: Map<String, SchemaInfo>): List<RuleProblem> =
    listOfNotNull(decoderProblem(step.decoder, schemas, info)) + step.nested.flatMap {
        listOfNotNull(if (it.path.isEmpty()) RuleProblem(R.string.rules_no_path) else null) + stepProblems(Step(it.transforms, it.decoder, it.nested), schemas,
            info)
    }

/** A decoder that names everything it needs. */
fun complete(decoder: Decoder) = !usesSchema(decoder) || !decoder.schemaId.isNullOrEmpty() && (decoder.format != Schema.PROTOBUF ||
    !decoder.typeName.isNullOrEmpty())

/** What prevents saving: the rest (a schema with errors) is only warned about. */
fun saveProblem(rule: Rule): RuleProblem? {
    if (!validFilter(rule.topic)) return RuleProblem(R.string.rules_bad_filter)
    fun complete(n: Nested): Boolean = n.path.isNotEmpty() && complete(n.decoder) && n.nested.all(::complete)
    return if (complete(rule.decoder) && rule.nested.all(::complete)) null else RuleProblem(R.string.rules_incomplete)
}

/** How many topics with messages of these connections the filter takes. */
fun matchingTopics(sessions: List<Session>, filter: String): Int {
    if (!validFilter(filter)) return 0
    val found = HashSet<String>()
    fun visit(node: TopicNode) {
        if (node.count > 0 && topicMatches(filter, node.topic)) found += node.topic
        node.children.values.forEach(::visit)
    }
    sessions.forEach { s -> s.root.children.values.forEach(::visit) }
    return found.size
}

/** A rule made for one topic goes before the general ones: the first that matches wins. */
fun withRule(rules: List<Rule>, rule: Rule): List<Rule> = when {
    rules.any { it.id == rule.id } -> rules.map { if (it.id == rule.id) rule else it }
    validTopic(rule.topic) -> listOf(rule) + rules
    else -> rules + rule
}

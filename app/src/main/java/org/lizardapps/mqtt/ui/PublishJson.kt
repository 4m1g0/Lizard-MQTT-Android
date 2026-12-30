package org.lizardapps.mqtt.ui

import org.lizardapps.mqtt.ProtoField

// JSON editing that keeps every number and {{placeholder}} as the user wrote it: 64-bit values would be rounded by a parser of numbers.

/** An object is a map by the quoted key, an array is a list, and any other value is its own text. */
private class JsonReader(private val text: String) {
    private var at = 0

    fun document(): Any = value().also { skip(); if (at < text.length) fail() }

    private fun fail(): Nothing {
        val before = text.take(at)
        throw IllegalArgumentException("${before.count { it == '\n' } + 1}:${at - before.lastIndexOf('\n')}")
    }
    private fun skip() { while (at < text.length && text[at] in " \t\r\n") at++ }
    private fun next(c: Char): Boolean { skip(); return (at < text.length && text[at] == c).also { if (it) at++ } }

    private fun value(): Any {
        skip()
        if (text.startsWith("{{", at)) {
            val end = text.indexOf("}}", at)
            if (end < 0) fail()
            return text.substring(at, end + 2).also { at = end + 2 }
        }
        return when (text.getOrNull(at)) {
            '{' -> { at++; LinkedHashMap<String, Any>().also { map ->
                if (!next('}')) {
                    do { skip(); val key = string(); if (!next(':')) fail(); map[key] = value() } while (next(','))
                    if (!next('}')) fail()
                } } }
            '[' -> { at++; ArrayList<Any>().also { list ->
                if (!next(']')) {
                    do { list += value() } while (next(','))
                    if (!next(']')) fail()
                } } }
            '"' -> string()
            else -> LITERAL.matchAt(text, at)?.value?.also { at += it.length } ?: fail()
        }
    }

    private fun string(): String {
        if (text.getOrNull(at) != '"') fail()
        val from = at++
        while (at < text.length) {
            val c = text[at]
            if (c == '"') return text.substring(from, ++at)
            if (c < ' ') fail()
            if (c == '\\') { ESCAPE.matchAt(text, at)?.let { at += it.value.length } ?: fail() } else at++
        }
        fail()
    }

    private companion object {
        val LITERAL = Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?|true|false|null""")
        val ESCAPE = Regex("""\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4})""")
    }
}

private fun StringBuilder.write(value: Any?, indent: String) {
    val inner = "$indent  "
    when {
        value is Map<*, *> && value.isNotEmpty() -> {
            append("{\n")
            value.entries.forEachIndexed { i, (k, v) -> if (i > 0) append(",\n"); append(inner).append(k as String).append(": "); write(v, inner) }
            append('\n').append(indent).append('}')
        }
        value is List<*> && value.isNotEmpty() -> {
            append("[\n")
            value.forEachIndexed { i, v -> if (i > 0) append(",\n"); append(inner); write(v, inner) }
            append('\n').append(indent).append(']')
        }
        value is Map<*, *> -> append("{}")
        value is List<*> -> append("[]")
        else -> append(value as String)
    }
}

private fun written(value: Any) = buildString { write(value, "") }

/** Throws IllegalArgumentException with "line:column" if the text is not JSON. */
fun formatJson(text: String): String = written(JsonReader(text).document())

sealed interface Insertion {
    class Ok(val text: String) : Insertion
    data object NotJson : Insertion
    class NotObject(val name: String?) : Insertion
    class Present(val name: String) : Insertion
}

private fun scalarDefault(field: ProtoField): Any = when {
    field.enumValues != null -> field.enumValues.firstOrNull()?.let { "\"$it\"" } ?: "0"
    field.messageType != null -> LinkedHashMap<String, Any>()
    field.typeName == "string" || field.typeName == "bytes" -> "\"\""
    field.typeName == "bool" -> "false"
    else -> "0"
}

private fun defaultValue(field: ProtoField): Any = when {
    field.mapKey != null -> LinkedHashMap<String, Any>()
    field.repeated -> arrayListOf(scalarDefault(field))
    else -> scalarDefault(field)
}

/** Adds the last field of [chain] (the fields from the root to it). Parents that are missing are created; values already there are kept. */
@Suppress("UNCHECKED_CAST")
fun insertField(text: String, chain: List<ProtoField>): Insertion {
    val root = try { JsonReader(text.ifBlank { "{}" }).document() } catch (_: IllegalArgumentException) { return Insertion.NotJson }
    var target: Any = root
    for ((i, field) in chain.withIndex()) {
        val map = target as? LinkedHashMap<String, Any> ?: return Insertion.NotObject(chain.getOrNull(i - 1)?.name)
        val last = i == chain.lastIndex
        val key = "\"${field.name}\""
        if (key !in map) map[key] = if (last) defaultValue(field) else if (field.repeated) arrayListOf<Any>(LinkedHashMap<String, Any>()) else LinkedHashMap<String, Any>()
        else if (last) return Insertion.Present(field.name)
        var next = map.getValue(key)
        if (field.repeated && next is ArrayList<*> && !last) {
            val list = next as ArrayList<Any>
            if (list.isEmpty()) list += LinkedHashMap<String, Any>()
            next = list[0]
        }
        // A map has no fixed keys: fields of its values go in an entry of their own.
        if (field.mapKey != null && !last && next is LinkedHashMap<*, *>) next = (next as LinkedHashMap<String, Any>).getOrPut("\"key\"") { LinkedHashMap<String, Any>() }
        target = next
    }
    return Insertion.Ok(written(root))
}

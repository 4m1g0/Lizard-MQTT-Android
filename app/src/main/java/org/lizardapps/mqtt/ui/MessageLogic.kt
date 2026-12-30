package org.lizardapps.mqtt.ui

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.Encoded
import org.lizardapps.mqtt.Field
import org.lizardapps.mqtt.Hub
import org.lizardapps.mqtt.Step
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

// The pure logic of the message screen: the same as bytes.ts, fields.ts and publisherBody.ts of the desktop version.

private const val DIGITS = "0123456789abcdef"

fun hexString(bytes: ByteArray, separator: String = " ", from: Int = 0, to: Int = bytes.size): String = buildString((to - from) * (2 + separator.length)) {
    for (i in from until to) {
        if (i > from) append(separator)
        val b = bytes[i].toInt() and 0xFF
        append(DIGITS[b shr 4]).append(DIGITS[b and 15])
    }
}

fun base64String(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

/** The payload as text, or null if it is not UTF-8 or has control characters. */
fun asText(bytes: ByteArray): String? {
    val text = try { bytes.decodeToString(throwOnInvalidSequence = true) } catch (_: CharacterCodingException) { return null }
    return text.takeIf { t -> t.none { it.code < 32 && it != '\t' && it != '\n' && it != '\r' || it.code == 127 } }
}

/** [be] is null where the byte order does not matter. */
data class Inspected(val label: String, val le: String, val be: String? = null)

private const val YEAR_2000_S = 946_684_800L
private const val YEAR_2100_S = 4_102_444_800L
private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

private fun unixTime(value: Long): String? = when (value) {
    in YEAR_2000_S until YEAR_2100_S -> ISO.format(Instant.ofEpochSecond(value))
    in YEAR_2000_S * 1000 until YEAR_2100_S * 1000 -> ISO.format(Instant.ofEpochMilli(value))
    else -> null
}

/** Every reading of the bytes that start at [offset]; only those that fit are given. */
fun inspect(bytes: ByteArray, offset: Int): List<Inspected> {
    if (offset !in bytes.indices) return emptyList()
    val left = bytes.size - offset
    val byte = bytes[offset].toInt() and 0xFF
    val out = mutableListOf(
        Inspected("u8", byte.toString()), Inspected("i8", bytes[offset].toString()), Inspected("binary", byte.toString(2).padStart(8, '0')),
    )
    fun add(label: String, size: Int, read: (ByteBuffer) -> String) {
        if (left < size) return
        fun at(order: ByteOrder) = read(ByteBuffer.wrap(bytes, offset, size).slice().order(order))
        out += Inspected(label, at(ByteOrder.LITTLE_ENDIAN), at(ByteOrder.BIG_ENDIAN))
    }
    add("u16", 2) { (it.getShort(0).toInt() and 0xFFFF).toString() }
    add("i16", 2) { it.getShort(0).toString() }
    add("u32", 4) { it.getInt(0).toUInt().toString() }
    add("i32", 4) { it.getInt(0).toString() }
    add("u64", 8) { it.getLong(0).toULong().toString() }
    add("i64", 8) { it.getLong(0).toString() }
    add("float32", 4) { it.getFloat(0).toString().removeSuffix(".0") }
    add("float64", 8) { it.getDouble(0).toString().removeSuffix(".0") }
    for ((label, size) in listOf("time (u32)" to 4, "time (u64)" to 8)) {
        if (left < size) continue
        fun time(order: ByteOrder): String? {
            val b = ByteBuffer.wrap(bytes, offset, size).slice().order(order)
            return unixTime(if (size == 4) b.getInt(0).toLong() and 0xFFFFFFFFL else b.getLong(0))
        }
        val le = time(ByteOrder.LITTLE_ENDIAN)
        val be = time(ByteOrder.BIG_ENDIAN)
        if (le != null || be != null) out += Inspected(label, le ?: "—", be ?: "—")
    }
    return out
}

/** [ranges]: the positions of the new payload that are different or new. */
data class ByteDiff(val ranges: List<IntRange>, val changed: Int, val added: Int, val removed: Int) {
    val same get() = changed == 0 && added == 0 && removed == 0
}

/** Position by position: an inserted byte makes all that follow different. */
fun diffBytes(before: ByteArray, after: ByteArray): ByteDiff {
    val common = minOf(before.size, after.size)
    val ranges = mutableListOf<IntRange>()
    var changed = 0
    var start = -1
    for (i in 0..after.size) {
        val differs = i < after.size && (i >= common || before[i] != after[i])
        if (differs && i < common) changed++
        if (differs && start < 0) start = i
        if (!differs && start >= 0) { ranges += start until i; start = -1 }
    }
    return ByteDiff(ranges, changed, maxOf(0, after.size - common), maxOf(0, before.size - common))
}

/** The [ranges] are sorted and do not overlap. */
fun inRanges(ranges: List<IntRange>, offset: Int): Boolean =
    ranges.binarySearch { if (offset < it.first) 1 else if (offset > it.last) -1 else 0 } >= 0

/** Rows of the hex view that a byte range [start, end) touches. */
fun rowsOfRange(start: Int, end: Int, perRow: Int): IntRange = start / perRow..maxOf(start, end - 1) / perRow

fun Field.covers(buffer: Int, offset: Int) = this.buffer == buffer && range != null && offset >= range[0] && offset < range[1]

/** The deepest field that contains that byte of that buffer; among equals, the shortest. */
fun deepestFieldAt(root: Field, buffer: Int, offset: Int): Field? {
    var best: Field? = null
    var bestDepth = -1
    var bestLength = 0
    fun visit(node: Field, depth: Int) {
        if (node.covers(buffer, offset)) {
            val length = node.range!![1] - node.range[0]
            if (depth > bestDepth || depth == bestDepth && length < bestLength) { best = node; bestDepth = depth; bestLength = length }
        }
        node.children?.forEach { visit(it, depth + 1) }
    }
    visit(root, 0)
    return best
}

/** The nodes from the root to the one with that path, both included; empty if there is none. */
fun pathChain(root: Field, path: String): List<Field> {
    if (root.path == path) return listOf(root)
    for (child in root.children.orEmpty()) {
        val chain = pathChain(child, path)
        if (chain.isNotEmpty()) return listOf(root) + chain
    }
    return emptyList()
}

/** [key] is unique among the rows. */
class FieldRow(val node: Field, val depth: Int, val open: Boolean, val key: String)

/** Big containers start closed, unless the user says otherwise. */
fun openByDefault(node: Field, depth: Int) = depth == 0 || (node.children?.size ?: 0) <= 100

/** The rows to draw. With a filter: the fields whose name has it, with their ancestors, which are shown open. */
fun fieldRows(root: Field, toggled: Map<String, Boolean>, filter: String): List<FieldRow> {
    val wanted = filter.trim()
    val rows = ArrayList<FieldRow>()
    val keys = HashSet<String>()
    fun visit(node: Field, depth: Int, insideMatch: Boolean): Boolean {
        val matches = wanted.isNotEmpty() && node.name.contains(wanted, ignoreCase = true)
        val shownAnyway = wanted.isEmpty() || insideMatch || matches
        val open = !shownAnyway || (toggled[node.path] ?: (wanted.isEmpty() && openByDefault(node, depth)))
        val at = rows.size
        rows += FieldRow(node, depth, open, if (keys.add(node.path)) node.path else "${node.path}#$at")
        var found = false
        if (open) node.children?.forEach { found = visit(it, depth + 1, insideMatch || matches) || found }
        if (shownAnyway || found) return true
        while (rows.size > at) rows.removeAt(rows.lastIndex)
        return false
    }
    visit(root, 0, false)
    return rows
}

private const val LONG_VALUE = 200
private fun cut(text: String) = if (text.length > LONG_VALUE) "${text.take(LONG_VALUE)}… (${text.length})" else text

private fun Field.content() = (value as? JsonPrimitive)?.content ?: value?.toString() ?: "null"

fun displayValue(node: Field): String = when (node.kind) {
    "object" -> "{${node.children?.size ?: 0}}"
    "array" -> "[${node.children?.size ?: 0}]"
    "enum" -> node.enumNumber?.let { "${node.content()} (${if (it == Math.rint(it)) it.toLong().toString() else it.toString()})" } ?: node.content()
    "string" -> cut(JsonPrimitive(node.content()).toString())
    "bytes" -> cut(node.content().ifEmpty { "∅" })
    else -> node.content()
}

/** The tree as plain JSON data, in the form that encoding protobuf reads. */
fun nodeToJson(node: Field): JsonElement = when (node.kind) {
    "array" -> JsonArray(node.children.orEmpty().map(::nodeToJson))
    // A field with a nested decoding stays as it is in the message.
    "bytes" -> JsonPrimitive("hex:${if (node.value == null) "" else node.content()}")
    "object" -> childrenToJson(node)
    else -> node.value ?: JsonNull
}

private fun childrenToJson(node: Field) = JsonObject(node.children.orEmpty().associate { it.name to nodeToJson(it) })

@OptIn(ExperimentalSerializationApi::class)
private val PRETTY = Json { prettyPrint = true; prettyPrintIndent = "  " }

fun prettyJson(element: JsonElement): String = PRETTY.encodeToString(JsonElement.serializer(), element)

/** What "copy value" puts in the clipboard. */
fun copyValue(node: Field): String = when {
    node.kind == "array" -> prettyJson(nodeToJson(node))
    // Of a decoded field, what was found inside.
    node.kind == "object" || node.children != null -> prettyJson(childrenToJson(node))
    else -> node.content()
}

/** [type]: + added, - removed, ~ changed, space the same, . lines left out. */
data class DiffLine(val type: Char, val text: String)

private fun leaves(node: Field, into: LinkedHashMap<String, String> = LinkedHashMap()): LinkedHashMap<String, String> {
    if (node.children.isNullOrEmpty()) into[node.path] = if (node.kind == "string" || node.kind == "bytes") node.content() else displayValue(node)
    else node.children.forEach { leaves(it, into) }
    return into
}

fun diffTrees(before: Field, after: Field): List<DiffLine> {
    val old = leaves(before)
    val changes = mutableListOf<DiffLine>()
    for ((path, value) in leaves(after)) {
        val previous = old.remove(path)
        val name = path.ifEmpty { "(root)" }
        if (previous == null) changes += DiffLine('+', "$name: ${cut(value)}")
        else if (previous != value) changes += DiffLine('~', "$name: ${cut(previous)} → ${cut(value)}")
    }
    for ((path, value) in old) changes += DiffLine('-', "${path.ifEmpty { "(root)" }}: ${cut(value)}")
    return changes
}

private const val MAX_CELLS = 4_000_000L

/** Longest common subsequence of the lines; if what differs is too big to compare, it is given as removed and added. */
fun diffLines(before: String, after: String): List<DiffLine> {
    val a = before.split('\n')
    val b = after.split('\n')
    var head = 0
    while (head < a.size && head < b.size && a[head] == b[head]) head++
    var tail = 0
    while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
    return a.subList(0, head).map { DiffLine(' ', it) } + diffMiddle(a.subList(head, a.size - tail), b.subList(head, b.size - tail)) +
        a.subList(a.size - tail, a.size).map { DiffLine(' ', it) }
}

private fun diffMiddle(a: List<String>, b: List<String>): List<DiffLine> {
    if (a.size.toLong() * b.size > MAX_CELLS) return a.map { DiffLine('-', it) } + b.map { DiffLine('+', it) }
    val width = b.size + 1
    // length[i * width + j]: common lines of a from i and b from j.
    val length = IntArray((a.size + 1) * width)
    for (i in a.size - 1 downTo 0) for (j in b.size - 1 downTo 0) {
        val at = i * width + j
        length[at] = if (a[i] == b[j]) length[at + width + 1] + 1 else maxOf(length[at + width], length[at + 1])
    }
    val lines = ArrayList<DiffLine>()
    var i = 0
    var j = 0
    while (i < a.size || j < b.size) {
        if (i < a.size && j < b.size && a[i] == b[j]) { lines += DiffLine(' ', a[i]); i++; j++ }
        else if (j >= b.size || i < a.size && length[(i + 1) * width + j] >= length[i * width + j + 1]) lines += DiffLine('-', a[i++])
        else lines += DiffLine('+', b[j++])
    }
    return lines
}

/** Only the changed lines and some around them. */
fun aroundChanges(lines: List<DiffLine>, context: Int = 2): List<DiffLine> {
    val keep = BooleanArray(lines.size)
    lines.forEachIndexed { i, line -> if (line.type != ' ') keep.fill(true, maxOf(0, i - context), minOf(lines.size, i + context + 1)) }
    val last = keep.lastIndexOf(true)
    val result = ArrayList<DiffLine>()
    lines.forEachIndexed { i, line ->
        if (keep[i]) result += line
        else if (i > 0 && keep[i - 1] && i < last) result += DiffLine('.', "⋯")
    }
    return result
}

private fun BooleanArray.lastIndexOf(value: Boolean): Int { for (i in indices.reversed()) if (this[i] == value) return i; return -1 }

/** Pieces that can be drawn on their own, cut at line breaks where possible. */
fun textChunks(text: String, size: Int = 4000): List<String> {
    val parts = ArrayList<String>()
    var start = 0
    while (start < text.length) {
        var end = minOf(text.length, start + size)
        if (end < text.length) {
            // Searched in the piece only: looking back through a long text without breaks would take seconds.
            val line = text.substring(start, end).lastIndexOf('\n')
            if (line > 0) end = start + line + 1
        }
        parts += text.substring(start, end)
        start = end
    }
    return parts
}

/**
 * What the publisher gets so that sending it gives the same bytes. A protobuf message is offered as JSON only if encoding that JSON gives back
 * exactly this payload (unknown fields, nested decodings and the like would not).
 */
suspend fun publisherBody(hub: Hub, payload: ByteArray, step: Step?, root: Field?): Body {
    val decoder = step?.decoder
    if (decoder?.format == "protobuf" && decoder.delimited != true && step.transforms.isEmpty() && root != null) {
        val body = Body("protobuf", prettyJson(nodeToJson(root)), decoder.schemaId, decoder.typeName)
        val encoded = hub.encode(body)
        if (encoded is Encoded.Ok && encoded.payload.contentEquals(payload)) return body
    }
    val text = asText(payload)
    // {{…}} would be replaced when sending: such a text goes as hex.
    if (text == null || "{{" in text) return Body("hex", hexString(payload))
    return Body(if (isJson(text)) "json" else "text", text)
}

private val JSON_NUMBER = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")

/** Strict, as JSON.parse: the parser of kotlinx also takes bare words. */
private fun isJson(text: String): Boolean {
    fun valid(e: JsonElement): Boolean = when (e) {
        is JsonObject -> e.values.all(::valid)
        is JsonArray -> e.all(::valid)
        is JsonPrimitive -> e.isString || e.content in listOf("true", "false", "null") || JSON_NUMBER.matches(e.content)
    }
    return try { valid(Json.parseToJsonElement(text)) } catch (_: IllegalArgumentException) { false }
}

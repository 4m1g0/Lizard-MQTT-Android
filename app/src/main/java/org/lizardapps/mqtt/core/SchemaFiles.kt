package org.lizardapps.mqtt.core

import org.lizardapps.mqtt.Schema

/**
 * Makes schemas of the files chosen by the user. All paths are relative, with '/'. The names are data of the user: none can leave its folder.
 * An import is found next to the file that imports it or at the top; files chosen one by one, or from a folder above the one the imports are
 * written for, are moved to where their imports say.
 */
object SchemaFiles {
    const val MAX_FILES = 2000
    const val MAX_BYTES = 20L * 1024 * 1024

    class Found(val kind: String, val name: String, val entry: String, val files: Map<String, ByteArray>)

    fun kindOf(name: String) = when {
        name.endsWith(".proto", true) -> Schema.PROTOBUF
        name.endsWith(".ksy", true) -> Schema.KAITAI
        else -> null
    }

    /** The path without '.' and '..', or null if it would be outside the folder. */
    fun safe(path: String): String? {
        val out = ArrayList<String>()
        for (part in path.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (out.removeLastOrNull() == null) return null
                else -> if ('\u0000' in part || '\\' in part) return null else out += part
            }
        }
        return out.joinToString("/").ifEmpty { null }
    }

    private val PROTO_IMPORT = Regex("(?m)^\\s*import\\s+(?:(?:public|weak)\\s+)?[\"']([^\"']+)[\"']\\s*;")
    private val COMMENT = Regex("/\\*.*?\\*/|//[^\n]*", RegexOption.DOT_MATCHES_ALL)

    /** As written in the file; those of Kaitai with their extension, and '/' in front if they are from the top. */
    private fun imports(path: String, content: ByteArray): List<String> {
        val text = content.decodeToString()
        if (kindOf(path) == Schema.PROTOBUF) {
            return PROTO_IMPORT.findAll(COMMENT.replace(text, "")).map { it.groupValues[1] }.filterNot { it.startsWith("google/protobuf/") }.toList()
        }
        val found = ArrayList<String>()
        var meta = false
        var list = false
        for (raw in text.lines()) {
            val line = raw.substringBefore(" #").trimEnd()
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            if (!line[0].isWhitespace()) { meta = line == "meta:"; list = false; continue }
            if (!meta) continue
            val body = line.trim()
            if (list && body.startsWith("-")) found += body.drop(1)
            else {
                list = body == "imports:"
                if (body.startsWith("imports:")) found += body.removePrefix("imports:").trim().removePrefix("[").removeSuffix("]").split(',')
            }
        }
        return found.map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }.map { "$it.ksy" }
    }

    private fun dir(path: String) = path.substringBeforeLast('/', "")

    /** Where [name], imported by [from], is found by the codec. */
    private fun resolve(files: Map<String, ByteArray>, from: String, name: String): String? =
        listOfNotNull(if (name.startsWith("/")) null else safe(dir(from) + "/" + name), safe(name)).firstOrNull { it in files }

    private fun arrange(files: LinkedHashMap<String, ByteArray>) {
        val moved = HashSet<String>()
        var changed = true
        while (changed) {
            changed = false
            val missing = files.entries.asSequence().flatMap { (from, content) -> imports(from, content).asSequence().map { from to it } }
                .filter { (from, name) -> resolve(files, from, name) == null }.mapNotNull { safe(it.second) }.toList()
            for (name in missing) {
                if (name in files) continue
                val below = files.keys.firstOrNull { it.endsWith("/$name") }
                if (below != null) {
                    val top = below.removeSuffix(name)
                    for (path in files.keys.filter { it.startsWith(top) }) {
                        val to = path.removePrefix(top)
                        if (to !in files) files[to] = files.remove(path)!!
                    }
                    changed = true
                } else {
                    val base = name.substringAfterLast('/')
                    if (base == name || base !in files || !moved.add(base)) continue
                    files[name] = files.remove(base)!!
                    changed = true
                }
                if (changed) break
            }
        }
    }

    /** One schema for each file that nobody imports, with all that it imports. */
    fun build(chosen: Map<String, ByteArray>): List<Found> {
        val files = LinkedHashMap<String, ByteArray>()
        for ((path, content) in chosen) if (kindOf(path) != null) safe(path)?.let { files[it] = content }
        arrange(files)
        val needs = files.mapValues { (from, content) -> imports(from, content).mapNotNull { resolve(files, from, it) }.filter { it != from } }
        fun closure(entry: String): Set<String> {
            val seen = linkedSetOf(entry)
            val queue = ArrayDeque(listOf(entry))
            while (queue.isNotEmpty()) for (next in needs.getValue(queue.removeFirst())) if (seen.add(next)) queue.add(next)
            return seen
        }
        val imported = needs.values.flatten().toSet()
        val entries = files.keys.filterNot { it in imported }.toMutableList()
        val covered = entries.flatMapTo(HashSet()) { closure(it) }
        // Files that import each other in a circle have no entry of their own.
        for (path in files.keys) if (path !in covered) { entries += path; covered += closure(path) }
        return entries.map { entry ->
            Found(kindOf(entry)!!, entry.substringAfterLast('/').substringBeforeLast('.'), entry, closure(entry).associateWith { files.getValue(it) })
        }
    }
}

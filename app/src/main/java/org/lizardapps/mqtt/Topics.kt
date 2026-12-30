package org.lizardapps.mqtt

/** MQTT matching. A filter that starts with a wildcard does not match the topics that start with '$' (MQTT 4.7.2). */
fun topicMatches(filter: String, topic: String): Boolean {
    if (topic.startsWith("$") && (filter.startsWith("#") || filter.startsWith("+"))) return false
    val f = filter.split("/")
    val t = topic.split("/")
    for ((i, part) in f.withIndex()) {
        if (part == "#") return i == f.lastIndex
        if (i >= t.size || part != "+" && part != t[i]) return false
    }
    return f.size == t.size
}

fun validFilter(filter: String): Boolean {
    val parts = filter.split("/")
    return filter.isNotEmpty() && '\u0000' !in filter && parts.withIndex().all { (i, p) -> ('#' !in p || p == "#" && i == parts.lastIndex) && ('+' !in p || p == "+") }
}

fun validTopic(topic: String): Boolean = topic.isNotEmpty() && topic.none { it == '+' || it == '#' || it == '\u0000' }

/** `site/x/cmnd/cfg` is answered in `site/x/stat/cfg`. Null if there is no `cmnd` level. */
fun answerTopic(topic: String): String? = topic.split("/").let { p -> if ("cmnd" in p) p.joinToString("/") { if (it == "cmnd") "stat" else it } else null }

/** Node of the tree of topics. Changed in place, only in the main thread: Compose learns of it by [Session.version]. */
class TopicNode(val name: String, val topic: String, val parent: TopicNode?) {
    val children = LinkedHashMap<String, TopicNode>()
    /** Messages exactly in this topic since the start, not only those in memory. */
    var count = 0L
    var total = 0L
    /** Topics with messages, here and below. */
    var topics = 0
    var last: Message? = null
    /** [last] is no longer in memory: only the beginning of its payload is left, for the tree. */
    var cut = false
    var lastTime = 0L
    var retained = false
}

/** What the tree keeps of the last message of a topic when it is discarded, in bytes. */
private const val KEPT = 256

/** The messages of one connection. Used only in the main thread. */
class Session {
    private val list = ArrayDeque<Message>()
    /** The oldest first. A view: do not keep it. */
    val messages: List<Message> get() = list
    val root = TopicNode("", "", null)
    var bytes = 0L
        private set

    /** Adds the messages and discards the oldest over the limits. */
    fun add(batch: List<Message>, maxMessages: Int, maxBytes: Long) {
        for (m in batch) {
            list.addLast(m)
            bytes += m.payload.size
            var node = root
            val path = arrayListOf(node)
            m.topic.split("/").forEachIndexed { i, name ->
                val parent = node
                node = parent.children.getOrPut(name) { TopicNode(name, if (i == 0) name else parent.topic + "/" + name, parent) }
                path += node
            }
            val new = node.count == 0L
            node.count++
            node.last = m
            node.cut = false
            if (m.retain) node.retained = m.payload.isNotEmpty()
            for (n in path) { n.total++; n.lastTime = maxOf(n.lastTime, m.time); if (new) n.topics++ }
        }
        while (list.size > maxMessages || bytes > maxBytes && list.size > 1) discard(list.removeFirst())
    }

    private fun discard(m: Message) {
        bytes -= m.payload.size
        val node = find(m.topic)
        if (node?.last !== m) return
        // Without this, one large message in each of many topics would escape the limit of memory.
        node.last = Message(m.id, m.topic, m.time, m.out, m.qos, m.retain, m.dup, m.payload.copyOf(minOf(m.payload.size, KEPT)))
        node.cut = true
    }

    fun find(topic: String): TopicNode? = topic.split("/").fold(root as TopicNode?) { n, name -> n?.children?.get(name) }

    /** By id: the ids are consecutive, without gaps. */
    fun get(id: Long): Message? = list.firstOrNull()?.let { list.getOrNull((id - it.id).toInt()) }
}

package org.lizardapps.mqtt.ui

import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.TopicNode
import org.lizardapps.mqtt.topicMatches
import org.lizardapps.mqtt.validFilter
import java.util.Locale
import java.util.WeakHashMap

// Which rows of the tree of topics are shown and in which order, as TopicTreePanelRows.ts of the desktop version.

enum class TreeOrder { NAME, ACTIVITY }

/** A row as it was when the rows were computed: nothing in it changes. */
data class TopicRow(
    val topic: String, val name: String, val depth: Int, val branch: Boolean, val open: Boolean, val topics: Int, val total: Long, val count: Long,
    val last: Message?, val retained: Boolean,
)

private val NAMES = (Collator.getInstance(Locale.ENGLISH) as RuleBasedCollator).apply { numericCollation = true }
private val byName = Comparator<TopicNode> { a, b -> NAMES.compare(a.name, b.name) }
private val byActivity = Comparator<TopicNode> { a, b -> b.lastTime.compareTo(a.lastTime).takeIf { it != 0 } ?: byName.compare(a, b) }

/** Sorted children of each node, so that they are not sorted again when nothing changed. */
class OrderCache {
    private class Entry(val order: TreeOrder, val list: MutableList<TopicNode>)
    private val entries = WeakHashMap<TopicNode, Entry>()

    /** [hold]: keep the previous order of the rows by activity, adding the new ones at the end. */
    fun children(node: TopicNode, order: TreeOrder, hold: Boolean): List<TopicNode> {
        val entry = entries[node]
        if (entry?.order == order) {
            if (entry.list.size == node.children.size && (order == TreeOrder.NAME || hold)) return entry.list
            if (order == TreeOrder.ACTIVITY && hold) {
                val known = entry.list.toHashSet()
                node.children.values.filterTo(entry.list) { it !in known }
                return entry.list
            }
        }
        val list = node.children.values.toMutableList().apply { sortWith(if (order == TreeOrder.NAME) byName else byActivity) }
        entries[node] = Entry(order, list)
        return list
    }
}

/** A query with + or # is an MQTT filter; any other one is a part of the topic. Null: not searching. */
fun searchMatcher(query: String): ((TopicNode) -> Boolean)? = when {
    query.isEmpty() -> null
    query.any { it == '+' || it == '#' } -> if (validFilter(query)) ({ it.count > 0 && topicMatches(query, it.topic) }) else ({ false })
    else -> ({ it.topic.contains(query, ignoreCase = true) })
}

/** With [match], only the matches and their parents are shown, all open. */
fun flatRows(root: TopicNode, expanded: Set<String>, order: TreeOrder, cache: OrderCache, hold: Boolean, match: ((TopicNode) -> Boolean)?): List<TopicRow> {
    val rows = ArrayList<TopicRow>()
    fun row(n: TopicNode, depth: Int, open: Boolean) =
        TopicRow(n.topic, n.name, depth, n.children.isNotEmpty(), open, n.topics, n.total, n.count, n.last, n.retained)
    fun visit(parent: TopicNode, depth: Int) {
        for (node in cache.children(parent, order, hold)) {
            val open = node.children.isNotEmpty() && (match != null || node.topic in expanded)
            val at = rows.size
            rows += row(node, depth, open)
            if (open) visit(node, depth + 1)
            if (match != null && rows.size == at + 1) {
                if (match(node)) rows[at] = row(node, depth, false) else rows.removeAt(at)
            }
        }
    }
    visit(root, 0)
    return rows
}

fun branchTopics(node: TopicNode): List<String> = node.children.values.filter { it.children.isNotEmpty() }.flatMap { listOf(it.topic) + branchTopics(it) }

/** Topics at this node and below whose retained message is still on the broker, as far as we know. */
fun retainedTopics(node: TopicNode): List<String> {
    val topics = ArrayList<String>()
    fun visit(n: TopicNode) {
        if (n.retained) topics += n.topic
        n.children.values.forEach(::visit)
    }
    visit(node)
    return topics.sortedWith(NAMES::compare)
}

/** A copy that does not change when new messages arrive. */
fun snapshotTree(node: TopicNode, parent: TopicNode? = null): TopicNode {
    val copy = TopicNode(node.name, node.topic, parent)
    copy.count = node.count; copy.total = node.total; copy.topics = node.topics
    copy.last = node.last; copy.cut = node.cut; copy.lastTime = node.lastTime; copy.retained = node.retained
    for ((name, child) in node.children) copy.children[name] = snapshotTree(child, copy)
    return copy
}

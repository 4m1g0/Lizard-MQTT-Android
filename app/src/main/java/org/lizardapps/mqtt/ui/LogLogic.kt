package org.lizardapps.mqtt.ui

import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.topicMatches
import org.lizardapps.mqtt.validFilter

enum class Direction { ALL, IN, OUT }

/** [topic] is an MQTT filter if it has '+' or '#', otherwise a part of the topic. [minSize] and [maxSize] in bytes, null = no limit. */
data class LogFilter(
    val topic: String = "", val text: String = "", val direction: Direction = Direction.ALL, val hideRetained: Boolean = false,
    val minSize: Int? = null, val maxSize: Int? = null,
)

fun wrongTopicFilter(topic: String) = topic.any { it == '+' || it == '#' } && !validFilter(topic)

/** Safe to call from any thread. */
fun LogFilter.matches(m: Message): Boolean =
    (direction == Direction.ALL || m.out == (direction == Direction.OUT)) && (!hideRetained || !m.retain) &&
        (minSize == null || m.payload.size >= minSize) && (maxSize == null || m.payload.size <= maxSize) &&
        (topic.isEmpty() || (if (topic.any { it == '+' || it == '#' } && validFilter(topic)) topicMatches(topic, m.topic) else topic in m.topic)) &&
        (text.isEmpty() || m.payload.decodeToString().contains(text, ignoreCase = true))

/** The filtered messages of one connection, updated with only what is new and what was discarded. */
class FilteredLog(val filter: LogFilter) {
    val rows = ArrayDeque<Message>()
    var bytes = 0L
        private set
    private var lastId = 0L

    /** The messages of [messages] (ordered by consecutive ids) not added yet; also drops the rows that are not in it any more. */
    fun take(messages: List<Message>): List<Message> {
        val oldest = messages.firstOrNull()?.id ?: Long.MAX_VALUE
        while (rows.isNotEmpty() && rows.first().id < oldest) bytes -= rows.removeFirst().payload.size
        if (messages.isEmpty()) return emptyList()
        val from = (lastId - oldest + 1).coerceIn(0, messages.size.toLong()).toInt()
        return messages.subList(from, messages.size).toList()
    }

    /** [matched] are those of [seen] that pass the filter. Separate from [take], so that a filtering that is cancelled loses nothing. */
    fun add(seen: List<Message>, matched: List<Message>) {
        seen.lastOrNull()?.let { lastId = it.id }
        for (m in matched) { rows.addLast(m); bytes += m.payload.size }
    }

    fun update(messages: List<Message>) = take(messages).let { add(it, it.filter(filter::matches)) }
}

/** Messages per second of the last [seconds] before [now]. */
fun rate(rows: List<Message>, now: Long, seconds: Int = 10): Double {
    var i = rows.size
    while (i > 0 && rows[i - 1].time > now - seconds * 1000) i--
    return (rows.size - i) / seconds.toDouble()
}

fun formatDelta(ms: Long): String = when {
    ms < 1000 -> "+$ms ms"
    ms < 60_000 -> "+%.2f s".format(java.util.Locale.ROOT, ms / 1000.0)
    else -> "+${ms / 60_000} min"
}

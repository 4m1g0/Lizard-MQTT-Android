package org.lizardapps.mqtt.ui

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round

/** A view of the points of one series, ordered by time. Its range is never written again, so any thread can read it. */
class Samples(val times: LongArray, val values: DoubleArray, val from: Int, val to: Int) {
    val size get() = to - from
    fun time(i: Int) = times[from + i]
    fun value(i: Int) = values[from + i]

    /** Index of the last point at or before [time], or -1. */
    fun lastAtOrBefore(time: Long): Int {
        var low = 0
        var high = size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (this.time(middle) <= time) low = middle + 1 else high = middle
        }
        return low - 1
    }

    fun valueAt(time: Long): Double? = lastAtOrBefore(time).let { if (it < 0) null else value(it) }
}

/** The points of one series: added at the end, discarded from the beginning. */
class Points {
    private var ids = LongArray(0)
    private var times = LongArray(0)
    private var values = DoubleArray(0)
    private var start = 0
    private var end = 0

    fun add(id: Long, time: Long, value: Double) {
        if (end == times.size) {
            // New arrays: the views already given keep the old ones.
            val capacity = maxOf(1024, (end - start) * 2)
            ids = ids.copyOfRange(start, end).copyOf(capacity)
            times = times.copyOfRange(start, end).copyOf(capacity)
            values = values.copyOfRange(start, end).copyOf(capacity)
            end -= start
            start = 0
        }
        ids[end] = id; times[end] = time; values[end] = value
        end++
    }

    fun dropBefore(id: Long) { while (start < end && ids[start] < id) start++ }
    fun samples() = Samples(times, values, start, end)
}

data class Stats(val min: Double, val max: Double, val mean: Double)

fun windowStats(points: Samples, start: Long, end: Long): Stats? {
    var min = Double.POSITIVE_INFINITY
    var max = Double.NEGATIVE_INFINITY
    var sum = 0.0
    var count = 0
    var i = points.lastAtOrBefore(start - 1) + 1
    while (i < points.size && points.time(i) <= end) {
        val v = points.value(i++)
        min = minOf(min, v); max = maxOf(max, v); sum += v; count++
    }
    return if (count > 0) Stats(min, max, sum / count) else null
}

/** What is drawn of one series: at most four points for each of [buckets] columns, plus the ones just outside the window. */
class Line2D(val times: LongArray, val values: DoubleArray)

fun decimate(points: Samples, start: Long, end: Long, buckets: Int): Line2D {
    val first = maxOf(0, points.lastAtOrBefore(start))
    val last = minOf(points.size - 1, points.lastAtOrBefore(end) + 1)
    val times = LongArray(maxOf(0, minOf(last - first + 1, 4 * (buckets + 3))))
    val values = DoubleArray(times.size)
    var n = 0
    var i = first
    val span = maxOf(1L, end - start).toDouble()
    fun column(k: Int) = floor((points.time(k) - start) / span * buckets).coerceIn(-1.0, buckets.toDouble())
    while (i <= last) {
        val bucket = column(i)
        var min = i
        var max = i
        var j = i
        while (j + 1 <= last && column(j + 1) == bucket) {
            j++
            if (points.value(j) < points.value(min)) min = j
            if (points.value(j) > points.value(max)) max = j
        }
        var previous = -1
        for (k in intArrayOf(i, minOf(min, max), maxOf(min, max), j)) if (k != previous) { times[n] = points.time(k); values[n] = points.value(k); n++; previous = k }
        i = j + 1
    }
    return Line2D(times.copyOf(n), values.copyOf(n))
}

/** The window that follows the newest point; [range] 0 = all. Null without data. */
fun followWindow(all: List<Samples>, range: Long): Pair<Long, Long>? {
    val with = all.filter { it.size > 0 }
    if (with.isEmpty()) return null
    val last = with.maxOf { it.time(it.size - 1) }
    val start = if (range == 0L) with.minOf { it.time(0) } else last - range
    // A window of no width cannot be drawn.
    return if (start == last) last - 1000 to last + 1000 else start to last
}

/** Round numbers (1, 2 or 5 by a power of ten) inside [min, max], about [count] of them. */
fun valueTicks(min: Double, max: Double, count: Int): List<Double> {
    val raw = (max - min) / maxOf(1, count)
    if (!(raw > 0) || raw.isInfinite()) return listOf(min)
    val power = 10.0.pow(floor(log10(raw)))
    val step = power * listOf(1.0, 2.0, 5.0, 10.0).first { it * power >= raw }
    return generateSequence(kotlin.math.ceil(min / step)) { it + 1 }.map { it * step + 0.0 }.takeWhile { it <= max + step * 1e-6 }.take(100).toList()
}

private val TIME_STEPS = longArrayOf(
    1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000, 900_000, 1_800_000,
    3_600_000, 7_200_000, 10_800_000, 21_600_000, 43_200_000, 86_400_000,
)

/** The step, and the instants that are round in local time ([offset] ms east of UTC). */
fun timeTicks(start: Long, end: Long, count: Int, offset: Long): Pair<Long, List<Long>> {
    val raw = (end - start) / maxOf(1, count)
    val step = TIME_STEPS.firstOrNull { it >= raw } ?: ((raw / 86_400_000 + 1) * 86_400_000)
    val first = Math.floorDiv(start + offset + step - 1, step) * step - offset
    return step to generateSequence(first) { it + step }.takeWhile { it <= end }.toList()
}

fun formatValue(value: Double?): String = when {
    value == null -> "–"
    value == round(value) && abs(value) < 1e15 -> value.toLong().toString()
    else -> java.math.BigDecimal(value).round(java.math.MathContext(7)).stripTrailingZeros().toString()
}

private fun quote(text: String) = if (text.any { it == '"' || it == ',' || it == '\n' }) "\"${text.replace("\"", "\"\"")}\"" else text

private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC)

/** One row for each instant, one column for each series; empty where a series has no value then. */
fun toCsv(names: List<String>, all: List<Samples>): String {
    val rows = java.util.TreeMap<Long, Array<Double?>>()
    all.forEachIndexed { column, points ->
        for (i in 0 until points.size) rows.getOrPut(points.time(i)) { arrayOfNulls(names.size) }[column] = points.value(i)
    }
    return buildString {
        append("time,").append(names.joinToString(",", transform = ::quote))
        for ((time, row) in rows) {
            append('\n').append(ISO.format(Instant.ofEpochMilli(time)))
            for (v in row) append(',').append(if (v == null) "" else if (v == round(v) && abs(v) < 1e15) v.toLong().toString() else v.toString())
        }
    }
}

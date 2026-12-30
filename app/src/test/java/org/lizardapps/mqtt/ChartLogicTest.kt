package org.lizardapps.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.ui.Points
import org.lizardapps.mqtt.ui.Samples
import org.lizardapps.mqtt.ui.Stats
import org.lizardapps.mqtt.ui.decimate
import org.lizardapps.mqtt.ui.followWindow
import org.lizardapps.mqtt.ui.formatValue
import org.lizardapps.mqtt.ui.timeTicks
import org.lizardapps.mqtt.ui.toCsv
import org.lizardapps.mqtt.ui.valueTicks
import org.lizardapps.mqtt.ui.windowStats

class ChartLogicTest {
    private fun samples(vararg points: Pair<Long, Double>): Samples = Points().apply { points.forEachIndexed { i, (t, v) -> add(i.toLong(), t, v) } }.samples()
    private val points = samples(1000L to 5.0, 2000L to 1.0, 3000L to 9.0)

    @Test fun statisticsFollowAndCsv() {
        assertEquals(Stats(1.0, 9.0, 5.0), windowStats(points, 2000, 3000))
        assertNull(windowStats(points, 4000, 5000))
        assertEquals(1000L to 3000L, followWindow(listOf(points), 0))
        assertEquals(-57_000L to 3000L, followWindow(listOf(points), 60_000))
        assertNull(followWindow(listOf(samples()), 0))
        assertEquals(1.0, points.valueAt(2500)!!, 0.0)
        assertNull(points.valueAt(500))
        assertEquals("time,a,\"b,c\"\n1970-01-01T00:00:01.000Z,5,\n1970-01-01T00:00:02.000Z,,1", toCsv(listOf("a", "b,c"), listOf(samples(1000L to 5.0), samples(2000L to 1.0))))
    }

    @Test fun manyPointsAreReducedKeepingThePeaks() {
        val all = Points()
        for (i in 0 until 100_000) all.add(i.toLong(), i.toLong(), if (i == 54_321) 1000.0 else if (i == 777) -1000.0 else (i % 10).toDouble())
        val line = decimate(all.samples(), 0, 99_999, 500)
        assertTrue(line.times.size <= 4 * 503)
        assertEquals(1000.0, line.values.max(), 0.0)
        assertEquals(-1000.0, line.values.min(), 0.0)
        assertTrue((1 until line.times.size).all { line.times[it] > line.times[it - 1] })
        // One point more at each side, so that the line reaches the edges.
        val part = decimate(all.samples(), 500, 509, 1000)
        assertEquals(500L, part.times.first()); assertEquals(510L, part.times.last())
    }

    @Test fun discardedPointsDoNotChangeTheViewsAlreadyGiven() {
        val all = Points()
        for (i in 0 until 1024) all.add(i.toLong(), i.toLong(), i.toDouble())
        val before = all.samples()
        all.dropBefore(1000)
        for (i in 1024 until 3000) all.add(i.toLong(), i.toLong(), i.toDouble())
        assertEquals(1024, before.size); assertEquals(5.0, before.value(5), 0.0)
        assertEquals(2000, all.samples().size); assertEquals(1000.0, all.samples().value(0), 0.0)
    }

    @Test fun roundTicks() {
        assertEquals(listOf(0.0, 20.0, 40.0, 60.0, 80.0, 100.0), valueTicks(-3.0, 101.0, 6))
        assertEquals(listOf(5.0), valueTicks(5.0, 5.0, 4))
        val hour = 3_600_000L
        // Round in local time: with a zone of half an hour, the ticks are at half hours of UTC.
        val (step, ticks) = timeTicks(0, 3 * hour, 3, hour / 2)
        assertEquals(hour, step); assertEquals(listOf(hour / 2, 3 * hour / 2, 5 * hour / 2), ticks)
        assertEquals("3.141593", formatValue(Math.PI)); assertEquals("20", formatValue(20.0)); assertEquals("–", formatValue(null))
    }
}

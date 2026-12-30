package org.lizardapps.mqtt.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Told apart with protanopia and deuteranopia on the surface colour: see ChartColorsTest. */
val ChartColors = listOf(Color(0xFF1FB1F9), Color(0xFFEBF91F), Color(0xFFB24434), Color(0xFF9CF6FC), Color(0xFF1D62C9), Color(0xFFD3A269))

val AXIS_WIDTH = 56.dp

class Trace(val color: Color, val line: Line2D)

/** The times shown, and what the fingers change. */
class Gestures(val window: Pair<Long, Long>, val zoom: (Long, Long) -> Unit, val cursor: (Long?) -> Unit, val reset: () -> Unit)

@Composable
fun ChartPlot(traces: List<Trace>, gestures: Gestures, cursor: Long?, timeLabels: Boolean, modifier: Modifier = Modifier) {
    val now by rememberUpdatedState(gestures)
    val measurer = rememberTextMeasurer()
    val axisPx = with(LocalDensity.current) { AXIS_WIDTH.toPx() }
    Canvas(
        modifier.pointerInput(Unit) {
            var lastTap = Long.MIN_VALUE / 2
            awaitEachGesture {
                val down = awaitFirstDown()
                val width = maxOf(1f, size.width - axisPx)
                fun time(x: Float) = now.window.let { (a, b) -> a + ((x - axisPx) / width * (b - a)).toLong() }
                var moved = false
                var two = false
                var up = down
                // Kept here: the window given to us changes only after a recomposition.
                var start = now.window.first.toDouble()
                var span = (now.window.second - now.window.first).toDouble()
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) { up = event.changes.first(); break }
                    if (pressed.size > 1) {
                        two = true
                        val zoom = event.calculateZoom()
                        val center = event.calculateCentroid().x - axisPx
                        if (center.isFinite() && zoom > 0) {
                            val anchor = start + (center - event.calculatePan().x) / width * span
                            span = (span / zoom).coerceIn(10.0, 3.2e11)
                            start = anchor - center / width * span
                            now.zoom(start.toLong(), (start + span).toLong())
                        }
                    } else if (!two) {
                        val x = pressed[0].position.x
                        if (moved || kotlin.math.abs(x - down.position.x) > viewConfiguration.touchSlop) { moved = true; now.cursor(time(x)) }
                    }
                    event.changes.forEach { it.consume() }
                }
                if (!moved && !two) {
                    if (up.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis) { now.reset(); lastTap = Long.MIN_VALUE / 2 }
                    else { now.cursor(time(down.position.x)); lastTap = up.uptimeMillis }
                }
            }
        },
    ) {
        val (start, end) = gestures.window
        val left = axisPx
        val bottom = size.height - if (timeLabels) 18.dp.toPx() else 4.dp.toPx()
        val top = 6.dp.toPx()
        val width = size.width - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return@Canvas
        val style = TextStyle(color = Dim, fontSize = 10.sp, fontFamily = FontFamily.Monospace)

        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        for (t in traces) for (i in t.line.times.indices) if (t.line.times[i] in start..end) { low = minOf(low, t.line.values[i]); high = maxOf(high, t.line.values[i]) }
        // Nothing inside: the neighbours say where the line passes.
        if (low > high) for (t in traces) for (v in t.line.values) { low = minOf(low, v); high = maxOf(high, v) }
        if (low > high) { low = 0.0; high = 1.0 }
        val pad = if (high > low) (high - low) * 0.05 else maxOf(1.0, kotlin.math.abs(high) * 0.05)
        low -= pad; high += pad

        fun x(t: Long) = left + ((t - start).toDouble() / (end - start) * width).toFloat()
        fun y(v: Double) = bottom - ((v - low) / (high - low) * height).toFloat()

        for (v in valueTicks(low, high, (height / 36.dp.toPx()).toInt().coerceIn(1, 8))) {
            drawLine(Line, Offset(left, y(v)), Offset(size.width, y(v)), 1.dp.toPx())
            val label = measurer.measure(formatValue(v), style, maxLines = 1)
            drawText(label, topLeft = Offset(maxOf(0f, left - label.size.width - 4.dp.toPx()), (y(v) - label.size.height / 2).coerceIn(0f, size.height - label.size.height)))
        }
        val (step, ticks) = timeTicks(start, end, (width / 72.dp.toPx()).toInt(), TimeZone.getDefault().getOffset(start).toLong())
        val format = SimpleDateFormat(if (step >= 86_400_000) "MM-dd" else if (step >= 60_000) "HH:mm" else if (step >= 1000) "HH:mm:ss" else "mm:ss.SSS", Locale.ROOT)
        for (t in ticks) {
            drawLine(Line, Offset(x(t), top), Offset(x(t), bottom), 1.dp.toPx())
            if (!timeLabels) continue
            val label = measurer.measure(format.format(Date(t)), style, maxLines = 1)
            drawText(label, topLeft = Offset((x(t) - label.size.width / 2).coerceIn(left, maxOf(left, size.width - label.size.width)), bottom + 2.dp.toPx()))
        }
        clipRect(left, top - 2.dp.toPx(), size.width, bottom + 1) {
            for (trace in traces) {
                val line = trace.line
                if (line.times.size == 1) drawCircle(trace.color, 3.dp.toPx(), Offset(x(line.times[0]), y(line.values[0])))
                if (line.times.size < 2) continue
                val path = Path()
                path.moveTo(x(line.times[0]), y(line.values[0]))
                for (i in 1 until line.times.size) path.lineTo(x(line.times[i]), y(line.values[i]))
                drawPath(path, trace.color, style = Stroke(1.5.dp.toPx()))
            }
            if (cursor != null && cursor in start..end) drawLine(Colors.onSurface, Offset(x(cursor), top), Offset(x(cursor), bottom), 1.dp.toPx())
        }
    }
}

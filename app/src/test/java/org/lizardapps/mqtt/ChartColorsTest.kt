package org.lizardapps.mqtt

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lizardapps.mqtt.ui.ChartColors
import org.lizardapps.mqtt.ui.Colors
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.sqrt

/** Contrast of WCAG, and distance in OKLab as seen with the deuteranopia and protanopia matrices of Machado et al. (2009). */
class ChartColorsTest {
    private val protanopia = listOf(0.152286, 1.052583, -0.204868, 0.114503, 0.786281, 0.099216, -0.003882, -0.048116, 1.051998)
    private val deuteranopia = listOf(0.367322, 0.860646, -0.227968, 0.280085, 0.672501, 0.047413, -0.011820, 0.042940, 0.968881)

    private fun seen(color: Color, matrix: List<Double>?): List<Double> {
        val linear = listOf(color.red, color.green, color.blue).map { if (it <= 0.04045f) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        val (r, g, b) = if (matrix == null) linear else List(3) { i -> (0..2).sumOf { matrix[3 * i + it] * linear[it] }.coerceIn(0.0, 1.0) }
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return listOf(0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s, 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)
    }

    @Test fun seenOnTheSurfaceAndToldApart() {
        for (color in ChartColors) assertTrue("$color", (color.luminance() + 0.05) / (Colors.surface.luminance() + 0.05) >= 3)
        for (matrix in listOf(null, protanopia, deuteranopia)) for ((i, a) in ChartColors.withIndex()) for (b in ChartColors.drop(i + 1)) {
            val distance = sqrt(seen(a, matrix).zip(seen(b, matrix)).sumOf { (x, y) -> (x - y) * (x - y) })
            assertTrue("$a $b $distance", distance >= 0.15)
        }
    }
}

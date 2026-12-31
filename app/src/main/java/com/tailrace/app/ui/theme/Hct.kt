package com.tailrace.app.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A color as Material 3 reckons with it: how it is seen ([hue] in degrees and [chroma], from the CAM16
 * color model) and how light it is ([tone], CIE L*, 0 to 100). What little the app needs of it, so that
 * Google's library of Android views, which has it too, isn't in the app for this alone.
 */
internal class Hct(val hue: Double, val chroma: Double, val tone: Double) {
    /** [hue] moved half way towards that of [other], by [MAX_TURN] degrees at most: still the same color, but one that goes with it. */
    fun harmonizedWith(other: Hct): Hct {
        val between = (other.hue - hue).mod(360.0)
        val apart = minOf(between, 360 - between)
        val turn = minOf(apart / 2, MAX_TURN)
        return Hct((hue + if (between <= 180) turn else -turn).mod(360.0), chroma, tone)
    }

    fun withTone(tone: Double) = Hct(hue, chroma, tone)

    /** The color on screen; as colorful as a screen can show it at this lightness, where [chroma] is more than that. */
    fun toColor(): Color {
        if (tone <= 0.0001) return Color.Black
        if (tone >= 99.9999) return Color.White
        linearRgb(chroma)?.let { return it.toColor() }
        var shown = 0.0
        var tooMuch = chroma
        repeat(STEPS) {
            val middle = (shown + tooMuch) / 2
            if (linearRgb(middle) != null) shown = middle else tooMuch = middle
        }
        return (linearRgb(shown) ?: luminanceOf(tone).let { doubleArrayOf(it, it, it) }).toColor()
    }

    /** The red, green and blue light (0 to 1) of this hue and tone with [chroma]; null when there is no such color on a screen. */
    private fun linearRgb(chroma: Double): DoubleArray? {
        val wanted = luminanceOf(tone)
        var dark = 0.0
        var light = 100.0
        var rgb = doubleArrayOf(0.0, 0.0, 0.0)
        repeat(STEPS) {
            val middle = (dark + light) / 2
            rgb = linearRgb(hue, chroma, middle)
            if (RED * rgb[0] + GREEN * rgb[1] + BLUE * rgb[2] < wanted) dark = middle else light = middle
        }
        return rgb.takeIf { it.all { c -> c in -ROUNDING..1 + ROUNDING } }
    }

    companion object {
        private const val MAX_TURN = 15.0
        private const val STEPS = 40

        /** Less than half a step of the 255 a screen has. */
        private const val ROUNDING = 0.0001

        private const val RED = 0.2126
        private const val GREEN = 0.7152
        private const val BLUE = 0.0722

        // The surroundings a color is seen in, the usual ones: a grey half as light as white, average light around.
        private val white = seen(95.047, 100.0, 108.883)
        private val adapting = 200 / PI * luminanceOf(50.0)
        private const val SURROUND = 0.69
        private val discount = (1 - 1 / 3.6 * exp((-adapting - 42) / 92)).coerceIn(0.0, 1.0)
        private val gains = DoubleArray(3) { discount * (100 / white[it]) + 1 - discount }
        private val adaptation = (1 / (5 * adapting + 1)).pow(4).let { k -> k * adapting + 0.1 * (1 - k) * (1 - k) * cbrt(5 * adapting) }
        private val background = luminanceOf(50.0)
        private val exponent = SURROUND * (1.48 + sqrt(background))
        private val brightness = 0.725 / background.pow(0.2)
        private val colorfulness = (1.64 - 0.29.pow(background)).pow(0.73)
        private val whiteResponse = DoubleArray(3) { response(gains[it] * white[it]) }.let { (r, g, b) -> (2 * r + g + 0.05 * b) * brightness }

        fun of(color: Color): Hct {
            val r = linear(color.red)
            val g = linear(color.green)
            val b = linear(color.blue)
            val y = RED * r + GREEN * g + BLUE * b
            val cone = seen(
                100 * (0.41233895 * r + 0.35762064 * g + 0.18051042 * b),
                100 * y,
                100 * (0.01932141 * r + 0.11916382 * g + 0.95034478 * b),
            )
            val (ra, ga, ba) = DoubleArray(3) { response(gains[it] * cone[it]) }
            val across = (11 * ra - 12 * ga + ba) / 11
            val up = (ra + ga - 2 * ba) / 9
            val hue = Math.toDegrees(atan2(up, across)).mod(360.0)
            val lightness = 100 * ((40 * ra + 20 * ga + ba) / 20 * brightness / whiteResponse).pow(exponent)
            val t = hueWeight(hue) * hypot(across, up) / ((20 * ra + 20 * ga + 21 * ba) / 20 + 0.305)
            return Hct(hue, t.pow(0.9) * colorfulness * sqrt(lightness / 100), toneOf(y))
        }

        /** The light of the color CAM16 calls [hue], [chroma] and [lightness]. */
        private fun linearRgb(hue: Double, chroma: Double, lightness: Double): DoubleArray {
            if (lightness <= 0) return doubleArrayOf(0.0, 0.0, 0.0)
            val t = (chroma / sqrt(lightness / 100) / colorfulness).pow(1 / 0.9)
            val p2 = whiteResponse * (lightness / 100).pow(1 / exponent) / brightness
            val cosine = cos(Math.toRadians(hue))
            val sine = sin(Math.toRadians(hue))
            val gamma = 23 * (p2 + 0.305) * t / (23 * hueWeight(hue) + 11 * t * cosine + 108 * t * sine)
            val a = gamma * cosine
            val b = gamma * sine
            val r = light((460 * p2 + 451 * a + 288 * b) / 1403) / gains[0]
            val g = light((460 * p2 - 891 * a - 261 * b) / 1403) / gains[1]
            val c = light((460 * p2 - 220 * a - 6300 * b) / 1403) / gains[2]
            val x = (1.8620678 * r - 1.0112547 * g + 0.14918678 * c) / 100
            val y = (0.38752654 * r + 0.62144744 * g - 0.00897398 * c) / 100
            val z = (-0.0158415 * r - 0.03412294 * g + 1.0499644 * c) / 100
            return doubleArrayOf(
                3.2413774792 * x - 1.5376652402 * y - 0.4985366640 * z,
                -0.9691452513 * x + 1.8758853451 * y + 0.0415658515 * z,
                0.0556209901 * x - 0.2039552413 * y + 1.0571799111 * z,
            )
        }

        private fun hueWeight(hue: Double): Double = 50_000 / 13.0 * 0.25 * (cos(Math.toRadians(hue) + 2) + 3.8) * brightness

        /** What each kind of cone in the eye gets of a color. */
        private fun seen(x: Double, y: Double, z: Double) = doubleArrayOf(
            0.401288 * x + 0.650173 * y - 0.051461 * z,
            -0.250268 * x + 1.204414 * y + 0.045854 * z,
            -0.002079 * x + 0.048952 * y + 0.953127 * z,
        )

        private fun response(cone: Double): Double {
            val f = (adaptation * abs(cone) / 100).pow(0.42)
            return sign(cone) * 400 * f / (f + 27.13)
        }

        /** The other way around: the light that makes a [response]. */
        private fun light(response: Double): Double =
            sign(response) * 100 / adaptation * (27.13 * abs(response) / (400 - abs(response))).coerceAtLeast(0.0).pow(1 / 0.42)

        private fun luminanceOf(tone: Double): Double {
            val f = (tone + 16) / 116
            return if (tone > 8) f * f * f else tone * 27 / 24389
        }

        private fun toneOf(luminance: Double): Double = if (luminance > 216.0 / 24389) 116 * cbrt(luminance) - 16 else luminance * 24389 / 27

        private fun linear(channel: Float): Double = if (channel <= 0.040449936f) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

        private fun DoubleArray.toColor(): Color {
            val (r, g, b) = map { c -> (if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055).coerceIn(0.0, 1.0).toFloat() }
            return Color(r, g, b)
        }
    }
}

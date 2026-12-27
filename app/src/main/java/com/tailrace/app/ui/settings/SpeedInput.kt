package com.tailrace.app.ui.settings

import androidx.compose.foundation.text.input.InputTransformation
import com.tailrace.app.domain.model.SpeedUnit

/** Typing a speed: what the field accepts and how a saved number reads back. */
object SpeedInput {
    /**
     * The field's text after the user typed [typed], or null when the keystroke is not allowed
     * (a letter, a second point, a third decimal, more than the largest speed). A comma counts as
     * a point, and a leading zero is dropped ("05" is "5") so the default 0 can be typed over.
     */
    fun accept(typed: String): String? {
        val text = plain(typed)
        if (text.any { !it.isDigit() && it != '.' } || text.count { it == '.' } > 1) return null
        val whole = text.substringBefore('.')
        val fraction = if ('.' in text) text.substringAfter('.') else null
        if (fraction != null && fraction.length > MAX_DECIMALS) return null
        val trimmed = whole.trimStart('0').ifEmpty { if (text.isEmpty() || (whole.isEmpty() && fraction == null)) "" else "0" }
        val result = if (fraction == null) trimmed else "${trimmed.ifEmpty { "0" }}.$fraction"
        if ((result.toDoubleOrNull() ?: 0.0) > SpeedUnit.MAX_VALUE) return null
        return result
    }

    /** The number a text stands for: nothing or a lone point is 0, which means no limit. */
    fun value(text: String): Double = plain(text).toDoubleOrNull() ?: 0.0

    /** With the digits 0 to 9 and a point, whatever digits and decimal sign the keyboard has (Arabic, Hindi, …). */
    private fun plain(text: String): String = buildString {
        for (c in text) {
            val digit = Character.digit(c, 10)
            when {
                digit >= 0 -> append('0' + digit)
                c == ',' || c == ARABIC_POINT -> append('.')
                else -> append(c)
            }
        }
    }

    /** A saved number as the field shows it: "2", "2.5", never "2.0". */
    fun text(value: Double): String {
        if (value == Math.floor(value)) return value.toLong().toString()
        return "%.${MAX_DECIMALS}f".format(java.util.Locale.ROOT, value).trimEnd('0').trimEnd('.')
    }

    /** Only what [accept] takes is typed, as it rewrites it (a comma is a point, "05" is "5"). */
    val Transformation = InputTransformation {
        val typed = asCharSequence().toString()
        when (val accepted = accept(typed)) {
            null -> revertAllChanges()
            typed -> Unit
            else -> replace(0, length, accepted)
        }
    }

    private const val MAX_DECIMALS = 2
    private const val ARABIC_POINT = '\u066B'
}

/**
 * The values a field has sent to be saved and not seen saved yet, oldest first. Saving takes a
 * moment, so while someone types the saved value is an earlier one of theirs; this tells it from a
 * value that was changed elsewhere.
 */
internal class SentValues {
    private val waiting = ArrayDeque<Double>()

    fun add(value: Double) {
        if (waiting.lastOrNull() != value) waiting.addLast(value)
    }

    /** True when [saved] is one of this field's own; those sent before it won't come any more. */
    fun comesBack(saved: Double): Boolean {
        val at = waiting.indexOf(saved)
        if (at < 0) waiting.clear() else repeat(at + 1) { waiting.removeFirst() }
        return at >= 0
    }
}

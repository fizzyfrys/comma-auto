package ai.comma.auto.render

import kotlin.math.max
import kotlin.math.min

/** One part of an alert, already split into lines that fit. */
internal data class AlertText(val lines: List<String>, val size: Float)

internal object HudText {
    const val LINE_HEIGHT = 1.2f

    /** Splits [text] into lines of at most [maxWidth], or returns null if one word alone is wider. */
    fun wrap(text: String, maxWidth: Float, width: (String) -> Float): List<String>? {
        val lines = ArrayList<String>()
        for (word in text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val joined = lines.lastOrNull()?.let { "$it $word" }
            when {
                joined != null && width(joined) <= maxWidth -> lines[lines.lastIndex] = joined
                width(word) <= maxWidth -> lines.add(word)
                else -> return null
            }
        }
        return lines
    }

    /**
     * Top of a label of [height] next to a mark from [markTop] to [markBottom]: on the preferred side if it stays between
     * [top] and [bottom], else on the other side, else null.
     */
    fun beside(markTop: Float, markBottom: Float, height: Float, gap: Float, top: Float, bottom: Float, below: Boolean): Float? {
        val under = max(markBottom + gap, top).takeIf { it + height <= bottom }
        val over = min(markTop - gap, bottom).let { it - height }.takeIf { it >= top }
        return if (below) under ?: over else over ?: under
    }

    /**
     * Largest sizes at which the whole alert fits. Unlike other text, an alert is never cut off: if it has to, it goes
     * below the usual smallest size. [width] measures a text at a size.
     */
    fun fitAlert(
        title: String,
        text: String,
        titleSize: Float,
        textSize: Float,
        maxWidth: Float,
        maxHeight: Float,
        titleWidth: (String, Float) -> Float,
        textWidth: (String, Float) -> Float,
    ): Pair<AlertText, AlertText> {
        var factor = 1f
        while (true) {
            val a = titleSize * factor
            val b = textSize * factor
            val titleLines = wrap(title, maxWidth) { titleWidth(it, a) }
            val textLines = wrap(text, maxWidth) { textWidth(it, b) }
            val fits = titleLines != null && textLines != null &&
                (titleLines.size * a + textLines.size * b) * LINE_HEIGHT <= maxHeight
            if (fits || a < 4f) {
                return AlertText(titleLines ?: listOf(title), a) to AlertText(textLines ?: listOf(text), b)
            }
            factor *= 0.95f
        }
    }
}

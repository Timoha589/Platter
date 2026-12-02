package com.platter.lyrics

import java.text.BreakIterator
import java.util.Locale

/** A slice of shaped text on a single visual line, in one reading direction. */
data class GlyphBand(val left: Float, val top: Float, val right: Float, val bottom: Float, val rtl: Boolean) {
    val width get() = right - left
}

class CueSweep(val index: Int, val cue: KaraokeText.Cue, val bands: List<GlyphBand>) {
    private val width = bands.sumOf { it.width.toDouble() }.toFloat()
    private val sustain = ((cue.durationMs - 180) / 820f).coerceIn(0f, 1f)
    val canGlow get() = sustain > 0f

    // Both ends of the feather travel outside the cue, so there is no flash on its first or last frame.
    fun forEachBand(fill: Float, em: Float, draw: (GlyphBand, Float, Float) -> Unit) {
        val feather = minOf(em * 0.60f, width)
        var edge = (width + feather) * fill - feather
        for (band in bands) {
            val bright = if (band.rtl) band.right - edge else band.left + edge
            draw(band, bright, if (band.rtl) bright - feather else bright + feather)
            edge -= band.width
        }
    }

    /** Glow builds on held syllables. */
    fun emphasis(fill: Float): Float {
        val arc = 4f * fill * (1f - fill)
        return sustain * arc * arc
    }

    companion object {
        const val UPCOMING_GRAY = 0xFF707070.toInt()
        @JvmStatic
        fun rowColor(start: Int, activeStart: Int?): Int =
            if (activeStart == null || start > activeStart) UPCOMING_GRAY else 0xFFFFFFFF.toInt()
        const val LIFT_EM = 0.085f
        const val GLOW_RADIUS_EM = 0.13f
        const val GLOW_ALPHA = 0.36f
    }
}

/** Adjacent syllables brighten independently but share a baseline as their word rises. */
class SungWord(val syllables: List<CueSweep>) {
    private val duration = syllables.sumOf { it.cue.durationMs.toLong() }
    private val strength = ((duration - 180) / 820f).coerceIn(0f, 1f)

    fun lift(em: Float, fillOf: (CueSweep) -> Float): Float {
        if (strength == 0f) return 0f
        // Sung time only moves forward across a syllable boundary and holds in vocal gaps.
        val progress = syllables.sumOf { it.cue.durationMs * fillOf(it).toDouble() } / duration
        val arc = 4.0 * progress * (1.0 - progress)
        return em * CueSweep.LIFT_EM * strength * (arc * arc).toFloat()
    }
}

/** Measure only on layout changes. A wrapped or bidirectional cue still has one continuous sweep. */
fun KaraokeText.measureWords(
    lineAt: (Int) -> Int,
    rtlAt: (Int) -> Boolean,
    measureBand: (from: Int, until: Int, line: Int, rtl: Boolean) -> GlyphBand?,
): List<SungWord> {
    val boundaries = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(value) }
    val words = linkedMapOf<Int, MutableList<CueSweep>>()
    cues.forEachIndexed { index, cue ->
        // A provider can include quotes, punctuation or a trailing space in a syllable.
        val letter = (cue.from until cue.until).firstOrNull { Character.isLetterOrDigit(value.codePointAt(it)) }
        val wordEnd = boundaries.following(letter ?: cue.from)
        val bands = measureBands(cue, lineAt, rtlAt, measureBand)
        words.getOrPut(wordEnd) { mutableListOf() }.add(CueSweep(index, cue, bands))
    }
    return words.values.map(::SungWord)
}

private fun KaraokeText.measureBands(
    cue: KaraokeText.Cue,
    lineAt: (Int) -> Int,
    rtlAt: (Int) -> Boolean,
    measureBand: (Int, Int, Int, Boolean) -> GlyphBand?,
): List<GlyphBand> {
    val bands = mutableListOf<GlyphBand>()
    var from = cue.from
    while (from < cue.until) {
        if (value[from] == '\n' || value[from] == '\r') {
            from++
            continue
        }
        val line = lineAt(from)
        val rtl = rtlAt(from)
        var until = from + 1
        while (until < cue.until && value[until] != '\n' && value[until] != '\r' &&
            lineAt(until) == line && rtlAt(until) == rtl) until++
        measureBand(from, until, line, rtl)?.let(bands::add)
        from = until
    }
    return bands
}

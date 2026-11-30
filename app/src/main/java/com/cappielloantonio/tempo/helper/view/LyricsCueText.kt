package com.cappielloantonio.tempo.helper.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.os.Build
import android.text.Layout
import android.util.AttributeSet
import android.widget.TextView
import com.platter.lyrics.KaraokeText

class LyricsCueText(context: Context, attrs: AttributeSet?) : TextView(context, attrs) {
    private data class CuePart(val path: Path, val bounds: RectF)

    private val gray = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KaraokeText.UPCOMING_GRAY
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    }
    private var cues = emptyList<KaraokeText.Cue>()
    private var fills = FloatArray(0)
    private var hasUnfilledCues = false
    private var measuredLayout: Layout? = null
    private var cueParts = emptyList<List<CuePart>>()

    fun setKaraoke(lyric: KaraokeText) {
        text = lyric.value
        cues = lyric.cues
        fills = FloatArray(cues.size) { 1f }
        hasUnfilledCues = false
        measuredLayout = null
    }

    /** A null clock restores the normal text color when the line stops being active. */
    fun update(clockMs: Long?, frameMs: Long): Long {
        val animated = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()
        var changed = false
        var next = Long.MAX_VALUE
        for ((index, cue) in cues.withIndex()) {
            val fill = when {
                clockMs == null -> 1f
                animated -> cue.fillAt(clockMs)
                clockMs >= cue.startMs -> 1f
                else -> 0f
            }
            if (fills[index] != fill) {
                fills[index] = fill
                changed = true
            }
            if (clockMs != null) {
                if (animated) next = minOf(next, cue.delayUntilChange(clockMs, frameMs))
                else if (clockMs < cue.startMs) next = minOf(next, cue.startMs - clockMs)
            }
        }
        if (changed) {
            hasUnfilledCues = fills.any { it < 1f }
            invalidate()
        }
        return next
    }

    override fun onDraw(canvas: Canvas) {
        val textLayout = layout
        if (!hasUnfilledCues || textLayout == null) {
            super.onDraw(canvas)
            return
        }
        if (measuredLayout !== textLayout) {
            cueParts = cues.map { measureCue(textLayout, it) }
            measuredLayout = textLayout
        }

        // Tint only the unfilled glyph pixels, preserving a single text layout and its antialiasing.
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        super.onDraw(canvas)
        canvas.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
        for ((index, parts) in cueParts.withIndex()) {
            val fill = fills[index]
            if (fill >= 1f) continue
            var filledWidth = parts.fold(0f) { total, part -> total + part.bounds.width() } * fill
            for ((path, bounds) in parts) {
                val edge = bounds.left + filledWidth.coerceIn(0f, bounds.width())
                if (edge < bounds.right) {
                    val clip = canvas.save()
                    canvas.clipPath(path)
                    canvas.drawRect(edge, bounds.top, bounds.right, bounds.bottom, gray)
                    canvas.restoreToCount(clip)
                }
                filledWidth -= bounds.width()
            }
        }
        canvas.restoreToCount(layer)
    }

    /** A cue that wraps fills over each successive visual line. */
    private fun measureCue(layout: Layout, cue: KaraokeText.Cue): List<CuePart> {
        val selection = Path()
        layout.getSelectionPath(cue.from, cue.until, selection)
        val firstLine = layout.getLineForOffset(cue.from)
        val lastLine = layout.getLineForOffset(cue.until - 1)
        return (firstLine..lastLine).mapNotNull { line ->
            val path = Path().apply {
                addRect(layout.getLineLeft(line), layout.getLineTop(line).toFloat(),
                    layout.getLineRight(line), layout.getLineBottom(line).toFloat(), Path.Direction.CW)
                op(selection, Path.Op.INTERSECT)
            }
            val bounds = RectF()
            path.computeBounds(bounds, true)
            if (bounds.isEmpty) null else CuePart(path, bounds)
        }
    }
}

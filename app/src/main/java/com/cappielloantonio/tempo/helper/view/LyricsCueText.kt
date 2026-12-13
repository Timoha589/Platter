package com.cappielloantonio.tempo.helper.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import android.graphics.Shader
import android.os.Build
import android.text.Layout
import android.util.AttributeSet
import android.widget.TextView
import com.platter.lyrics.CueSweep
import com.platter.lyrics.GlyphBand
import com.platter.lyrics.KaraokeText
import com.platter.lyrics.SungWord
import com.platter.lyrics.measureWords
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

class LyricsCueText(context: Context, attrs: AttributeSet?) : TextView(context, attrs) {
    private data class GlyphGlow(val mask: Bitmap, val left: Float, val top: Float)

    private var lyric: KaraokeText? = null
    private var fills = FloatArray(0)
    private var hasUnfilledCues = false
    private var measuredLayout: Layout? = null
    private var glyphMask: Bitmap? = null
    private var glowMasks = emptyMap<GlyphBand, GlyphGlow>()
    private var words = emptyList<SungWord>()

    // Only the active line needs native drawing objects. Plain lyrics never need them.
    private class SweepInk {
        val maskPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val glowPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE }
        val timedInk = Path()
        val fade = LinearGradient(0f, 0f, 1f, 0f, Color.WHITE, CueSweep.UPCOMING_GRAY, Shader.TileMode.CLAMP)
        val fadeMatrix = Matrix()
    }

    private var activeInk: SweepInk? = null

    fun setKaraoke(lyric: KaraokeText) {
        text = lyric.value
        this.lyric = lyric
        fills = FloatArray(lyric.cues.size) { 1f }
        hasUnfilledCues = false
        measuredLayout = null
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) measuredLayout = null
    }

    /** A null clock restores the normal text color when the line stops being active. */
    fun update(clockMs: Long?, frameMs: Long): Long {
        val cues = lyric?.cues ?: return Long.MAX_VALUE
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
        if (!hasUnfilledCues) {
            glyphMask = null
            glowMasks = emptyMap()
            words = emptyList()
            activeInk = null
            measuredLayout = null
        }
        return next
    }

    override fun onDraw(canvas: Canvas) {
        val textLayout = layout
        val karaoke = lyric
        if (!hasUnfilledCues || textLayout == null || karaoke == null) {
            super.onDraw(canvas)
            return
        }
        val sweepInk = activeInk ?: SweepInk().also { activeInk = it }
        if (measuredLayout !== textLayout) {
            measureWords(karaoke, textLayout, sweepInk.timedInk)
            val glyphs = rasterize(textLayout)
            glyphMask = glyphs
            val glowBands = words.flatMap { it.syllables }.filter { it.canGlow }.flatMap { it.bands }.distinct()
            glowMasks = if (glowBands.isEmpty() || textSize <= 0f) emptyMap() else {
                val blur = Paint().apply { maskFilter = BlurMaskFilter(textSize * CueSweep.GLOW_RADIUS_EM, BlurMaskFilter.Blur.NORMAL) }
                glowBands.associateWith { rasterizeGlow(glyphs, it, blur) }
            }
            measuredLayout = textLayout
        }
        val glyphs = glyphMask ?: return

        val origin = canvas.save()
        canvas.translate(compoundPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        if (glowMasks.isNotEmpty()) for (word in words) {
            val saved = canvas.save()
            canvas.translate(0f, -word.lift(textSize) { fills[it.index] })
            for (sweep in word.syllables) {
                val alpha = (255 * CueSweep.GLOW_ALPHA * sweep.emphasis(fills[sweep.index])).roundToInt()
                if (alpha == 0) continue
                sweepInk.glowPaint.alpha = alpha
                for (band in sweep.bands) {
                    val glow = glowMasks.getValue(band)
                    canvas.drawBitmap(glow.mask, glow.left, glow.top, sweepInk.glowPaint)
                }
            }
            canvas.restoreToCount(saved)
        }
        val ink = textLayout.paint
        ink.color = currentTextColor
        val plain = canvas.save()
        @Suppress("DEPRECATION")
        canvas.clipPath(sweepInk.timedInk, Region.Op.DIFFERENCE)
        textLayout.draw(canvas)
        canvas.restoreToCount(plain)

        for (word in words) {
            val saved = canvas.save()
            canvas.translate(0f, -word.lift(textSize) { fills[it.index] })
            for (sweep in word.syllables) sweepInk.drawSweep(canvas, glyphs, sweep, fills[sweep.index])
            canvas.restoreToCount(saved)
        }
        canvas.restoreToCount(origin)
    }

    private fun rasterize(layout: Layout): Bitmap {
        val mask = Bitmap.createBitmap(layout.width.coerceAtLeast(1), layout.height.coerceAtLeast(1), Bitmap.Config.ALPHA_8)
        mask.density = Bitmap.DENSITY_NONE
        val ink = layout.paint
        ink.color = Color.WHITE
        layout.draw(Canvas(mask))
        ink.color = currentTextColor
        return mask
    }

    private fun rasterizeGlow(glyphs: Bitmap, band: GlyphBand, blur: Paint): GlyphGlow {
        val left = floor(band.left)
        val top = floor(band.top)
        val source = Bitmap.createBitmap((ceil(band.right) - left).toInt(),
            (ceil(band.bottom) - top).toInt(), Bitmap.Config.ALPHA_8)
        source.density = Bitmap.DENSITY_NONE
        Canvas(source).apply {
            translate(-left, -top)
            clipRect(band.left, band.top, band.right, band.bottom)
            drawBitmap(glyphs, 0f, 0f, null)
        }
        // extractAlpha expands the cropped cue to fit the blur and returns its alignment offset.
        val offset = IntArray(2)
        val mask = source.extractAlpha(blur, offset)
        mask.density = Bitmap.DENSITY_NONE
        source.recycle()
        return GlyphGlow(mask, left + offset[0], top + offset[1])
    }

    private fun SweepInk.drawSweep(canvas: Canvas, glyphs: Bitmap, sweep: CueSweep, fill: Float) {
        sweep.forEachBand(fill, textSize) { band, bright, dim ->
            val clip = canvas.save()
            canvas.clipRect(band.left, band.top, band.right, band.bottom)
            maskPaint.shader = null
            maskPaint.color = if (fill == 0f) CueSweep.UPCOMING_GRAY else currentTextColor
            if (fill > 0f && fill < 1f) {
                fadeMatrix.setScale(dim - bright, 1f)
                fadeMatrix.postTranslate(bright, 0f)
                fade.setLocalMatrix(fadeMatrix)
                maskPaint.shader = fade
            }
            canvas.drawBitmap(glyphs, 0f, 0f, maskPaint)
            canvas.restoreToCount(clip)
        }
    }

    private fun measureWords(lyric: KaraokeText, layout: Layout, timedInk: Path) {
        timedInk.rewind()
        val selection = Path()
        val band = Path()
        val bounds = RectF()
        words = lyric.measureWords(layout::getLineForOffset, layout::isRtlCharAt) { from, until, line, rtl ->
            layout.getSelectionPath(from, until, selection)
            band.rewind()
            band.addRect(layout.getLineLeft(line), layout.getLineTop(line).toFloat(),
                layout.getLineRight(line), layout.getLineBottom(line).toFloat(), Path.Direction.CW)
            band.op(selection, Path.Op.INTERSECT)
            band.computeBounds(bounds, true)
            if (bounds.isEmpty) null else {
                timedInk.addRect(bounds, Path.Direction.CW)
                GlyphBand(bounds.left, bounds.top, bounds.right, bounds.bottom, rtl)
            }
        }
    }
}

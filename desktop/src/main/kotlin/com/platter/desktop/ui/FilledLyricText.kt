package com.platter.desktop.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import com.platter.lyrics.CueSweep
import com.platter.lyrics.GlyphBand
import com.platter.lyrics.KaraokeText
import com.platter.lyrics.measureWords
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import kotlin.math.ceil
import kotlin.math.floor

private val Upcoming = Color(CueSweep.UPCOMING_GRAY)
private val SweepColors = listOf(Color.White, Upcoming)

private data class GlyphGlow(val mask: ImageBitmap, val position: Offset)

@Composable
internal fun FilledLyricText(
    lyric: KaraokeText,
    lyricClock: () -> Long,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val layout = remember(lyric) { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        lyric.value,
        modifier.drawWithCache {
            val measured = layout.value ?: return@drawWithCache onDrawWithContent { drawContent() }
            val em = style.fontSize.toPx()
            val timedInk = Path()
            val words = lyric.measureWords(measured::getLineForOffset, { offset ->
                measured.getBidiRunDirection(offset) == ResolvedTextDirection.Rtl
            }) { from, until, line, rtl ->
                val bounds = measured.getPathForRange(from, until).getBounds().intersect(
                    Rect(measured.getLineLeft(line), measured.getLineTop(line), measured.getLineRight(line), measured.getLineBottom(line))
                )
                if (bounds.isEmpty) null else {
                    timedInk.addRect(bounds)
                    GlyphBand(bounds.left, bounds.top, bounds.right, bounds.bottom, rtl)
                }
            }
            val endMs = lyric.cues.maxOf { it.startMs.toLong() + it.durationMs }
            // Rasterize at the resting baseline. Filtering the mask lets the ink move by a
            // fraction of a pixel even when the font rasterizer hints text to whole pixels.
            val glyphs = ImageBitmap(measured.size.width.coerceAtLeast(1), measured.size.height.coerceAtLeast(1),
                ImageBitmapConfig.Alpha8)
            CanvasDrawScope().draw(this, layoutDirection, Canvas(glyphs), Size(glyphs.width.toFloat(), glyphs.height.toFloat())) {
                drawText(measured, Color.White, shadow = Shadow.None)
            }
            val paint = Paint().apply {
                color = Color.White
                filterQuality = FilterQuality.Low
            }
            val glowBands = words.flatMap { it.syllables }.filter { it.canGlow }.flatMap { it.bands }.distinct()
            val sigma = em * CueSweep.GLOW_RADIUS_EM
            val glowMasks = if (glowBands.isEmpty() || sigma <= 0f) emptyMap() else {
                ImageFilter.makeBlur(sigma, sigma, FilterTileMode.DECAL).use { filter ->
                    val blurPaint = Paint().apply { asFrameworkPaint().imageFilter = filter }
                    try {
                        val padding = ceil(3 * sigma).toInt() + 1
                        glowBands.associateWith { rasterizeGlow(glyphs, it, padding, paint, blurPaint) }
                    } finally {
                        blurPaint.asFrameworkPaint().imageFilter = null
                    }
                }
            }
            val glowPaint = Paint().apply {
                color = Color.White
                filterQuality = FilterQuality.Low
            }
            onDrawWithContent {
                val clock = lyricClock()
                if (clock >= endMs) {
                    drawContent()
                    return@onDrawWithContent
                }
                if (glowMasks.isNotEmpty()) for (word in words) {
                    translate(top = -word.lift(em) { it.cue.fillAt(clock) }) {
                        for (sweep in word.syllables) {
                            val emphasis = sweep.emphasis(sweep.cue.fillAt(clock))
                            if (emphasis <= 0f) continue
                            glowPaint.alpha = CueSweep.GLOW_ALPHA * emphasis
                            for (band in sweep.bands) {
                                val glow = glowMasks.getValue(band)
                                drawContext.canvas.drawImage(glow.mask, glow.position, glowPaint)
                            }
                        }
                    }
                }
                // Draw all ink over the glow, including punctuation without timing.
                clipPath(timedInk, ClipOp.Difference) { this@onDrawWithContent.drawContent() }
                for (word in words) {
                    translate(top = -word.lift(em) { it.cue.fillAt(clock) }) {
                        for (sweep in word.syllables) drawSweep(glyphs, paint, sweep, sweep.cue.fillAt(clock), em)
                    }
                }
            }
        },
        color = PlatterColors.White,
        style = style,
        onTextLayout = { layout.value = it },
    )
}

private fun rasterizeGlow(glyphs: ImageBitmap, band: GlyphBand, padding: Int, paint: Paint, blurPaint: Paint): GlyphGlow {
    val bounds = Rect(floor(band.left) - padding, floor(band.top) - padding,
        ceil(band.right) + padding, ceil(band.bottom) + padding)
    val mask = ImageBitmap(bounds.width.toInt(), bounds.height.toInt(), ImageBitmapConfig.Alpha8)
    val canvas = Canvas(mask)
    canvas.translate(-bounds.left, -bounds.top)
    // Clip the source glyphs inside the layer. The blur is applied when that clip has been restored.
    canvas.saveLayer(bounds, blurPaint)
    canvas.clipRect(band.left, band.top, band.right, band.bottom)
    canvas.drawImage(glyphs, Offset.Zero, paint)
    canvas.restore()
    return GlyphGlow(mask, bounds.topLeft)
}

private fun DrawScope.drawSweep(glyphs: ImageBitmap, paint: Paint, sweep: CueSweep, fill: Float, em: Float) {
    sweep.forEachBand(fill, em) { band, bright, dim ->
        clipRect(band.left, band.top, band.right, band.bottom) {
            val canvas = drawContext.canvas
            paint.shader = null
            paint.color = if (fill == 0f) Upcoming else Color.White
            if (fill > 0f && fill < 1f) {
                paint.shader = LinearGradientShader(Offset(bright, 0f), Offset(dim, 0f), SweepColors)
            }
            canvas.drawImage(glyphs, Offset.Zero, paint)
        }
    }
}

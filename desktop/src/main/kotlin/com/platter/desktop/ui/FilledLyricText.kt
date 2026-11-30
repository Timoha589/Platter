package com.platter.desktop.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import com.platter.lyrics.KaraokeText

private data class CuePart(val path: Path, val bounds: Rect)

@Composable
internal fun FilledLyricText(
    lyric: KaraokeText,
    lyricClock: () -> Long,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val layout = remember(lyric) { mutableStateOf<TextLayoutResult?>(null) }
    val fills = remember(lyric, lyricClock) {
        derivedStateOf {
            val clockMs = lyricClock()
            lyric.cues.map { it.fillAt(clockMs) }
        }
    }
    Text(
        lyric.value,
        modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
            val measured = layout.value
            val cueParts = if (measured == null) emptyList() else lyric.cues.map { measureCue(measured, it) }
            onDrawWithContent {
                drawContent()
                val progress = fills.value
                for ((index, parts) in cueParts.withIndex()) {
                    val fill = progress[index]
                    if (fill >= 1f) continue
                    var filledWidth = parts.fold(0f) { total, part -> total + part.bounds.width } * fill
                    for ((path, bounds) in parts) {
                        val edge = bounds.left + filledWidth.coerceIn(0f, bounds.width)
                        if (edge < bounds.right) {
                            // Only the already drawn glyph pixels take the new color.
                            clipPath(path) {
                                drawRect(
                                    Color(KaraokeText.UPCOMING_GRAY),
                                    topLeft = Offset(edge, bounds.top),
                                    size = Size(bounds.right - edge, bounds.height),
                                    blendMode = BlendMode.SrcAtop,
                                )
                            }
                        }
                        filledWidth -= bounds.width
                    }
                }
            }
        },
        color = PlatterColors.White,
        style = style,
        onTextLayout = { layout.value = it },
    )
}

private fun measureCue(layout: TextLayoutResult, cue: KaraokeText.Cue): List<CuePart> {
    val selection = layout.getPathForRange(cue.from, cue.until)
    val firstLine = layout.getLineForOffset(cue.from)
    val lastLine = layout.getLineForOffset(cue.until - 1)
    return (firstLine..lastLine).mapNotNull { line ->
        val band = Path().apply {
            addRect(Rect(layout.getLineLeft(line), layout.getLineTop(line), layout.getLineRight(line), layout.getLineBottom(line)))
        }
        val path = Path.combine(PathOperation.Intersect, selection, band)
        val bounds = path.getBounds()
        if (bounds.isEmpty) null else CuePart(path, bounds)
    }
}

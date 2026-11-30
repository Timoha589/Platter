@file:OptIn(ExperimentalTestApi::class)

package com.platter.desktop

import androidx.compose.foundation.background
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.platter.desktop.ui.FilledLyricText
import com.platter.lyrics.KaraokeText
import kotlin.test.Test
import kotlin.test.assertTrue

class LyricsFillTest {
    @Test
    fun `the left half of a cue turns white first and seeking backwards clears it`() = runDesktopComposeUiTest(420, 160) {
        val word = "MMMM"
        val input = KaraokeText.ByteLine(0, word, 1_000, listOf(KaraokeText.ByteCue(0, null, 0, 3)))
        val lyric = KaraokeText.byLine(listOf(input)).getValue(0)
        val clock = mutableLongStateOf(0)
        setContent {
            FilledLyricText(lyric, { clock.longValue }, TextStyle(fontSize = 60.sp), Modifier.background(Color.Black))
        }

        fun inkColumns(color: Int): List<Int> {
            val pixels = onNodeWithText(word).captureToImage().toPixelMap()
            return (0 until pixels.width).filter { x ->
                (0 until pixels.height).any { y -> pixels[x, y].toArgb() == color }
            }
        }

        val white = Color.White.toArgb()
        val gray = KaraokeText.UPCOMING_GRAY
        val unfilled = inkColumns(gray)
        assertTrue(unfilled.isNotEmpty())
        assertTrue(inkColumns(white).isEmpty())

        runOnIdle { clock.longValue = 500 }
        assertTrue(inkColumns(white).last() < inkColumns(gray).first())

        runOnIdle { clock.longValue = 1_000 }
        assertTrue(inkColumns(gray).isEmpty())
        assertTrue(inkColumns(white) == unfilled)

        runOnIdle { clock.longValue = 0 }
        assertTrue(inkColumns(white).isEmpty())
        assertTrue(inkColumns(gray) == unfilled)
    }
}

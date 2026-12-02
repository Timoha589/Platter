@file:OptIn(ExperimentalTestApi::class)

package com.platter.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.platter.desktop.ui.FilledLyricText
import com.platter.lyrics.CueSweep
import com.platter.lyrics.KaraokeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LyricsFillTest {
    @Test
    fun `a sustained cue glows past both edges and leaves a distant upcoming cue dim`() = runDesktopComposeUiTest(760, 150) {
        val blocks = "████"
        val text = "$blocks    $blocks"
        val blockBytes = blocks.toByteArray().size
        val cues = listOf(
            KaraokeText.ByteCue(0, 1000, 0, blockBytes - 1),
            KaraokeText.ByteCue(1200, 2200, blockBytes + 4, text.toByteArray().lastIndex),
        )
        val lyric = KaraokeText.byLine(listOf(KaraokeText.ByteLine(0, text, 2200, cues))).getValue(0)
        val clock = mutableLongStateOf(0)
        setContent {
            FilledLyricText(
                lyric, { clock.longValue }, TextStyle(fontSize = 64.sp, textAlign = TextAlign.Center),
                Modifier.fillMaxWidth().background(Color.Black),
            )
        }

        fun columns(): List<Float> {
            val pixels = onNodeWithText(text).captureToImage().toPixelMap()
            return (0 until pixels.width).map { x -> (0 until pixels.height).maxOf { y -> pixels[x, y].red } }
        }
        val resting = columns()
        val ink = resting.indices.filter { resting[it] > 0.3f }
        val (firstEnd, nextStart) = ink.zipWithNext().maxBy { (left, right) -> right - left }

        runOnIdle { clock.longValue = 500 }
        val glowing = columns()
        for ((near, far) in listOf(ink.first() - 2 to ink.first() - 8, firstEnd + 2 to firstEnd + 8)) {
            assertTrue(glowing[near] > resting[near] + 0.02f, "The glow should cross the cue edge at $near")
            assertTrue(glowing[near] > glowing[far], "The glow should fade outside the cue edge")
        }
        assertEquals(resting.drop(nextStart), glowing.drop(nextStart))
    }

    @Test
    fun `word-timed rows match playback before the intro after advancing and after seeking back`() {
        val starts = listOf(1000, 2500, 4000)
        fun colors(active: Int?) = starts.map { CueSweep.rowColor(it, active) }
        val gray = CueSweep.UPCOMING_GRAY
        val white = Color.White.toArgb()
        assertEquals(listOf(gray, gray, gray), colors(null))
        assertEquals(listOf(white, white, gray), colors(2500))
        assertEquals(listOf(white, gray, gray), colors(1000))
    }

    @Test
    fun `the left half of a cue turns white first and seeking backwards clears it`() = runDesktopComposeUiTest(420, 160) {
        val word = "MMMM"
        val input = KaraokeText.ByteLine(0, word, 1_000, listOf(KaraokeText.ByteCue(0, 1_000, 0, 3)))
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
        val gray = CueSweep.UPCOMING_GRAY
        val unfilled = inkColumns(gray)
        assertTrue(unfilled.isNotEmpty())
        assertTrue(inkColumns(white).isEmpty())

        runOnIdle { clock.longValue = 500 }
        val frame = onNodeWithText(word).captureToImage().toPixelMap()
        val peaks = unfilled.map { x -> (0 until frame.height).maxOf { y -> frame[x, y].red } }
        assertTrue(peaks.first() > 0.95f && peaks.last() < 0.65f)
        assertTrue(peaks.filter { it in 0.65f..0.95f }.distinct().size > 4)

        runOnIdle { clock.longValue = 1_000 }
        assertTrue(inkColumns(gray).isEmpty())
        assertTrue(inkColumns(white) == unfilled)

        runOnIdle { clock.longValue = 0 }
        assertTrue(inkColumns(white).isEmpty())
        assertTrue(inkColumns(gray) == unfilled)
    }

    @Test
    fun `a sustained second syllable lifts its whole word while the next word stays still`() = runDesktopComposeUiTest(460, 110) {
        val text = "MMMM за"
        val cues = listOf(KaraokeText.ByteCue(0, 200, 0, 1), KaraokeText.ByteCue(200, 1200, 2, 3),
            KaraokeText.ByteCue(1400, 1580, 5, text.toByteArray().lastIndex))
        val lyric = KaraokeText.byLine(listOf(KaraokeText.ByteLine(0, text, 1580, cues))).getValue(0)
        val clock = mutableLongStateOf(0)
        setContent {
            FilledLyricText(lyric, { clock.longValue }, TextStyle(fontSize = 60.sp), Modifier.background(Color.Black))
        }
        fun tops(): Pair<Int, Int> {
            val pixels = onNodeWithText(text).captureToImage().toPixelMap()
            fun top(xs: IntRange) = (0 until pixels.height).first { y -> xs.any { x -> pixels[x, y].red > 0.35f } }
            return top(0 until pixels.width / 4) to top(pixels.width * 4 / 5 until pixels.width)
        }
        val (word, next) = tops()
        runOnIdle { clock.longValue = 200 }
        assertTrue(tops().first < word, "The word must stay lifted at a syllable boundary")
        // The first syllable is fully white here, so only its vertical movement changes the ink.
        val centers = (200L..280L step 8).map { time ->
            runOnIdle { clock.longValue = time }
            val pixels = onNodeWithText(text).captureToImage().toPixelMap()
            var ink = 0.0
            var moment = 0.0
            for (y in 0 until pixels.height) for (x in 0 until pixels.width / 4) {
                val coverage = pixels[x, y].red
                ink += coverage
                moment += y * coverage
            }
            moment / ink
        }
        assertTrue(centers.zipWithNext().all { (before, after) -> before - after in 0.01..0.5 },
            "The baseline should move by a fraction of a pixel each frame: $centers")
        runOnIdle { clock.longValue = 700 }
        val (lifted, waiting) = tops()
        assertTrue(lifted <= word - 3 && waiting == next)
        runOnIdle { clock.longValue = 1200 }
        assertTrue(tops() == (word to next))
        runOnIdle { clock.longValue = 1580 }
        val settled = tops().second
        runOnIdle { clock.longValue = 1490 }
        assertTrue(kotlin.math.abs(tops().second - settled) <= 1, "A 180 ms word should stay level")
    }

    @Test
    fun `a cue follows Hebrew reading direction then continues on the next visual line`() = runDesktopComposeUiTest(300, 180) {
        val text = "ממממ\nMMMM"
        val cue = KaraokeText.ByteCue(0, 1000, 0, text.toByteArray().lastIndex)
        val lyric = KaraokeText.byLine(listOf(KaraokeText.ByteLine(0, text, 1000, listOf(cue)))).getValue(0)
        val clock = mutableLongStateOf(0)
        setContent {
            FilledLyricText(lyric, { clock.longValue }, TextStyle(fontSize = 48.sp), Modifier.background(Color.Black))
        }
        fun columns(top: Boolean): List<Float> {
            val pixels = onNodeWithText(text).captureToImage().toPixelMap()
            val rows = if (top) 0 until pixels.height / 2 else pixels.height / 2 until pixels.height
            return (0 until pixels.width).map { x -> rows.maxOf { y -> pixels[x, y].red } }
        }
        val initial = columns(true)
        val ink = initial.indices.filter { initial[it] > 0.38f }
        runOnIdle { clock.longValue = 190 }
        val firstLine = columns(true)
        assertTrue(firstLine[ink.first()] < 0.65f && firstLine[ink.last()] > 0.95f)
        assertTrue(columns(false).max() < 0.65f)
        runOnIdle { clock.longValue = 850 }
        assertTrue(columns(false).max() > 0.95f)
    }
}

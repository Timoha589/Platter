@file:OptIn(ExperimentalTestApi::class)

package com.platter.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.platter.desktop.ui.LocalPlaybackClock
import com.platter.desktop.ui.LocalPlaybackVisible
import com.platter.desktop.ui.PlaybackClock
import com.platter.desktop.ui.WaveCanvas
import com.platter.desktop.ui.WaveMode
import com.platter.desktop.ui.rememberPlaybackSweep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaybackMotionTest {
    @Test
    fun `wave sleeps outside the viewport and restarts when uncovered`() = runDesktopComposeUiTest(320, 160) {
        mainClock.autoAdvance = false
        val visible = mutableStateOf(true)
        var reads = 0
        val clock = PlaybackClock { reads++; mainClock.currentTime * 1_000_000L }
        lateinit var scroll: androidx.compose.foundation.ScrollState
        setContent {
            scroll = rememberScrollState()
            CompositionLocalProvider(LocalPlaybackVisible provides visible.value, LocalPlaybackClock provides clock) {
                Column(Modifier.verticalScroll(scroll)) {
                    WaveCanvas(WaveMode.Idle, null, null, Modifier.size(320.dp, 160.dp))
                    Spacer(Modifier.height(320.dp))
                }
            }
        }
        fun ticks(): Int {
            mainClock.advanceTimeBy(96)
            waitForIdle()
            val before = reads
            mainClock.advanceTimeBy(500)
            waitForIdle()
            return reads - before
        }
        assertTrue(ticks() > 0)
        runOnIdle { scroll.dispatchRawDelta(240f) }
        assertEquals(0, ticks())
        runOnIdle { scroll.dispatchRawDelta(-240f) }
        assertTrue(ticks() > 0)
        runOnIdle { visible.value = false }
        assertEquals(0, ticks())
        runOnIdle { visible.value = true }
        assertTrue(ticks() > 0)
    }

    @Test
    fun `glint sleeps during its rest and while covered`() = runDesktopComposeUiTest(100, 40) {
        mainClock.autoAdvance = false
        val visible = mutableStateOf(true)
        var reads = 0
        val clock = PlaybackClock { reads++; mainClock.currentTime * 1_000_000L }
        setContent {
            CompositionLocalProvider(LocalPlaybackVisible provides visible.value, LocalPlaybackClock provides clock) {
                rememberPlaybackSweep(2_200, 1_200)
            }
        }
        mainClock.advanceTimeBy(2_400)
        val resting = reads
        assertTrue(resting > 0)
        mainClock.advanceTimeBy(800)
        assertEquals(resting, reads)
        mainClock.advanceTimeBy(600)
        assertTrue(reads > resting)
        runOnIdle { visible.value = false }
        mainClock.advanceTimeBy(80)
        val hidden = reads
        mainClock.advanceTimeBy(3_600)
        assertEquals(hidden, reads)
    }
}

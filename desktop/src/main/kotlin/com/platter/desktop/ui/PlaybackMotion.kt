package com.platter.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.delay

/** A covered page keeps its scroll position and loaded content, but its animations can sleep. */
internal val LocalPlaybackVisible = compositionLocalOf { true }

internal val LocalPlaybackClock = staticCompositionLocalOf { PlaybackClock() }

/**
 * Align concurrent effects to the same 60 Hz ticks, with slow effects on alternate ticks.
 * On Compose Desktop, requesting a frame and then changing draw state can present twice.
 * Sleep until the tick instead, then let the draw state change request the only frame.
 */
internal class PlaybackClock(val nanoTime: () -> Long = System::nanoTime) {
    suspend fun nextFrame(slow: Boolean = false): Long {
        val interval = if (slow) 2 * TICK_NS else TICK_NS
        val remaining = interval - Math.floorMod(nanoTime(), interval)
        delay((remaining + 999_999L) / 1_000_000L)
        return nanoTime()
    }

    private companion object {
        const val TICK_NS = 16_666_667L // 60 Hz
    }
}

/** Repeated light passing over a marker or label. The quiet part needs no frames. */
@Composable
internal fun rememberPlaybackSweep(durationMs: Long, restMs: Long = 0L): State<Float> {
    val clock = LocalPlaybackClock.current
    val visible = LocalPlaybackVisible.current
    val sweep = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(clock, visible, durationMs, restMs) {
        if (!visible) return@LaunchedEffect
        val start = clock.nanoTime()
        val cycle = durationMs + restMs
        while (true) {
            val now = clock.nextFrame(slow = true)
            val elapsed = (now - start) / 1_000_000L % cycle
            if (elapsed < durationMs) {
                sweep.floatValue = elapsed.toFloat() / durationMs
            } else {
                sweep.floatValue = 1f
                delay(cycle - elapsed)
            }
        }
    }
    return sweep
}

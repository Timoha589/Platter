package com.platter.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.platter.desktop.player.FadeTransition
import com.platter.desktop.player.PlayQueue
import com.platter.desktop.player.PlayerController
import com.platter.desktop.player.PlayerState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Observe just what the caller draws. A time update shouldn't invalidate a list of tracks. */
@Composable
internal fun <T> PlayerController.observePlayback(select: (PlayerState) -> T): State<T> {
    val changes = remember(this, select) { state.map { select(it) }.distinctUntilChanged() }
    return changes.collectAsState(select(state.value))
}

@Composable
internal fun PlayerController.currentTrackId() = observePlayback { it.current?.id }

internal data class PlaybackControls(
    val queue: PlayQueue,
    val isPlaying: Boolean,
    val volume: Int,
    val fadeTransition: FadeTransition?,
)

@Composable
internal fun PlayerController.controls() = observePlayback {
    PlaybackControls(it.queue, it.isPlaying, it.volume, it.fadeTransition)
}

/** Only the visible timeline needs the playback position. Resume at the latest sample. */
@Composable
internal fun PlayerController.timeline(): PlayerState =
    if (LocalPlaybackVisible.current) state.collectAsState().value else remember(this) { state.value }

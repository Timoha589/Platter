package com.cappielloantonio.tempo.service

import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

// Clearing the queue can leave ExoPlayer's loading flag set until its next update.
// ForwardingSimpleBasePlayer validates this pair inside super.getState(), before we can edit it.
@UnstableApi
private class SessionDeck(player: Player) : ForwardingPlayer(player) {
    override fun isLoading(): Boolean =
        when (playbackState) {
            Player.STATE_BUFFERING, Player.STATE_READY -> super.isLoading()
            else -> false
        }
}

/** Keeps the audible track in the media session while the main deck pre-rolls the next one muted. */
@UnstableApi
internal class AutoMixSessionPlayer(player: Player) : ForwardingSimpleBasePlayer(SessionDeck(player)) {
    private data class Outgoing(val index: Int, val uid: Any, val deck: Player, val shiftMs: () -> Long)

    private var outgoing: Outgoing? = null
    private var startingOverlap = false
    private val deckListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) {
                invalidateState()
            }
        }
    }

    fun holdOutgoing(index: Int, deck: Player, shiftMs: () -> Long) {
        if (outgoing != null) return
        val window = player.currentTimeline.getWindow(index, Timeline.Window())
        val sessionDeck = SessionDeck(deck)
        outgoing = Outgoing(index, window.uid, sessionDeck, shiftMs)
        sessionDeck.addListener(deckListener)
        invalidateState()
    }

    fun releaseOutgoing(overlapStarted: Boolean = false) {
        val track = outgoing ?: return
        outgoing = null
        track.deck.removeListener(deckListener)
        startingOverlap = overlapStarted
        try {
            invalidateState()
        } finally {
            startingOverlap = false
        }
    }

    override fun getState(): State {
        val state = super.getState()
        val track = outgoing ?: return if (startingOverlap) {
            state.buildUpon().setPositionDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, player.currentPosition).build()
        } else state
        val timeline = state.timeline
        if (track.index >= timeline.windowCount || state.playerError != null) return state
        val window = timeline.getWindow(track.index, Timeline.Window())
        if (window.uid != track.uid) return state

        val deck = track.deck
        val repeat = if (state.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else state.repeatMode
        val previous = timeline.getPreviousWindowIndex(track.index, repeat, state.shuffleModeEnabled) != C.INDEX_UNSET
        val next = timeline.getNextWindowIndex(track.index, repeat, state.shuffleModeEnabled) != C.INDEX_UNSET
        val commands = state.availableCommands.buildUpon()
            .removeAll(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, previous || window.isSeekable)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, previous)
            .addIf(Player.COMMAND_SEEK_TO_NEXT, next)
            .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, next)
            .build()

        return state.buildUpon()
            .setAvailableCommands(commands)
            .setPlaylist(timeline, deck.currentTracks, deck.mediaMetadata)
            .setCurrentMediaItemIndex(track.index)
            .setPlaybackState(deck.playbackState)
            .setIsLoading(deck.isLoading)
            .setPlaybackParameters(deck.playbackParameters)
            .setContentPositionMs { (deck.currentPosition + track.shiftMs()).coerceAtLeast(0) }
            .setContentBufferedPositionMs { (deck.bufferedPosition + track.shiftMs()).coerceAtLeast(0) }
            .setTotalBufferedDurationMs { deck.totalBufferedDuration }
            .clearPositionDiscontinuity()
            .build()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val track = outgoing ?: return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        if (mediaItemIndex == C.INDEX_UNSET) return Futures.immediateVoidFuture()

        // The base player resolves relative seeks and skips against the session's visible track.
        // An indexed seek goes straight to that target, even if the main deck is already pre-rolling it.
        player.seekTo(mediaItemIndex, positionMs)
        if (positionMs == C.TIME_UNSET && mediaItemIndex != track.index) player.play()
        return Futures.immediateVoidFuture()
    }
}

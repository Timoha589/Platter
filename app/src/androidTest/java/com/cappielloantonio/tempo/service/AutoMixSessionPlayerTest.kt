package com.cappielloantonio.tempo.service

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.FutureTask

@UnstableApi
class AutoMixSessionPlayerTest {
    // Keep loading true across a real timeline change, without depending on network timing.
    private class LoadingPlayer(player: Player) : ForwardingPlayer(player) {
        override fun isLoading() = true
        override fun getPlaybackState() = if (mediaItemCount == 0) Player.STATE_ENDED else Player.STATE_READY
    }

    @Test
    fun clearingQueueWhileLoadingPublishesEndedState() = withPlayer { player ->
        val session = AutoMixSessionPlayer(LoadingPlayer(player))
        assertTrue(session.isLoading)
        session.holdOutgoing(0, player) { 0L }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                session.releaseOutgoing()
            }
        })
        session.clearMediaItems()
        assertEquals(Player.STATE_ENDED, session.playbackState)
        assertFalse(session.isLoading)
    }

    @Test
    fun outgoingDeckCannotPublishLoadingWhileIdle() = withPlayer { player ->
        val session = AutoMixSessionPlayer(player)
        val idleDeck = object : ForwardingPlayer(player) {
            override fun isLoading() = true
        }
        session.holdOutgoing(0, idleDeck) { 0L }
        assertEquals(Player.STATE_IDLE, session.playbackState)
        assertFalse(session.isLoading)
        session.releaseOutgoing()
    }

    private fun withPlayer(test: (Player) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val task = FutureTask {
            val player = ExoPlayer.Builder(instrumentation.targetContext).build()
            Closeable { player.release() }.use {
                player.setMediaItem(MediaItem.fromUri("file:///test.mp3"))
                test(player)
            }
        }
        instrumentation.runOnMainSync(task)
        task.get()
    }
}

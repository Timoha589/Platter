package com.cappielloantonio.tempo.service

import com.cappielloantonio.tempo.service.AutoMixTimeline.Direction
import com.cappielloantonio.tempo.service.AutoMixTimeline.Mode
import com.cappielloantonio.tempo.service.AutoMixTimeline.Segment
import com.cappielloantonio.tempo.service.AutoMixTimeline.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoMixTimelineTest {
    @Test
    fun prerollKeepsTheOutgoingTrackSegmentsUntilTheOverlapStarts() {
        val previous = Segment(1, "repeat", 0, 1_500, Mode.FALLBACK_CROSSFADE, Direction.INCOMING)
        val outgoing = Segment(1, "repeat", 80_000, 92_000, Mode.BEAT_MIX, Direction.OUTGOING)
        val preroll = State(outgoing, previous)

        assertEquals(listOf(previous, outgoing), preroll.segmentsFor(1, "repeat"))
        assertEquals(emptyList<Segment>(), preroll.segmentsFor(2, "repeat"))

        val actual = Segment.incoming(2, "repeat", 2_090, 12_000, 0.95, 100_000, Mode.BEAT_MIX)!!
        val overlap = State(outgoing, actual)
        assertEquals(listOf(actual), overlap.segmentsFor(2, "repeat"))
        assertEquals(emptyList<Segment>(), overlap.segmentsFor(2, "another-track"))
    }

    @Test
    fun fallbackKeepsTheHeardPortion() {
        val fallback = Segment.incoming(2, "next", 1_000, 7_000, 1.0, 6_500, Mode.FALLBACK_CROSSFADE)!!
        assertEquals(6_500L, fallback.endMs)
        assertEquals(4_200L, fallback.heardThrough(4_200)?.endMs)
        assertEquals(fallback, fallback.heardThrough(7_000))
        assertNull(fallback.heardThrough(1_000))
        assertNull(Segment.incoming(2, "next", 6_500, 7_000, 1.0, 6_500, Mode.FALLBACK_CROSSFADE))
    }
}

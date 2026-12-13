package com.cappielloantonio.tempo.service

import com.cappielloantonio.tempo.subsonic.models.StructuredLyrics
import com.google.gson.Gson
import com.platter.automix.AutoMixPlanner
import com.platter.automix.AutoMixPlanner.CueStatus
import com.platter.automix.FadeWindow
import com.platter.automix.TrackAudioLevels
import com.platter.automix.TrackSection
import com.platter.automix.TrackStructure
import com.platter.search.RecordingMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoMixTransitionTest {
    private val durationMs = 48_000L
    private val standard = FadeWindow(42_000, 6_000)
    private val from = structure(500, TrackSection(32_000, 48_000, "outro"))
    private val to = structure(510, TrackSection(0, 10_200, "intro"), TrackSection(10_200, 48_000, "verse"))

    @Test
    fun `an aligned phrase ends at the vocal and a delayed start advances the cue by the tempo ratio`() {
        val mix = checkNotNull(plan(from, to))
        val beats = checkNotNull(mix.beats)
        assertEquals(40_000L, mix.window.startMs)
        assertEquals(48_000L, mix.endMs)
        assertEquals(2_040L, beats.cueAt(mix.window.startMs))
        assertEquals(2_550L, beats.cueAt(mix.window.startMs + 500))
        assertEquals(10_200L, beats.cueAt(mix.endMs))
        val preroll = AutoMixPlanner.prerollCue(beats, 0)
        assertEquals(840L, preroll)
        assertEquals(preroll, beats.cueAt(beats.launchMs(preroll)))
        assertEquals(0L, AutoMixPlanner.prerollCue(beats.copy(incomingStartMs = 300), 0))
        assertEquals(1_530L, AutoMixPlanner.prerollCue(beats, mix.window.startMs - 1_500))
    }

    @Test
    fun `timed words survive a misleading quiet edge and a cue aimed at the first verse`() {
        val layer = Gson().fromJson("""
            {"kind":"main","synced":true,"offset":100,"line":[{"start":100,"value":"first"}],
             "cueLine":[{"index":0,"cue":[{"start":100,"end":600}]}]}
        """.trimIndent(), StructuredLyrics::class.java)
        val words = checkNotNull(layer.vocalTiming(durationMs))
        assertEquals(0L, words.words.single().start)
        val incoming = to.copy(vocalTiming = words, audioLevels = TrackAudioLevels(firstSoundMs = 2_000))
        val result = checkNotNull(plan(from, incoming))
        assertEquals(0L, result.window.cueMs)
        assertTrue("vocals=" in result.detail)
        layer.kind = "translation"
        assertNull(layer.vocalTiming(durationMs))
    }

    @Test
    fun `measured silence can guide a fade without a beat grid`() {
        val outgoing = TrackStructure(durationMs, audioLevels = TrackAudioLevels(lastSoundMs = 46_000))
        val incoming = TrackStructure(durationMs, audioLevels = TrackAudioLevels(firstSoundMs = 1_000))
        val mix = checkNotNull(plan(outgoing, incoming))
        assertNull(mix.beats)
        assertEquals(44_500L, mix.window.startMs)
        assertEquals(46_000L, mix.endMs)
        assertEquals(1_000L, mix.window.cueMs)
        assertTrue("skip=0ms trimmedSilence=3000ms" in mix.detail)
    }

    @Test
    fun `Android uses the shared half time pulse and the exact ranked cue`() {
        val fast = structure(250, TrackSection(0, 16_000, "intro"))
        val outgoing = from.copy(beatOffsetsMs = from.beatsMs!!.map { 0L })
        val incoming = fast.copy(beatOffsetsMs = fast.beatsMs!!.mapIndexed { i, _ -> if (i % 2 == 0) 24L else null })
        val selected = checkNotNull(plan(outgoing, incoming))
        val beats = checkNotNull(selected.beats)
        assertEquals(1.0, beats.tempoRatio, 0.00001)
        assertEquals(24L, selected.window.cueMs)
        assertEquals(beats.launchMs(), selected.window.startMs)
        assertEquals(beats.outgoingBeatMs, selected.endMs)
        assertTrue("pulse 1:2" in selected.detail)
        assertTrue("second:" in selected.detail)
    }

    @Test
    fun `a quiet intro can extend incompatible rhythms to the same ten second maximum as desktop`() {
        val incoming = structure(350, TrackSection(0, durationMs, "intro")).copy(
            audioLevels = TrackAudioLevels(0, 100, List(100) { -55.0 } + List(380) { -16.0 }),
        )
        val mix = checkNotNull(plan(from, incoming))
        assertNull(mix.beats)
        assertEquals(10_000L, mix.window.fadeMs)
        assertEquals(durationMs, mix.endMs)
    }

    @Test
    fun `a vocal clash keeps the narrow handoff even at the default fallback cue`() {
        val chorus = structure(500, TrackSection(32_000, durationMs, "chorus"))
        val verse = structure(500, TrackSection(0, durationMs, "verse"))
        val mix = checkNotNull(plan(chorus, verse))
        assertNull(mix.beats)
        assertTrue(mix.window.vocalOverlap)
        assertEquals(0L, mix.window.cueMs)
        assertEquals(durationMs, mix.endMs)
    }

    @Test
    fun `missing late or mismatched analysis leaves the normal fade available`() {
        assertNull(plan(null, null))
        assertNull(plan(from, to, positionMs = 46_500))
        assertNull(plan(from.copy(durationMs = 40_000), to.copy(durationMs = 40_000)))
    }

    @Test
    fun `Android can use the same bundled grid as desktop when server analysis is missing`() {
        val duration = 244_689L
        val outgoing = track("El Alem Allah", "Amr Diab", 245)
        val incoming = track("Hemisphere", "FUCK ART, LET'S DANCE!", 247)
        val base = checkNotNull(AutoMixPlanner.standardFade(duration, 247_000L))
        val analysed = checkNotNull(AutoMixTransition.plan(outgoing, incoming, duration, base, null, null, 0))
        val beats = checkNotNull(analysed.beats)
        assertEquals(238_771L, beats.outgoingBeatMs)
        assertEquals(975L, beats.incomingBeatMs)
        assertEquals(minOf(duration, analysed.window.startMs + base.fadeMs), analysed.endMs)
        val later = checkNotNull(AutoMixTransition.plan(outgoing, incoming, duration, base, null, null, 238_000))
        assertTrue(later.window.startMs >= 238_000 + AutoMixPlanner.PLAN_LEAD_MS)
        assertEquals(975L, checkNotNull(later.beats).incomingBeatMs)
        assertNull(AutoMixTransition.plan(outgoing, incoming, duration, base, null, null, 239_000))
    }

    @Test
    fun `an expired phrase falls back to the same base fade limit as desktop`() {
        assertEquals(FadeWindow(2_000L, 1_000L), AutoMixPlanner.standardFade(3_000L, 3_000L))
        assertNull(AutoMixPlanner.standardFade(2_999L, 3_000L))
        assertNotNull(AutoMixTransition.fallback(from, to, durationMs, durationMs, standard, 45_000))
        assertNull(AutoMixTransition.fallback(from, to, durationMs, durationMs, standard, 47_001))
    }

    @Test
    fun `both players reject the same recording and seek mismatches`() {
        assertEquals(CueStatus.UNKNOWN_DURATION, AutoMixPlanner.cueStatus(48_000, -1, true, true))
        assertEquals(CueStatus.NOT_SEEKABLE, AutoMixPlanner.cueStatus(48_000, 48_000, false, true))
        assertEquals(CueStatus.READY, AutoMixPlanner.cueStatus(48_000, 48_000, false, false))
        assertEquals(CueStatus.READY, AutoMixPlanner.cueStatus(48_000, 49_500, true, true))
        assertEquals(CueStatus.DIFFERENT_RECORDING, AutoMixPlanner.cueStatus(48_000, 49_501, true, true))
        assertTrue(AutoMixPlanner.matchesCue(1_085, 1_000))
        assertFalse(AutoMixPlanner.matchesCue(1_086, 1_000))
    }

    private fun plan(from: TrackStructure?, to: TrackStructure?, positionMs: Long = 0) =
        AutoMixTransition.plan(track("Old", "Artist", 48), track("New", "Artist", 48), durationMs, standard, from, to, positionMs)

    private fun track(title: String, artist: String, seconds: Int) =
        RecordingMetadata(title, artist, null, seconds, null, null)

    private fun structure(step: Long, vararg sections: TrackSection) = TrackStructure(
        durationMs,
        beatsMs = (0L..durationMs step step).toList(),
        downbeatsMs = (0L..durationMs step step * 4).toList(),
        sections = sections.toList(),
    )
}

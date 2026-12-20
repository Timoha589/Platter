package com.platter.desktop

import com.platter.automix.AudioMuseFeatures
import com.platter.automix.EnergyStyle
import com.platter.automix.FadeEnvelope
import com.platter.automix.Harmony
import com.platter.automix.TrackAudioLevels
import com.platter.automix.harmony
import com.platter.automix.Pulse
import com.platter.automix.StructureMix
import com.platter.automix.TrackBarLevels
import com.platter.automix.TrackBassEntries
import com.platter.automix.TrackSection
import com.platter.automix.TrackStructure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoMixPlanningTest {
    private val duration = 96_000L

    private fun grid(period: Long, outgoing: Boolean, span: Long = 12_000L): TrackStructure {
        val section = if (outgoing) TrackSection(duration - span, duration, "outro") else TrackSection(0, span, "intro")
        return TrackStructure(duration, (0L..duration step period).toList(),
            (0L..duration step period * 4).toList(), listOf(section))
    }

    private fun choose(a: TrackStructure, b: TrackStructure) = StructureMix.plan(a, b, duration, duration, 0)

    @Test
    fun `energy follows the actual passage and leaves ordinary fades alone`() {
        fun track(energy: Double) = TrackStructure(duration, audioMuse = AudioMuseFeatures(energy = energy))
        fun fade(a: TrackStructure, b: TrackStructure, auto: Boolean = true) =
            FadeEnvelope(8_000, auto, null, 88_000, false, a, b)
        val quiet = track(0.2)
        val loud = track(0.85)
        assertEquals(EnergyStyle.Calm, fade(quiet, quiet).energy)
        assertEquals(EnergyStyle.Driving, fade(loud, loud).energy)
        assertEquals(EnergyStyle.Rising, fade(quiet, loud).energy)
        assertEquals(EnergyStyle.Falling, fade(loud, quiet).energy)
        assertEquals(EnergyStyle.Neutral, fade(loud, quiet, false).energy)
        val softIntro = loud.copy(audioLevels = TrackAudioLevels(300, 500, List(192) { if (it < 16) -29.0 else -12.0 }))
        assertEquals(EnergyStyle.Falling, fade(loud, softIntro).energy)
        assertTrue(fade(quiet, loud).levels(0.5f, 4000.0).incoming < fade(loud, quiet).levels(0.5f, 4000.0).incoming)
    }

    @Test
    fun `Drop Mix requires both a bass marker and an audible rise and lands on the exit`() {
        val a = grid(500, true, 16_000)
        val b = grid(500, false, 24_000).copy(
            bassEntries = TrackBassEntries(2, listOf(16_000)),
            barLevels = TrackBarLevels(1, List(48) { if (it < 8) -25 else 0 }, List(48) { 0 }),
            audioLevels = TrackAudioLevels(300, 500, List(192) { if (it < 32) -21.0 else -12.0 }),
        )
        val plan = assertNotNull(choose(a, b).mix)
        assertTrue(plan.dropMix)
        assertEquals(16_000L, plan.incomingBeatMs)
        assertEquals(duration, plan.bassHandoffMs)
        val fade = FadeEnvelope(16_000, true, plan, 80_000, false, a, b)
        assertTrue(fade.dropMix)
        assertEquals(1f, fade.levels(1f, 16_000.0).incoming)
        assertFalse(assertNotNull(choose(a, b.copy(bassEntries = TrackBassEntries(2, emptyList()))).mix).dropMix)
        assertFalse(assertNotNull(choose(a, b.copy(audioLevels = null)).mix).dropMix)
        assertFalse(assertNotNull(choose(a, b.copy(barLevels = TrackBarLevels(1, emptyList(), emptyList()))).mix).dropMix)
    }

    @Test
    fun `mid cuts follow both decks and are stronger under a dense chorus`() {
        val levels = TrackBarLevels(1, List(48) { 0 }, List(48) { 0 })
        val a = grid(500, true).copy(barLevels = levels)
        val b = grid(500, false).copy(barLevels = levels)
        fun cut(incoming: TrackStructure) = FadeEnvelope(12_000, true, null, 84_000, false, a, incoming)
            .levels(0.5f, 6_000.0).midCutDb
        assertEquals(0f, cut(b.copy(barLevels = null)))
        assertEquals(0f, cut(b.copy(barLevels = levels.copy(midDb = List(48) { -30 }))))
        val chorus = b.copy(sections = listOf(TrackSection(0, 12_000, "chorus")))
        assertTrue(cut(b) > 0 && cut(chorus) > cut(b) && cut(chorus) <= 4.5f)
    }

    @Test
    fun `Camelot wraps at twelve and respects the mode and enharmonic keys`() {
        fun key(note: String, scale: String = "major") = AudioMuseFeatures(key = note, scale = scale)
        assertEquals(Harmony.Same, harmony(key("Db"), key("C♯")))
        assertEquals(Harmony.Relative, harmony(key("C"), key("A", "minor")))
        assertEquals(Harmony.Neighbor, harmony(key("E"), key("B")))
        assertEquals(Harmony.Clash, harmony(key("C"), key("Gb")))
        assertEquals(Harmony.Unknown, harmony(key("C"), key("?")))
        val a = grid(500, true, 32_000).copy(audioMuse = key("C"))
        fun overlap(note: String) = choose(a, grid(500, false, 32_000).copy(audioMuse = key(note))).mix?.overlapMs
        assertEquals(16_000L, overlap("C"))
        assertEquals(8_000L, overlap("Gb"))
    }

    @Test
    fun `Quick Mix needs a complete four beat bar and yields to a longer phrase`() {
        val a = grid(500, true, 2_000)
        val b = grid(500, false, 2_000)
        val plan = assertNotNull(choose(a, b).mix)
        assertEquals(1, plan.bars)
        assertEquals(94_000L, plan.launchMs())
        assertEquals(2_000L, plan.overlapMs)
        assertNull(choose(a, b.copy(beatsMs = b.beatsMs!! - 500L)).mix)
        assertNull(StructureMix.plan(a, b, duration, duration, 94_001).mix)
        assertEquals(2, choose(grid(500, true, 4_000), grid(500, false, 4_000)).mix?.bars)
    }

    @Test
    fun `loudness compensation is bounded and returns to unity at both ends`() {
        val solo = -16.0
        fun levels(db: Double) = TrackAudioLevels(0, 500, List(21) { if (it in 6..14) db else solo })
        fun fade(db: Double, auto: Boolean = true, to: TrackAudioLevels? = levels(db)) =
            FadeEnvelope(4_000, auto, null, 3_000, false, TrackStructure(audioLevels = levels(db)), TrackStructure(audioLevels = to), 3_000)
        fun gain(fade: FadeEnvelope) = fade.levels(0.5f, 2_000.0).incoming
        val flat = gain(fade(solo))
        assertTrue(gain(fade(-24.0)) / flat in 1.1f..1.259f)
        assertTrue(gain(fade(-8.0)) / flat in 0.794f..0.9f)
        assertEquals(flat, gain(fade(-8.0, auto = false)))
        assertEquals(flat, gain(fade(-8.0, to = null)))
        assertEquals(flat, gain(fade(-8.0, to = levels(Double.NaN))))
        val quiet = fade(-24.0)
        assertEquals(1f, quiet.levels(0f, 0.0).outgoing)
        assertEquals(1f, quiet.levels(1f, 4_000.0).incoming)
        for (i in 0..100) {
            val frame = quiet.levels(i / 100f, i * 40.0)
            assertTrue(frame.incoming in 0f..1f && frame.outgoing in 0f..1f)
        }
    }

    @Test
    fun `80 and 160 BPM work in both directions without measured attacks`() {
        for ((a, b) in listOf(750L to 375L, 375L to 750L)) {
            val result = choose(grid(a, true), grid(b, false))
            val plan = assertNotNull(result.mix, result.detail)
            assertEquals(if (a > b) Pulse.DoubleIn else Pulse.DoubleOut, result.pulse)
            assertEquals(1.0, plan.tempoRatio)
            assertEquals(750.0, plan.outgoingBeatPeriodMs)
            assertEquals(84_000L, plan.launchMs())
            assertEquals(12_000L, plan.cueAt(duration))
            assertEquals(0L, plan.phaseAdvanceMs)
        }
    }

    @Test
    fun `phase correction uses only matching beats while broken bars and unstable attacks are rejected`() {
        val a = grid(750, true).copy(beatOffsetsMs = List(129) { 0L })
        val fast = grid(390, false, 12_480)
        val b = fast.copy(beatOffsetsMs = List(247) { if (it % 2 == 0) 26L else -55L })
        val plan = assertNotNull(choose(a, b).mix)
        assertEquals(1.04, plan.tempoRatio, 0.00001)
        assertEquals(26L, plan.phaseAdvanceMs)
        val broken = b.downbeatsMs!!.mapIndexed { i, t -> if (i % 2 == 1) t + 390 else t }
        assertNull(choose(a, b.copy(downbeatsMs = broken)).mix)
        assertNull(choose(a, b.copy(beatOffsetsMs = List(247) { if (it % 4 == 0) -40L else 60L })).mix)
    }

    @Test
    fun `folding maps a marked bass entry to the shared downbeat and respects vocal sections`() {
        val a = grid(750, true)
        val b = grid(375, false).copy(bassEntries = TrackBassEntries(2, listOf(9_000)))
        assertEquals(93_000L, assertNotNull(choose(a, b).mix).bassHandoffMs)
        val singing = listOf(TrackSection(0, duration, "chorus"))
        assertNull(choose(a.copy(sections = singing), b.copy(sections = singing)).mix)
    }

    @Test
    fun `bar levels shift only the bass when no marker is available`() {
        val active = List(48) { 0 }
        val flat = TrackBarLevels(1, active, active)
        val a = grid(500, true, 16_000).copy(barLevels = flat)
        val b = grid(500, false, 16_000).copy(barLevels = flat)
        val original = assertNotNull(choose(a, b).mix)
        assertNull(original.bassHandoffMs)
        for (bar in listOf(2, 5, 6)) {
            val out = a.copy(barLevels = flat.copy(lowDb = List(48) { if (it < 40 + bar) 0 else -50 }))
            val incoming = b.copy(barLevels = flat.copy(lowDb = List(48) { if (it < bar) -50 else 0 }))
            val plan = assertNotNull(choose(out, incoming).mix)
            assertTrue(plan.inferredBass)
            assertEquals(80_000L + bar * 2_000, plan.bassHandoffMs)
            assertEquals(original, plan.copy(bassHandoffMs = null, inferredBass = false))
            val envelope = FadeEnvelope(16_000, true, plan, 80_000, false)
            val baseline = FadeEnvelope(16_000, true, original, 80_000, false)
            assertEquals(2_000.0, envelope.bassWidthMs)
            for (elapsed in 0L..16_000 step 250) {
                fun levels(e: FadeEnvelope) = e.levels(e.progressAt(elapsed), elapsed.toDouble()).copy(bass = null)
                assertEquals(levels(baseline), levels(envelope))
            }
            val marked = assertNotNull(choose(out, incoming.copy(bassEntries = TrackBassEntries(2, listOf(8_000)))).mix)
            assertFalse(marked.inferredBass)
            assertEquals(88_000L, marked.bassHandoffMs)
            assertNull(assertNotNull(choose(out.copy(barLevels = null), incoming).mix).bassHandoffMs)
        }
    }
}

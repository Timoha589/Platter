package com.platter.desktop

import com.google.gson.Gson
import com.platter.automix.AutoMixPlanner
import com.platter.automix.BeatMixPlan
import com.platter.automix.FadeEnvelope
import com.platter.automix.FadeWindow
import com.platter.automix.LocalBeatGrid
import com.platter.automix.MixTempo
import com.platter.automix.StructureMix
import com.platter.automix.TrackAudioLevels
import com.platter.automix.TrackBarLevels
import com.platter.automix.TrackBassEntries
import com.platter.automix.TrackSection
import com.platter.automix.TrackStructure
import com.platter.automix.TransitionEnergy
import com.platter.automix.decayFade
import com.platter.automix.VocalTiming
import com.platter.automix.alignPulse
import com.platter.automix.Pulse
import com.platter.automix.tempoChangeCost
import com.platter.search.RecordingMetadata
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoMixPlanningTest {
    private val duration = 96_000L
    private fun grid(beat: Long, outgoing: Boolean, offset: (Int) -> Long? = { 0L }): TrackStructure {
        val beats = (0L..duration step beat).toList()
        val part = if (outgoing) TrackSection(72_000, duration, "outro") else TrackSection(0, 24_000, "intro")
        return TrackStructure(duration, beats, beats.filterIndexed { i, _ -> i % 4 == 0 }, listOf(part),
            beatOffsetsMs = beats.indices.map(offset))
    }

    private fun choose(from: TrackStructure, to: TrackStructure): StructureMix.Selection {
        fun song(name: String, ms: Long) = RecordingMetadata(name, "Artist", null, (ms / 1000).toInt(), null, null)
        return AutoMixPlanner.beatMix(song("out", from.durationMs), song("in", to.durationMs), from.durationMs,
            checkNotNull(AutoMixPlanner.standardFade(from.durationMs, to.durationMs)), from, to, 1_000)
    }

    @Test
    fun `a reverb tail gives way to an immediate vocal without cutting a final hit or word`() {
        val levels = TrackAudioLevels(0, 500, List(188) { -10.0 } + listOf(-32.0, -40.0, -48.0, -55.0, -62.0))
        val from = grid(500, true).copy(audioLevels = levels, sections = listOf(TrackSection(80_000, duration, "chorus")))
        val to = grid(500, false).copy(audioLevels = TrackAudioLevels(0, 500, List(20) { -10.0 }),
            sections = listOf(TrackSection(0, 20_000, "verse")))
        val window = assertNotNull(choose(from, to).window)
        assertTrue(window.vocalOverlap)
        assertEquals(93_500, window.startMs)
        assertEquals(500, window.releaseMs)
        val envelope = FadeEnvelope(window.fadeMs, true, null, window.startMs, false, true, window.releaseMs)
        assertEquals(0f, envelope.levels(0f, 0.0).incoming)
        assertEquals(1f, envelope.levels(envelope.progressAt(500), 500.0).incoming)
        val fallback = FadeWindow(94_500, 1_500, vocalOverlap = true)
        assertNull(decayFade(fallback, from, to, 94_000, 10_000))
        val finalHit = levels.copy(momentaryLufs = levels.momentaryLufs!!.dropLast(2) + listOf(-8.0, -44.0))
        assertNull(decayFade(fallback, from.copy(audioLevels = finalHit), to, 0, 10_000))
        val words = assertNotNull(VocalTiming.from(duration, "main", true, 0,
            listOf(95_000), listOf(VocalTiming.Cue(0, 95_000, 95_500))))
        assertNull(decayFade(fallback, from.copy(vocalTiming = words), to, 0, 10_000))
        assertNull(decayFade(fallback, from, to.copy(audioLevels = null), 0, 10_000))
    }

    @Test
    fun `measured bass stays under a thin intro and a strong vocal exits later without gain overshoot`() {
        val levels = TrackAudioLevels(0, 500, List(193) { -8.0 })
        val full = TrackBarLevels(1, List(48) { 0 }, List(48) { 0 })
        val from = grid(500, true).copy(audioLevels = levels, barLevels = full)
        val to = grid(500, false).copy(audioLevels = levels, barLevels = full.copy(lowDb = List(48) { -24 }))
        val window = FadeWindow(88_000, 8_000)
        val plan = BeatMixPlan(duration, 8_000, 0, duration, 1.0, exitSection = "chorus",
            overlapMs = 8_000, bars = 4, outgoingBeatPeriodMs = 500.0)
        fun predict(track: TrackStructure, mix: BeatMixPlan = plan) = TransitionEnergy.predict(from, track, mix, window)
        assertNull(predict(to.copy(barLevels = full.copy(lowDb = emptyList()))))
        assertNull(predict(to.copy(audioLevels = null)))
        val marked = assertNotNull(predict(to, plan.copy(bassHandoffMs = 92_000)))
        assertTrue(!marked.lateVocal && marked.points.all { it.keepIn == 0f && it.keepOut == 0f })
        val energy = assertNotNull(predict(to))
        assertTrue(energy.lateVocal)
        assertEquals(1f, energy.at(0.5f).keepOut)
        val envelope = FadeEnvelope(8_000, true, plan.copy(energy = energy), 88_000, false)
        assertTrue(envelope.lateVocalExit)
        assertTrue(!FadeEnvelope(8_000, true, plan.copy(energy = energy), 88_000, true).lateVocalExit)
        assertTrue(!FadeEnvelope(6_000, true, plan.copy(energy = energy), 90_000, false).lateVocalExit)
        assertNull(predict(to.copy(audioLevels = levels.copy(momentaryLufs = listOf(-8.0)))))
        assertTrue(envelope.levels(0.5f, 4_000.0).outgoing > 0.9f)
        for (i in 0..800) {
            val (a, b, low) = envelope.levels(i / 800f, i * 10.0)
            assertTrue(a in 0f..1f && b in 0f..1f)
            assertTrue(low != null && low.first in 0f..1f && low.second in 0f..1f)
        }
        assertEquals(1f, envelope.levels(0f, 0.0).outgoing)
        assertEquals(1f, envelope.levels(1f, 8_000.0).incoming)
    }

    @Test
    fun `different grid densities match actual attacks without doubling audio speed`() {
        for ((a, b) in listOf(300L to 624L, 600L to 312L)) {
            val result = choose(grid(a, true) { if (a == 300L && it % 2 == 1) null else 0L },
                grid(b, false) { if (b == 312L && it % 2 == 1) null else 26L })
            val plan = assertNotNull(result.mix, result.detail)
            assertEquals(1.04, plan.tempoRatio, 0.00001)
            assertEquals(600.0, plan.outgoingBeatPeriodMs)
            assertEquals(26L, plan.phaseAdvanceMs)
            assertTrue("p95 25 -> 0ms" in result.detail)
            assertTrue((if (a == 300L) "pulse 2:1" else "pulse 1:2") in result.detail)
            for (step in 0..10) {
                val incoming = MixTempo.incomingRate(plan.tempoRatio, step / 10f)
                assertTrue(incoming in 0.9f..1.1f)
                assertTrue(MixTempo.outgoingRate(plan.tempoRatio, incoming) in 0.9f..1.1f)
            }
        }
    }

    @Test
    fun `folding requires consistent measured hits and complete fast bars`() {
        val outgoing = grid(600, true)
        val fast = grid(300, false)
        val broken = fast.downbeatsMs!!.mapIndexed { i, t -> if (i % 2 == 1) t + 300 else t }
        for (incoming in listOf(fast.copy(beatOffsetsMs = null), grid(300, false) { if (it == 0) 0L else null },
            grid(300, false) { if (it % 4 == 0) -40L else 60L }, fast.copy(downbeatsMs = broken))) {
            val plan = choose(outgoing, incoming)
            assertNull(plan.mix, plan.detail)
            assertTrue("best: native" in plan.detail)
        }
    }

    @Test
    fun `a median attack shift that worsens p95 is discarded`() {
        val from = grid(500, true)
        val to = grid(500, false) { if (it == 4 || it == 8) -30L else 25L }
        val check = assertNotNull(alignPulse(from, to, 40, 0, 8, Pulse.Normal, 1.0))
        assertEquals(30.0, check.beforeMs)
        assertEquals(0L, check.advanceMs)
        assertEquals(check.beforeMs, check.afterMs)
        val early = grid(500, false) { -30L }
        assertEquals(0L, assertNotNull(alignPulse(from, early, 40, 0, 8, Pulse.Normal, 1.0)).advanceMs)
    }

    @Test
    fun `the synthetic probe retains its phrase and ignores weak attacks at the edges`() {
        val from = grid(500, true).copy(durationMs = 52_000, sections = listOf(TrackSection(36_000, 52_000, "outro")))
        val to = grid(480, false) { if (it == 4 || it == 5 || it == 35) 80L else 0L }.copy(
            durationMs = 50_000, sections = listOf(TrackSection(1_920, 17_280, "intro"), TrackSection(17_280, 50_000, "verse")),
            bassEntries = TrackBassEntries(1, listOf(11_520)))
        val result = choose(from, to)
        val plan = assertNotNull(result.mix, result.detail)
        assertEquals(36_000L, plan.launchMs())
        assertEquals(52_000L, plan.outgoingBeatMs)
        assertEquals(1_920L, plan.incomingStartMs)
        assertEquals(0.96, plan.tempoRatio)
        assertEquals(46_000L, plan.bassHandoffMs)
        assertTrue("29 paired attacks" in result.detail)
        assertTrue("p95 0 -> 0ms" in result.detail)
    }

    @Test
    fun `a fade at native speed can beat a valid but wasteful phrase`() {
        val outgoing = grid(500, true).copy(sections = listOf(TrackSection(72_000, 82_000, "outro")))
        val incoming = grid(500, false)
        assertNotNull(StructureMix.plan(outgoing, incoming, duration, duration, 0).mix)
        val chosen = choose(outgoing, incoming)
        assertNull(chosen.mix, chosen.detail)
        assertTrue("best: native" in chosen.detail && "second: 4 bars" in chosen.detail, chosen.detail)
        val window = assertNotNull(chosen.window)
        assertEquals(duration, window.startMs + window.fadeMs)
        assertTrue(window.cueMs in 0L..160L) // the native fade can align attacks near the crossover
    }

    @Test
    fun `two bars with clean attacks beat longer compatible phrases with drift`() {
        val outgoing = grid(500, true) { if (it * 500L >= 92_000) 0L else if (it % 2 == 0) -60L else 60L }
        val result = choose(outgoing, grid(500, false))
        val mix = assertNotNull(result.mix, result.detail)
        assertEquals(2, mix.bars, result.detail)
        assertEquals(92_000L, mix.launchMs())
        assertTrue("second:" in result.detail && "timing=" in result.detail)
    }

    private data class TrialGrid(val title: String, val artist: String, val durationMs: Long,
                                 val intro: List<Long>, val outro: List<Long>) {
        fun metadata() = RecordingMetadata(title, artist, null, (durationMs / 1000.0).roundToInt(), null, null)
    }

    @Test
    fun `every local tempo fit respects the rate limit and improves or preserves worst drift`() {
        val grids = checkNotNull(javaClass.getResourceAsStream("/automix-trial.json")).bufferedReader().use {
            Gson().fromJson(it, Array<TrialGrid>::class.java)
        }
        var evaluated = 0
        var improved = 0
        var eligible = 0
        for (from in grids) for (to in grids) {
            if (from === to) continue
            val fade = checkNotNull(AutoMixPlanner.standardFade(from.durationMs, to.durationMs))
            val candidates = LocalBeatGrid.candidates(from.metadata(), to.metadata(), from.durationMs, fade)
            if (candidates.isNotEmpty()) eligible++
            for ((plan, error) in candidates) {
                val out = from.outro.filter { it in plan.outgoingBeatMs until from.durationMs }
                val intro = to.intro.dropWhile { it < plan.incomingBeatMs }.take(out.size)
                val baseline = (intro.last() - intro.first()).toDouble() / (out.last() - out.first())
                fun worst(rate: Double) = out.indices.maxOf { i ->
                    abs((intro[i] - intro.first()) / rate - (out[i] - out.first()))
                }
                assertTrue(plan.tempoRatio in MixTempo.supportedTempoRatios)
                assertEquals(worst(plan.tempoRatio), error, 1e-6)
                assertTrue(error <= 65 && error <= worst(baseline) + 1e-6)
                if (error < worst(baseline) - 1e-6) improved++
                evaluated++
            }
        }
        assertTrue(improved > 0)
        println("${grids.size * (grids.size - 1)} ordered pairs, $eligible eligible, $improved of $evaluated local fits improved")
    }

    @Test
    fun `a short dip between eighths and an abrupt jump affect the cached level score`() {
        fun score(vararg changes: Double): Double {
            fun levels(start: Long) = TrackAudioLevels(start, 500, List(36) {
                -15.0 + (changes.getOrNull(it - 2) ?: 0.0)
            })
            return StructureMix.score(grid(500, true).copy(audioLevels = levels(79_500)),
                grid(500, false).copy(audioLevels = levels(-500)), duration, FadeWindow(80_000, 16_000), null).levels
        }
        assertEquals(0.0, score())
        assertTrue(score(-9.0) > 0)
        assertTrue(score(-4.0, 4.0) > score(-4.0, -4.0))
    }

    @Test
    fun `the tempo penalty increases above five percent and with faster ramps`() {
        fun cost(rate: Double) = tempoChangeCost(rate, 8_000)
        assertEquals(0.0, cost(1.0))
        assertTrue(cost(1.08) - cost(1.06) > cost(1.04) - cost(1.02))
        assertTrue(cost(0.92) - cost(0.94) > cost(0.96) - cost(0.98))
        assertTrue(tempoChangeCost(1.08, 2_000) > cost(1.08))
    }

    @Test
    fun `a measured drop after a chorus leaves the last line in front until the pickup`() {
        val active = List(48) { 0 }
        val full = TrackBarLevels(1, active, active)
        val from = grid(500, true).copy(sections = listOf(TrackSection(88_000, duration, "chorus")), barLevels = full)
        val to = grid(500, false).copy(sections = listOf(TrackSection(0, 8_000, "intro")),
            barLevels = full.copy(lowDb = List(48) { if (it < 4) -18 else 0 }),
            bassEntries = TrackBassEntries(2, listOf(8_000)))
        val decision = choose(from, to)
        val plan = assertNotNull(decision.mix, decision.detail)
        assertEquals(4, plan.bars)
        assertEquals(duration, plan.bassHandoffMs, decision.detail)
        val envelope = FadeEnvelope(8_000, true, plan, 88_000, false)
        fun at(ms: Long) = envelope.levels(envelope.progressAt(ms), ms.toDouble())
        assertTrue(at(6_000).incoming < 0.15f)
        assertTrue(at(6_000).outgoing > 0.98f)
        assertEquals(0f to 1f, at(7_500).bass)
        assertTrue(at(7_750).outgoing > 0.9f && at(7_750).incoming in 0.5f..0.6f)
        assertEquals(1f, at(8_000).incoming)
        assertEquals(0f, at(8_000).outgoing)

        fun words(start: Int) = assertNotNull(VocalTiming.from(duration, "main", true, 0,
            listOf(start), listOf(VocalTiming.Cue(0, start, start + 250))))
        fun noPickup(a: TrackStructure, b: TrackStructure) {
            val result = choose(a, b)
            assertTrue(result.mix?.bassHandoffMs != duration, result.detail)
        }
        noPickup(from.copy(barLevels = null), to)
        noPickup(from.copy(beatOffsetsMs = null), to)
        noPickup(from.copy(vocalTiming = words(95_700)), to)
        noPickup(from, to.copy(vocalTiming = words(500)))
        noPickup(from, to.copy(barLevels = full))
        noPickup(from, to.copy(barLevels = full.copy(lowDb = List(48) { -18 })))
    }

    @Test
    fun `the deck faders and EQ share a single bass power budget at the crossover`() {
        val local = BeatMixPlan(90_000, 0, 0, duration, 1.0, outgoingBeatPeriodMs = 500.0)
        val phrase = local.copy(overlapMs = 6_000, outgoingBeatMs = duration, incomingBeatMs = 6_000)
        for (plan in listOf(local, phrase, phrase.copy(inferredBass = true, bassHandoffMs = 92_000))) {
            val envelope = FadeEnvelope(6_000, true, plan, 90_000, false)
            if (plan === local) assertEquals(6_000.0, envelope.bassWidthMs)
            for (ms in 0L..6_000L step 10) {
                val levels = envelope.levels(envelope.progressAt(ms), ms.toDouble())
                val (incoming, outgoing) = assertNotNull(levels.bass)
                assertTrue(incoming in 0f..1f && outgoing in 0f..1f)
                val a = incoming * levels.incoming
                val b = outgoing * levels.outgoing
                val power = a * a + b * b
                assertTrue(power in 0.6f..1.001f, "power=$power at $ms")
                if (ms == (plan.bassHandoffMs ?: 93_000) - 90_000) assertEquals(1f, power, 0.001f)
            }
        }
    }

    @Test
    fun `bar levels move bass in either direction and keep the gradual midpoint on ties`() {
        val active = List(48) { 0 }
        val flat = TrackBarLevels(1, active, active)
        val outgoing = grid(500, true).copy(sections = listOf(TrackSection(80_000, duration, "outro")), barLevels = flat)
        val incoming = grid(500, false).copy(sections = listOf(TrackSection(0, 16_000, "intro"),
            TrackSection(16_000, duration, "verse")), barLevels = flat)
        assertNull(assertNotNull(choose(outgoing, incoming).mix).bassHandoffMs)
        for (bar in listOf(2, 6)) {
            val a = outgoing.copy(barLevels = flat.copy(lowDb = List(48) { if (it < 40 + bar) 0 else -50 }))
            val b = incoming.copy(barLevels = flat.copy(lowDb = List(48) { if (it < bar) -50 else 0 }),
                bassEntries = TrackBassEntries(2, listOf(32_000)))
            val result = choose(a, b)
            val plan = assertNotNull(result.mix, result.detail)
            assertEquals(80_000L + bar * 2_000, plan.bassHandoffMs, result.detail)
            assertTrue(plan.inferredBass)
            val envelope = FadeEnvelope(16_000, true, plan, 80_000, false)
            assertEquals(2_000.0, envelope.bassWidthMs)
            assertEquals(bar * 2_000.0, envelope.bassCenterMs)
            val marked = assertNotNull(choose(a, b.copy(bassEntries = TrackBassEntries(2, listOf(8_000)))).mix)
            assertEquals(88_000L, marked.bassHandoffMs)
        }
    }
}

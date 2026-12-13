package com.platter.desktop

import com.platter.automix.AutoMixPlanner
import com.platter.automix.FadeEnvelope
import com.platter.automix.StructureMix
import com.platter.automix.TrackAudioLevels
import com.platter.automix.TrackSection
import com.platter.automix.TrackStructure
import com.platter.automix.VocalOverlap
import com.platter.automix.VocalTiming
import com.platter.automix.VocalTiming.Cue
import com.platter.automix.VocalTiming.Span
import com.platter.desktop.api.Auth
import com.platter.desktop.api.Credentials
import com.platter.desktop.api.SubsonicClient
import com.platter.desktop.api.vocalTiming
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VocalTimingTest {
    private val duration = 96_000L
    private val grid = TrackStructure(duration, (0L..duration step 500).toList(), (0L..duration step 2_000).toList())
    private val tail = grid.copy(sections = listOf(TrackSection(80_000, duration, "outro")))
    private val intro = grid.copy(sections = listOf(TrackSection(0, 16_000, "intro")))
    private fun words(start: Int, end: Int) = assertNotNull(
        VocalTiming.from(duration, "main", true, 0, listOf(start), listOf(Cue(0, start, end))))

    @Test
    fun `only the recording ID is requested and the layer offset moves both boundaries`() {
        FakeSubsonic(karaokeLyrics = true).use { fake ->
            val api = SubsonicClient(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt"))
            val layer = runBlocking { api.structuredLyrics("s2-1", requireExtension = true) }
            val timing = assertNotNull(layer?.vocalTiming(duration))
            assertEquals(listOf(Span(50, 470), Span(550, 610)), timing.words)
            assertEquals(listOf(1_450L), timing.hints)
            assertFalse(timing.complete)
            assertNull(runBlocking { api.structuredLyrics("unknown", requireExtension = true) })
            assertEquals(listOf("s2-1", "unknown"), fake.requestsTo("getLyricsBySongId").map { it.queryParameter("id") })
            assertTrue(fake.requestsTo("getLyricsBySongId").all { it.queryParameter("enhanced") == "true" })
            assertTrue(fake.requestsTo("getLyrics").isEmpty())
        }
    }

    @Test
    fun `servers without the lyrics extension incur no track requests`() {
        FakeSubsonic().use { fake ->
            val api = SubsonicClient(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt"))
            assertNull(runBlocking { api.structuredLyrics("s2-1", requireExtension = true) })
            assertTrue(fake.requestsTo("getLyricsBySongId").isEmpty())
            assertTrue(fake.requestsTo("getLyrics").isEmpty())
        }
    }

    @Test
    fun `discard translations untimed layers and impossible times`() {
        fun read(kind: String?, synced: Boolean = true, end: Int = 400) =
            VocalTiming.from(duration, kind, synced, 0, listOf(100), listOf(Cue(0, 100, end)))
        assertNull(read("translation"))
        assertNull(read("pronunciation"))
        assertNull(read("main", false))
        assertNull(read(null, end = 96_200))
        assertTrue(assertNotNull(read(null)).complete)
    }

    @Test
    fun `line starts and inferred long tails do not cover the silent gap`() {
        val timing = assertNotNull(VocalTiming.from(duration, "main", true, 0, listOf(100, 8_000),
            listOf(Cue(0, 100, 8_000), Cue(1, 8_000, null))))
        assertTrue(timing.words.isEmpty())
        assertFalse(timing.skipsOpening(2_000))
        assertFalse(timing.cutsEnding(7_500))
        val gap = tail.copy(vocalTiming = words(83_000, 84_000))
        val start = tail.copy(vocalTiming = words(88_000, 89_000))
        val next = intro.copy(vocalTiming = timing)
        assertEquals(0.0, VocalOverlap(gap, next).cost(80_000, duration, 0, 1.0))
        assertTrue(VocalOverlap(start, next).cost(80_000, duration, 0, 1.0) in 1.0..251.0)
    }

    @Test
    fun `measured words inside instrumental sections change the winning phrase`() {
        fun choose(a: TrackStructure, b: TrackStructure) =
            assertNotNull(StructureMix.plan(a, b, duration, duration, 0).mix)
        assertEquals(8, choose(tail, intro).bars)
        val a = tail.copy(vocalTiming = words(87_300, 90_000))
        val b = intro.copy(vocalTiming = words(7_300, 10_000))
        val mix = choose(a, b)
        assertEquals(4, mix.bars)
        assertEquals(0, mix.incomingStartMs)
        assertEquals(duration, mix.outgoingBeatMs)
        assertTrue(mix.outgoingVocal)
        fun incomingAtTwoSeconds(timed: Boolean) = FadeEnvelope(8_000, true,
            mix.copy(timedVocalExit = timed), mix.launchMs(), false).levels(0.25f, 2_000.0).incoming
        assertTrue(incomingAtTwoSeconds(true) < incomingAtTwoSeconds(false))
    }

    @Test
    fun `tempo gains and local loudness change the audible overlap penalty`() {
        val a = tail.copy(vocalTiming = words(87_800, 88_200))
        val b = intro.copy(vocalTiming = words(8_600, 9_000))
        val clash = VocalOverlap(a, b)
        assertEquals(0.0, clash.cost(80_000, duration, 0, 1.0))
        val center = clash.cost(80_000, duration, 0, 1.1)
        assertTrue(center > 3_000)
        val quiet = a.copy(audioLevels = TrackAudioLevels(0, 500, listOf(-54.0)))
        assertTrue(VocalOverlap(quiet, b).cost(80_000, duration, 0, 1.1) < center / 100)
        val edge = VocalOverlap(a, intro.copy(vocalTiming = words(0, 400)))
        assertTrue(edge.cost(87_800, duration, 0, 1.0) < center / 20)
    }

    @Test
    fun `a gap between precisely timed lines can be used but incomplete lyrics keep section protection`() {
        val chorus = tail.copy(sections = listOf(TrackSection(80_000, duration, "chorus")), vocalTiming = words(91_000, 92_000))
        val verse = intro.copy(sections = listOf(TrackSection(0, 20_000, "verse")), vocalTiming = words(0, 1_000))
        assertNotNull(StructureMix.plan(chorus, verse, duration, duration, 0).mix)
        val partial = VocalTiming.from(duration, null, true, 0, listOf(0, 9_000), listOf(Cue(0, 0, 1_000)))
        assertNull(StructureMix.plan(chorus, verse.copy(vocalTiming = partial), duration, duration, 0).mix)
    }

    @Test
    fun `silence trimming and native attack alignment cannot discard lyrics`() {
        val a = tail.copy(audioLevels = TrackAudioLevels(lastSoundMs = 92_000), vocalTiming = words(95_000, 96_000))
        val b = intro.copy(audioLevels = TrackAudioLevels(firstSoundMs = 2_000), vocalTiming = words(0, 1_000))
        val window = AutoMixPlanner.shapedFade(a, b, duration, duration,
            assertNotNull(AutoMixPlanner.standardFade(duration, duration)), 0)
        assertEquals(0L, window.cueMs)
        assertEquals(duration, window.startMs + window.fadeMs)
        assertTrue(window.vocalOverlap)
    }
}

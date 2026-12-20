package com.platter.automix

internal enum class EnergyStyle {
    Neutral, Calm, Driving, Rising, Falling;

    fun preferredRange(harmony: Harmony): LongRange {
        val range = harmony.preferredMs
        if (harmony == Harmony.Clash) return range
        return when (this) {
            Calm -> (range.first + 2_000)..(range.last + 4_000)
            Driving -> (range.first - 2_000)..range.last
            else -> range
        }
    }

    /** Keep the endpoints fixed. A quiet intro builds gradually, a quiet exit gets room sooner. */
    fun shape(position: Float, progress: Float): Float {
        val smooth = MixTempo.glideRate(0f, 1f, progress)
        return when (this) {
            Neutral -> position
            Calm -> 0.35f * position + 0.65f * smooth
            Driving -> MixTempo.glideRate(0f, 1f, position)
            Rising -> 0.55f * position + 0.45f * smooth * smooth
            Falling -> 0.55f * position + 0.45f * (1f - (1f - smooth) * (1f - smooth))
        }
    }
}

// Compare the local passage to nearby music on the same recording, independent of mastering gain.
private fun TrackStructure.localEnergy(start: Long, end: Long): Double? {
    val global = audioMuse?.energy?.takeIf { it in 0.0..1.0 }
    val levels = audioLevels ?: return global
    val left = (start - 12_000).coerceAtLeast(0)
    val right = minOf(durationMs, end + 12_000)
    if (right <= left || end <= start) return global
    val reference = (0..15).mapNotNull { levels.sample(left + (right - left) * it / 15) }
        .filter { it > -48 }.sorted()
    if (reference.size < 4) return global
    val local = (1..5).mapNotNull { levels.sample(start + (end - start) * it / 6) }.sorted()
    if (local.size < 3) return global
    val delta = local[local.size / 2] - reference[reference.size * 3 / 4]
    return ((global ?: 0.5) + (delta / 30).coerceIn(-0.4, 0.2)).coerceIn(0.0, 1.0)
}

internal fun transitionEnergy(from: TrackStructure?, to: TrackStructure?, start: Long, end: Long,
                              cue: Long, anchor: Long): EnergyStyle {
    val a = from?.localEnergy(start, end) ?: return EnergyStyle.Neutral
    val b = to?.localEnergy(cue, anchor) ?: return EnergyStyle.Neutral
    return when {
        b - a >= 0.24 -> EnergyStyle.Rising
        a - b >= 0.24 -> EnergyStyle.Falling
        maxOf(a, b) <= 0.4 -> EnergyStyle.Calm
        minOf(a, b) >= 0.6 -> EnergyStyle.Driving
        else -> EnergyStyle.Neutral
    }
}

/** Require a measured bass entrance, a new full bar of bass and a simultaneous LUFS rise. */
internal fun dropBars(track: TrackStructure, levels: TrackBarLevels?): Set<Int> {
    val bars = track.downbeatsMs ?: return emptySet()
    val low = levels?.lowDb ?: return emptySet()
    val markers = track.bassEntries?.takeIf { it.version == 2 }?.downbeatsMs ?: return emptySet()
    val loudness = track.audioLevels ?: return emptySet()
    fun barLevel(i: Int): Double? {
        val span = bars[i + 1] - bars[i]
        if (span < 900) return null
        val samples = (1..3).map { loudness.sample(bars[i] + span * it / 4) ?: return null }
        return samples.sorted()[1]
    }
    return buildSet {
        for (marker in markers) {
            if (marker !in 1..45_000L) continue
            val i = nearest(bars, marker, 45) ?: continue
            if (i !in 1 until low.size) continue
            val before = low[i - 1] ?: continue
            val after = low[i] ?: continue
            if (after < -9 || after - before < 6) continue
            val quiet = barLevel(i - 1) ?: continue
            val loud = barLevel(i) ?: continue
            if (loud > -36 && loud - quiet >= 3) add(i)
        }
    }
}

/** Measure the two decks independently on their own clocks, including half/double time. */
internal class Midrange private constructor(
    private val bars: List<Long>, private val mid: List<Int?>, private val choruses: List<TrackSection>,
) {
    companion object {
        fun of(track: TrackStructure?): Midrange? {
            val bars = track?.downbeatsMs ?: return null
            val mid = track.barLevels?.takeIf { it.covers(bars) }?.midDb ?: return null
            return Midrange(bars, mid, track.sections.orEmpty().filter { it.label == "chorus" })
        }
    }

    // Interpolate across bar boundaries instead of stepping the EQ on a downbeat.
    // At the two edges of the measured grid, cross back to the original EQ over 350 ms.
    fun coverage(ms: Long): Float =
        MixTempo.glideRate(0f, 1f, minOf(ms - bars.first(), bars.last() - ms) / 350f)

    fun presence(ms: Long, incoming: Boolean): Float? {
        val hit = bars.binarySearch(ms)
        val i = if (hit >= 0) hit else -hit - 2
        if (i !in mid.indices) return null
        fun strength(index: Int): Float {
            val db = mid[index] ?: return 0f
            val dense = ((db + 18) / 14f).coerceIn(0f, 1f)
            val chorus = incoming && choruses.any { (bars[index] + bars[index + 1]) / 2 in it.startMs until it.endMs }
            return dense * if (chorus) 1.25f else 1f
        }
        val edge = if (ms - bars[i] < bars[i + 1] - ms) i else i + 1
        if (edge !in 1 until mid.size) return strength(i)
        val halfWidth = minOf(350L, (bars[edge] - bars[edge - 1]) / 2, (bars[edge + 1] - bars[edge]) / 2)
        if (halfWidth <= 0) return null
        return MixTempo.glideRate(strength(edge - 1), strength(edge), 0.5f + (ms - bars[edge]) / (2f * halfWidth))
    }
}

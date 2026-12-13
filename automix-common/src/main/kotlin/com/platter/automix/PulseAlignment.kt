package com.platter.automix

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

/** Strides describe grid density only. The playback ratio comes from the two actual spans. */
internal enum class Pulse(val outStep: Int, val inStep: Int) {
    Normal(1, 1), DoubleOut(2, 1), DoubleIn(1, 2);

    override fun toString() = "$outStep:$inStep"
}

internal data class PulseAlignment(
    val beats: Int,
    val gridErrorMs: Double,
    val advanceMs: Long,
    val attacks: Int,
    val beforeMs: Double?,
    val afterMs: Double,
)

/** Verify complete bars against the beat grid, including the beats skipped when matching half-time. */
private fun TrackStructure.beatRange(firstBar: Int, bars: Int, strict: Boolean): IntRange? {
    val beats = beatsMs ?: return null
    val downbeats = downbeatsMs ?: return null
    val tolerance = if (strict) 45L else 85L
    val start = nearest(beats, downbeats[firstBar], tolerance) ?: return null
    val stop = nearest(beats, downbeats[firstBar + bars], tolerance) ?: return null
    if (stop <= start || (start + 1..stop).any { beats[it] - beats[it - 1] !in 240L..850L }) return null
    if ((firstBar until firstBar + bars).any { downbeats[it + 1] <= downbeats[it] }) return null
    if (strict && (stop - start != bars * 4 || (1 until bars).any {
            abs(beats[start + it * 4] - downbeats[firstBar + it]) > tolerance
        })) return null
    return start..stop
}

internal fun alignPulse(
    from: TrackStructure, to: TrackStructure, exit: Int, entry: Int, count: Int, pulse: Pulse, rate: Double,
): PulseAlignment? {
    val outBars = from.downbeatsMs ?: return null
    val inBars = to.downbeatsMs ?: return null
    val outBeats = from.beatsMs ?: return null
    val inBeats = to.beatsMs ?: return null
    val outCount = count * pulse.outStep
    val inCount = count * pulse.inStep
    val end = outBars[exit + outCount]
    val anchor = inBars[entry + inCount]
    val strict = pulse != Pulse.Normal || count <= 2
    val outRange = from.beatRange(exit, outCount, strict) ?: return null
    val inRange = to.beatRange(entry, inCount, strict) ?: return null
    val beats = (outRange.last - outRange.first) / pulse.outStep
    if (beats < minOf(8, count * 4) || inRange.last - inRange.first != beats * pulse.inStep) return null

    var worst = 0.0
    for (bar in 0..count) {
        val delta = (inBars[entry + bar * pulse.inStep] - anchor) / rate - (outBars[exit + bar * pulse.outStep] - end)
        if (abs(delta) > 85) return null
        worst = maxOf(worst, abs(delta))
    }
    val offsets = mutableListOf<Double>()
    // As in the click probe, don't let the quiet pickup and release dominate the audible error.
    // Keep every beat on a single bar, where trimming the edges would leave too little evidence.
    val audible = if (beats >= 8) 2..(beats - 2) else 0 until beats
    for (k in 0..beats) {
        val a = inRange.first + k * pulse.inStep
        val b = outRange.first + k * pulse.outStep
        val delta = (inBeats[a] - anchor) / rate - (outBeats[b] - end)
        if (abs(delta) > 65) return null
        worst = maxOf(worst, abs(delta))
        if (k !in audible) continue
        val incoming = to.beatOffsetsMs?.getOrNull(a)?.takeIf { it in -65L..85L } ?: continue
        val outgoing = from.beatOffsetsMs?.getOrNull(b)?.takeIf { it in -65L..85L } ?: continue
        offsets.add(delta + incoming / rate - outgoing)
    }
    if (offsets.size < maxOf(4, (audible.last - audible.first + 2) / 2)) {
        return if (pulse == Pulse.Normal) PulseAlignment(beats, worst, 0, offsets.size, null, 0.0) else null
    }

    // Only advance the cue if the measured attacks actually converge. Never clamp a negative cue
    // independently of the anchor, as that would move the launch on the outgoing deck.
    offsets.sort()
    val median = (offsets[offsets.size / 2] + offsets[offsets.lastIndex / 2]) / 2
    val shift = (median * rate).roundToLong()
    fun p95(advance: Long) = offsets.map { abs(it - advance / rate) }.sorted()[ceil(0.95 * offsets.size).toInt() - 1]
    val before = p95(0)
    val stable = offsets.map { abs(it - median) }.sorted()[offsets.size / 2] <= 15
    val proposed = if (stable && abs(shift) <= 60 && inBars[entry] + shift >= 0 &&
        anchor + shift <= to.durationMs) shift else 0
    val after = p95(proposed)
    val improve = after < before
    if (pulse != Pulse.Normal && (!stable || minOf(before, after) > 20)) return null
    return PulseAlignment(beats, worst, if (improve) proposed else 0, offsets.size, before, minOf(before, after))
}

internal fun nearest(times: List<Long>, time: Long, tolerance: Long): Int? {
    val hit = times.binarySearch(time)
    if (hit >= 0) return hit
    val after = -hit - 1
    return listOf(after - 1, after).filter { it in times.indices }.minByOrNull { abs(times[it] - time) }
        ?.takeIf { abs(times[it] - time) <= tolerance }
}

package com.platter.automix

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

/** Counts of physical beats (or bars) per common beat (or bar). */
internal enum class Pulse(val outStep: Int, val inStep: Int) {
    Normal(1, 1), DoubleOut(2, 1), DoubleIn(1, 2);

    override fun toString() = "$outStep:$inStep"

    // On the faster grid both halves of a common bar have independent level measurements.
    inline fun forEachBar(bars: List<Long>, exit: Int, entry: Int, count: Int,
                          visit: (outIndex: Int, inIndex: Int, start: Long, end: Long) -> Unit) {
        val divisions = maxOf(outStep, inStep)
        val parts = divisions / outStep
        for (i in 0 until count * divisions) {
            val a = exit + i / parts
            val b = entry + i * inStep / divisions
            val duration = bars[a + 1] - bars[a]
            visit(a, b, bars[a] + duration * (i % parts) / parts, bars[a] + duration * (i % parts + 1) / parts)
        }
    }
}

internal data class Alignment(
    val beats: Int, val errorMs: Double, val outgoingIndex: Int, val incomingIndex: Int,
    val measuredAdvanceMs: Long? = null, val attacks: Int = 0,
)

/** Require complete 4/4 bars on both grids, including the beats between matched pulses. */
private fun firstBeat(beats: List<Long>, bars: List<Long>, first: Int, count: Int, step: Int): Int? {
    val start = nearest(beats, bars[first], 45) ?: return null
    val stop = start + count * step * 4
    if (stop >= beats.size) return null
    for (bar in 1..count * step) {
        if (abs(beats[start + 4 * bar] - bars[first + bar]) > 45) return null
    }
    for (i in start until stop) {
        if (beats[i + 1] - beats[i] !in 240L..850L) return null
        if (step == 2 && (i - start) % 2 == 1 && abs(beats[i] - (beats[i - 1] + beats[i + 1]) / 2) > 65) return null
    }
    return start
}

internal fun alignPulse(from: TrackStructure, to: TrackStructure, exit: Int, entry: Int,
                         count: Int, pulse: Pulse, rate: Double): Alignment? {
    val outBars = from.downbeatsMs ?: return null
    val inBars = to.downbeatsMs ?: return null
    val outBeats = from.beatsMs ?: return null
    val inBeats = to.beatsMs ?: return null
    val outStart = firstBeat(outBeats, outBars, exit, count, pulse.outStep) ?: return null
    val inStart = firstBeat(inBeats, inBars, entry, count, pulse.inStep) ?: return null
    val end = outBars[exit + count * pulse.outStep]
    val anchor = inBars[entry + count * pulse.inStep]
    val beats = count * 4
    val offsets = mutableListOf<Double>()
    var worst = 0.0
    for (k in 0..beats) {
        val a = outStart + k * pulse.outStep
        val b = inStart + k * pulse.inStep
        val delta = (inBeats[b] - anchor) / rate - (outBeats[a] - end)
        if (abs(delta) > 65) return null
        worst = maxOf(worst, abs(delta))
        if (k == beats) break
        val outgoing = from.beatOffsetsMs?.getOrNull(a)?.takeIf { it in -65L..85L } ?: continue
        val incoming = to.beatOffsetsMs?.getOrNull(b)?.takeIf { it in -65L..85L } ?: continue
        offsets.add(delta + incoming / rate - outgoing)
    }
    // Without enough measured transients, allow only a tight grid and never guess a phase correction.
    if (offsets.size < maxOf(4, beats / 2)) {
        return if (worst <= 35) Alignment(beats, worst, outStart, inStart, 0, offsets.size) else null
    }
    offsets.sort()
    val median = (offsets[offsets.size / 2] + offsets[offsets.lastIndex / 2]) / 2
    val shift = (median * rate).roundToLong().takeIf {
        abs(it) <= 60 && inBars[entry] + it >= 0 && anchor + it <= to.durationMs
    } ?: 0L
    fun p95(advance: Long) = offsets.map { abs(it - advance / rate) }.sorted()[ceil(0.95 * offsets.size).toInt() - 1]
    val before = p95(0)
    val after = p95(shift)
    if (minOf(before, after) > 20) return null
    return Alignment(beats, worst, outStart, inStart, if (after < before) shift else 0, offsets.size)
}

internal fun nearest(times: List<Long>, time: Long, tolerance: Long): Int? {
    val hit = times.binarySearch(time)
    if (hit >= 0) return hit
    val after = -hit - 1
    return listOf(after - 1, after).filter { it in times.indices }.minByOrNull { abs(times[it] - time) }
        ?.takeIf { abs(times[it] - time) <= tolerance }
}

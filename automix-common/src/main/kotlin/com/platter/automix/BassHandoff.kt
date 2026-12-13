package com.platter.automix

import kotlin.math.abs
import kotlin.math.pow

internal data class BassHandoff(
    val outgoingMs: Long?,
    val markerMs: Long?,
    val blend: PhraseBlend,
    val layerCost: Double,
) {
    val inferred get() = outgoingMs != null && markerMs == null
}

private val bandPower = DoubleArray(61) { 10.0.pow(-it / 10.0) }

/** The fast grid can have two independent level readings per shared bar. */
internal fun bassHandoff(
    markers: List<Long>, incoming: List<Long>, entry: Int, outgoing: List<Long>, exit: Int,
    count: Int, pulse: Pulse, beatMs: Double, terminal: Boolean, vocal: Boolean,
    outLevels: TrackBarLevels?, inLevels: TrackBarLevels?,
): BassHandoff {
    val start = outgoing[exit]
    val end = outgoing[exit + count * pulse.outStep]
    val span = end - start
    val midpoint = start + span / 2.0
    // Both profiles have already passed TrackBarLevels.covers for their own grid.
    val outgoingLow = outLevels?.lowDb
    val incomingLow = inLevels?.lowDb
    val incomingMid = inLevels?.midDb
    val guard = maxOf(beatMs, span / 5.0)
    val internalBars = 1 until count
    val hits = internalBars.filter {
        val at = outgoing[exit + it * pulse.outStep]
        at - start >= guard && end - at >= guard && nearest(markers, incoming[entry + it * pulse.inStep], 45) != null
    }
    val useTerminal = hits.isEmpty() && terminal

    fun evaluate(bar: Int?): BassHandoff {
        val at = bar?.let { outgoing[exit + it * pulse.outStep] }
        val marker = bar?.takeIf { useTerminal || hits.isNotEmpty() }?.let { incoming[entry + it * pulse.inStep] }
        val blend = PhraseBlend(span, beatMs, at?.takeIf { it < end }?.minus(start)?.toDouble(),
            useTerminal, vocal, at != null && marker == null)
        var cost = 0.0
        if (outgoingLow != null && incomingLow != null && incomingMid != null) {
            val divisions = maxOf(pulse.outStep, pulse.inStep)
            for (i in 0 until count * divisions) {
                val outIndex = exit + i * pulse.outStep / divisions
                val inIndex = entry + i * pulse.inStep / divisions
                val parts = divisions / pulse.outStep
                val duration = (outgoing[outIndex + 1] - outgoing[outIndex]).toDouble() / parts
                val offset = outgoing[outIndex] - start + duration * (i % parts)
                val lowOut = bandPower[-checkNotNull(outgoingLow[outIndex])]
                val lowIn = bandPower[-checkNotNull(incomingLow[inIndex])]
                val presence = ((-9.0 - checkNotNull(incomingMid[inIndex])) / 15).coerceIn(0.0, 1.0)
                // Presence is useful for layering, but is not evidence that somebody is singing.
                // A missing instrumental layer should affect the choice of phrase, not pull the
                // bass exchange earlier just to shorten the interval we measure.
                cost += presence * (midpoint - start - offset).coerceIn(0.0, duration)
                for (sample in 0..3) {
                    val time = offset + duration * (sample + 0.5) / 4
                    val (gainIn, gainOut) = mixGains(blend.position((time / span).toFloat()))
                    val (bassIn, bassOut) = blend.bassAt(time, gainIn, gainOut)
                    val a = bassPower(lowOut, gainOut, bassOut)
                    val b = bassPower(lowIn, gainIn, bassIn)
                    // Charge for combined power below -9 dB or above solo power.
                    // Allow for the muted deck's -20 dB EQ floor.
                    val gap = (1 - (a + b) / 0.125).coerceAtLeast(0.0)
                    val clash = (a + b - 1.01).coerceAtLeast(0.0)
                    cost += (gap + clash) * duration / 4
                }
            }
        }
        return BassHandoff(at, marker, blend, cost)
    }

    if (useTerminal) return evaluate(count)
    if (hits.isNotEmpty()) return hits.map(::evaluate).minBy {
        it.layerCost + 0.25 * abs(it.outgoingMs!! - midpoint)
    }
    // Preserve the gradual midpoint exchange on a tie, including two continuously active bass lines.
    val middle = evaluate(null)
    if (outLevels == null || inLevels == null) return middle
    var best = middle
    for (bar in internalBars) {
        val candidate = evaluate(bar)
        if (candidate.layerCost < best.layerCost) best = candidate
    }
    return best
}

// Same -20 dB floor as transitionBandGain for the lowest band.
private fun bassPower(level: Double, gain: Float, bass: Float): Double {
    val amplitude = gain * bass.coerceAtLeast(0.1f)
    return level * amplitude * amplitude
}

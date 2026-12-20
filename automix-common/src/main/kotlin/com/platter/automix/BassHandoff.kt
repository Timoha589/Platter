package com.platter.automix

import kotlin.math.abs
import kotlin.math.pow

private val bandPower = DoubleArray(61) { 10.0.pow(-it / 10.0) }

/** Compare the existing gradual crossover with shared downbeats, using validated bar profiles. */
internal fun inferBassHandoff(
    outgoing: TrackBarLevels, incoming: TrackBarLevels, bars: List<Long>, exit: Int, entry: Int,
    count: Int, pulse: Pulse, periodMs: Double,
): Long? {
    val outLow = outgoing.lowDb ?: return null
    val inLow = incoming.lowDb ?: return null
    val start = bars[exit]
    val duration = bars[exit + count * pulse.outStep] - start
    val midpoint = duration / 2.0
    val blend = PhraseBlend(duration, periodMs, null, false)
    val guard = maxOf(blend.bassWidthMs / 2, duration / 5.0)

    fun cost(center: Double): Double {
        var loss = 0.0
        pulse.forEachBar(bars, exit, entry, count) { a, b, left, right ->
            val lowA = bandPower[-checkNotNull(outLow[a])]
            val lowB = bandPower[-checkNotNull(inLow[b])]
            val step = (right - left) / 4.0
            for (i in 0..3) {
                val time = left - start + (i + 0.5) * step
                val (gainIn, gainOut) = mixGains(blend.position((time / duration).toFloat()))
                val (bassIn, bassOut) = bassGains(time, duration, blend.bassWidthMs, center)
                // Match the lowest EQ band's -20 dB floor and the -9 dB usable layer threshold.
                val volumeA = gainOut * bassOut.coerceAtLeast(0.1f)
                val volumeB = gainIn * bassIn.coerceAtLeast(0.1f)
                val power = lowA * volumeA * volumeA + lowB * volumeB * volumeB
                val gap = (1 - power / 0.125).coerceAtLeast(0.0)
                val excess = (power - 1.01).coerceAtLeast(0.0)
                loss += (gap + excess) * step
            }
        }
        return loss
    }

    // Require a material improvement over the midpoint. Prefer the closest boundary on a tie.
    var bestCost = cost(midpoint) - periodMs / 4
    var best: Long? = null
    for (k in 1 until count) {
        val at = bars[exit + k * pulse.outStep]
        val offset = (at - start).toDouble()
        if (offset < guard || duration - offset < guard || abs(offset - midpoint) < periodMs / 2) continue
        val candidate = cost(offset) + 0.02 * abs(offset - midpoint)
        if (candidate < bestCost) {
            bestCost = candidate
            best = at
        }
    }
    return best
}

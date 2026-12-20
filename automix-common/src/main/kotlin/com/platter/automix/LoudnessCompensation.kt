package com.platter.automix

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

internal fun TrackStructure?.matchingDuration(durationMs: Long?): TrackStructure? =
    this?.takeIf { durationMs != null && durationMs > 0 && MixTempo.sameDuration(it.durationMs, durationMs) }

/** Interpolate the worker's momentary LUFS samples only inside their measured window. */
internal fun TrackAudioLevels.sample(ms: Long): Double? {
    val values = momentaryLufs ?: return null
    if (values.size < 2 || stepMs <= 0) return null
    val index = (ms.toDouble() - startMs) / stepMs
    if (index < -1 || index > values.size) return null
    val x = index.coerceIn(0.0, values.lastIndex.toDouble())
    val left = x.toInt()
    val a = values.getOrNull(left)?.takeIf { it.isFinite() } ?: return null
    val b = values.getOrNull(left + 1) ?: a
    return (a + (b - a) * (x - left)).takeIf { it.isFinite() }
}

/** Compute once at the real handoff. No loudness lookups or logarithms on the player tick. */
internal class LoudnessCompensation private constructor(private val gains: FloatArray) {
    fun gain(progress: Float): Float {
        val index = progress.coerceIn(0f, 1f) * gains.lastIndex
        val left = index.toInt().coerceAtMost(gains.lastIndex - 1)
        return MixTempo.glideRate(gains[left], gains[left + 1], index - left)
    }

    companion object {
        fun create(
            from: TrackAudioLevels, to: TrackAudioLevels, startMs: Long, cueMs: Long, durationMs: Long,
            ratio: Double, gainsAt: (Float) -> Pair<Float, Float>,
        ): LoudnessCompensation? {
            // Compare each deck to its own solo level so a constant ReplayGain adjustment cancels out.
            val after = cueMs + (durationMs * ratio).roundToLong()
            val a = from.sample(startMs - 500) ?: return null
            val b = to.sample(after + 500) ?: return null
            if (a < -48 || b < -48) return null
            val steps = (durationMs / 250).coerceIn(4, 192).toInt()
            val db = DoubleArray(steps + 1)
            for (i in 1 until steps) {
                val t = durationMs * i / steps
                val outLevel = from.sample(startMs + t) ?: return null
                val inLevel = to.sample(cueMs + (t * ratio).roundToLong()) ?: return null
                val (incoming, outgoing) = gainsAt(i.toFloat() / steps)
                val outPower = outgoing * outgoing
                val inPower = incoming * incoming
                val measured = outPower * 10.0.pow((outLevel - a).coerceIn(-48.0, 24.0) / 10) +
                    inPower * 10.0.pow((inLevel - b).coerceIn(-48.0, 24.0) / 10)
                // Preserve the intended curve on steady material and leave genuine silence alone.
                val delta = 10 * log10(measured / (outPower + inPower))
                if (abs(delta) <= 0.5 || maxOf(inLevel, outLevel) < -48) continue
                db[i] = (-delta * 0.65).coerceIn(-2.0, 2.0)
            }
            val gains = FloatArray(steps + 1) { 1f }
            for (i in 1 until steps) {
                val smoothed = (db[i - 1] + 2 * db[i] + db[i + 1]) / 4
                val edge = minOf(1.0, minOf(i, steps - i) * durationMs.toDouble() / steps / 600)
                gains[i] = 10.0.pow(smoothed * edge / 20).toFloat()
            }
            return LoudnessCompensation(gains)
        }
    }
}

package com.platter.automix

import kotlin.math.pow
import kotlin.math.sqrt

/** Predictions sampled at planning time. No track analysis or filtering on the playback thread. */
internal data class TransitionEnergy(val points: List<Point>, val lateVocal: Boolean) {
    data class Point(val gain: Float, val keepOut: Float, val keepIn: Float)

    fun at(progress: Float): Point {
        val index = progress.coerceIn(0f, 1f) * points.lastIndex
        val i = index.toInt()
        val a = points[i]
        val b = points[minOf(i + 1, points.lastIndex)]
        fun lerp(left: Float, right: Float) = MixTempo.glideRate(left, right, index - i)
        return Point(lerp(a.gain, b.gain), lerp(a.keepOut, b.keepOut), lerp(a.keepIn, b.keepIn))
    }

    companion object {
        fun predict(from: TrackStructure, to: TrackStructure, plan: BeatMixPlan, window: FadeWindow): TransitionEnergy? {
            val out = from.audioLevels ?: return null
            val incoming = to.audioLevels ?: return null
            val a = from.downbeatsMs ?: return null
            val b = to.downbeatsMs ?: return null
            val lowA = from.barLevels?.takeIf { it.covers(a) }?.lowDb ?: return null
            val lowB = to.barLevels?.takeIf { it.covers(b) }?.lowDb ?: return null
            val span = window.fadeMs
            if (span <= 0 || !out.covers(window.startMs - 2_500, window.startMs + span) ||
                !incoming.covers(window.cueMs, plan.incomingBeatMs + 2_500)) return null
            val end = window.startMs + span
            val rate = plan.tempoRatio
            // Compare each deck to its own nearby solo, independently of ReplayGain.
            fun reference(levels: TrackAudioLevels, start: Long): Double? {
                val samples = (0..4).map { levels.at(start + it * 500) ?: return null }
                return samples.sorted()[2].takeIf { it >= -35 }
            }
            val before = reference(out, window.startMs - 2_500) ?: return null
            val after = reference(incoming, plan.incomingBeatMs + 500) ?: return null
            val lateVocal = plan.outgoingVocal && plan.bassHandoffMs == null && span in 2_500..8_000 &&
                (out.at(end - 500) ?: return null) >= before - 6 &&
                to.vocalTiming?.sings(window.cueMs, plan.incomingBeatMs) != true
            val envelope = FadeEnvelope(span, true, plan.copy(energy = null), window.startMs, false,
                lateVocal = lateVocal)
            fun power(delta: Double) = 10.0.pow(delta.coerceIn(-24.0, 6.0) / 10)
            fun lowAt(grid: List<Long>, band: List<Int?>, ms: Long): Int? {
                val hit = grid.binarySearch(ms)
                return band.getOrNull(if (hit >= 0) hit else -hit - 2)
            }
            val steps = (span / 500).toInt().coerceIn(4, 96)
            return TransitionEnergy((0..steps).map { i ->
                val x = i.toFloat() / steps
                val elapsed = span * i / steps
                val left = window.startMs + elapsed
                val right = window.cueMs + (elapsed * rate).toLong()
                val levels = envelope.levels(x, elapsed.toDouble())
                val ga = levels.outgoing
                val gb = levels.incoming
                val levelA = out.at(left) ?: return null
                val levelB = incoming.at(right) ?: return null
                val predicted = ga * ga * power(levelA - before) + gb * gb * power(levelB - after)
                // Taper at both ends. Never ask a player for gain above unity.
                val amount = minOf(1f, (left - window.startMs) / 750f, (end - left) / 750f)
                // Reserve more headroom on dense masters when both decks are loud.
                val loud = ((minOf(levelA, levelB) + 16) / 8).coerceIn(0.0, 1.0)
                val ceiling = (1.15 - loud * 0.35 * minOf(1f, 2 * minOf(ga, gb))).coerceAtLeast(0.80)
                val scale = (1 / sqrt(predicted)).coerceIn(0.80, ceiling).toFloat()
                val bassA = lowAt(a, lowA, left)
                val bassB = lowAt(b, lowB, right)
                // Keep some of the stronger line while its replacement is still thin.
                fun keep(own: Int?, other: Int?): Float {
                    if (own == null || other == null || own < -6 || plan.bassHandoffMs != null) return 0f
                    return ((-6 - other) / 10f).coerceIn(0f, 1f) * amount
                }
                Point(1f + (scale - 1f) * amount, keep(bassA, bassB), keep(bassB, bassA))
            }, lateVocal)
        }
    }
}

// TrackAudioLevels.at clamps outside the cache. Don't extrapolate a single sample
// over an unmeasured passage when deciding to move a cue or change the EQ.
private fun TrackAudioLevels.covers(start: Long, end: Long): Boolean {
    val data = momentaryLufs ?: return false
    return stepMs in 100..500 && data.isNotEmpty() &&
        start >= startMs - stepMs && end <= startMs + (data.lastIndex + 2L) * stepMs
}

/** Find the end of the last sustained sound, even when reverb keeps the silence gate open. */
internal fun decayFade(window: FadeWindow, from: TrackStructure, to: TrackStructure,
                       earliestMs: Long, maximumMs: Long): FadeWindow? {
    val levels = from.audioLevels ?: return null
    val intro = to.audioLevels ?: return null
    val end = window.startMs + window.fadeMs
    if (!levels.covers(end - 10_000, end) || !intro.covers(window.cueMs, window.cueMs + 2_000)) return null
    val step = levels.stepMs
    val data = levels.momentaryLufs ?: return null
    val last = minOf(data.lastIndex, ((end - levels.startMs) / step).toInt())
    val first = last - (10_000 / step).toInt()
    if (first < 0) return null
    val tail = data.subList(first, last + 1)
    if (tail.any { !it.isFinite() }) return null
    val reference = tail.sorted()[tail.size * 3 / 4]
    if (reference < -30) return null
    // Work backwards so an isolated rest before the last hit cannot move the transition.
    val active = tail.indexOfLast { it >= maxOf(reference - 10, -32.0) }
    if (active < 0 || tail.lastIndex - active < 2) return null
    val anchor = levels.startMs + (first + active) * step
    if (end - anchor !in 1_000..6_000 || tail.last() > reference - 16) return null
    if (from.vocalTiming?.sings(anchor, end) == true || from.vocalTiming?.hints.orEmpty().any { it in anchor..end })
        return null
    val cue = window.cueMs
    val entrance = (0..4).map { intro.at(cue + it * 500) ?: return null }
    if (entrance.max() < -30) return null
    val vocal = window.vocalOverlap
    val rest = entrance.indexOfLast { it < -35 }
    val longRest = entrance.count { it < -35 } > 1
    // A slowly fading outro is still music. Require a clear drop in the next
    // half second unless the other recording needs a bed under an opening rest.
    val next = levels.at(anchor + 500) ?: return null
    val drop = tail[active] - next
    if (rest < 1 && drop < 4) return null
    // Keep an immediate vocal close to the last syllable. Otherwise leave enough
    // room for an intro with a pickup and a rest before its first full hit.
    val lead = when {
        vocal -> 0L
        rest >= 1 -> (rest + 1) * 500L + if (longRest) 2_000L else 0L
        drop >= 12 -> 1_250L
        else -> 1_650L
    }
    val start = anchor - lead
    val stop = if (vocal) end else minOf(end, anchor + 950)
    if (start < earliestMs || stop - start !in AutoMixPlanner.MIN_FADE_MS..maximumMs ||
        cue + stop - start > to.durationMs) return null
    val release = when {
        vocal -> 500L
        rest < 1 && drop >= 12 -> lead + 250
        else -> null
    }
    return window.copy(startMs = start, fadeMs = stop - start, releaseMs = release)
}

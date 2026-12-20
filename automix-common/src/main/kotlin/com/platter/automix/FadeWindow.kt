package com.platter.automix

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

internal data class FadeWindow(
    val startMs: Long,
    val fadeMs: Long,
    val cueMs: Long = 0,
    val cueRecordingDurationMs: Long? = null,
    val incomingVocalMs: Long? = null,
)

/** At native speeds the two rhythms may drift. Keep their overlap brief and retain the outgoing end. */
internal fun FadeWindow.shortFallback(): FadeWindow {
    val overlap = minOf(fadeMs, 1_500L)
    return copy(startMs = startMs + fadeMs - overlap, fadeMs = overlap)
}

internal fun equalPowerGains(progress: Float): Pair<Float, Float> {
    val angle = progress.coerceIn(0f, 1f) * (PI.toFloat() / 2)
    return sin(angle) to cos(angle).coerceAtLeast(0f)
}

/** Cross the bass over one beat at the selected center, defaulting to the overlap midpoint. */
internal fun bassGains(elapsedMs: Double, overlapMs: Long, beatPeriodMs: Double, centerMs: Double? = null,
                       terminal: Boolean = false): Pair<Float, Float> {
    val widthMs = minOf(beatPeriodMs, overlapMs.toDouble())
    if (terminal) {
        val release = ((elapsedMs - (overlapMs - widthMs)) / widthMs).toFloat()
        return equalPowerGains(release).first to 1f
    }
    val startMs = (centerMs ?: overlapMs / 2.0) - widthMs / 2
    return equalPowerGains(((elapsedMs - startMs) / widthMs).toFloat())
}

/** Ease the outgoing highs down while the incoming track takes over. */
internal fun outgoingDamping(progress: Float): Float = MixTempo.glideRate(0f, 1f, (progress - 0.45f) / 0.40f)

internal fun transitionBandGain(baseDb: Float, band: Int, bassGain: Float, damping: Float, midCutDb: Float = 0f): Float {
    val lowGain = when (band) {
        0 -> bassGain.coerceAtLeast(0.1f)
        1 -> 0.2f + 0.8f * bassGain
        else -> 1f
    }
    val cutDb = when (band) {
        3, 4 -> midCutDb
        5 -> damping * 4f
        6 -> damping * 7f
        in 7..9 -> damping * 9f
        else -> 0f
    }
    return (baseDb + 20f * log10(lowGain) - cutDb).coerceAtLeast(-20f)
}

/** Stage the entrance and release around the bass handoff on the outgoing media clock. */
internal class PhraseBlend(
    private val durationMs: Long,
    private val beatMs: Double,
    private val markedCenterMs: Double?,
    private val terminal: Boolean,
    private val inferredBass: Boolean = false,
    private val dropMix: Boolean = false,
    driving: Boolean = false,
) {
    // Bar averages can move the gradual EQ crossover, but only a real attack should move the faders.
    private val center = markedCenterMs?.takeUnless { inferredBass } ?: durationMs / 2.0
    val bassWidthMs = when {
        terminal || (markedCenterMs != null && !inferredBass) -> beatMs
        driving -> minOf(2 * beatMs, durationMs / 2.0)
        else -> minOf(4 * beatMs, durationMs / 2.0)
    }

    private fun ease(elapsed: Double, span: Double): Float =
        MixTempo.glideRate(0f, 1f, (elapsed / span).toFloat())

    // Introduce the upper part of a deck over one bar, then let both parts play together.
    private fun entrance(elapsed: Double, span: Double): Float =
        0.38f * ease(elapsed, minOf(4 * beatMs, span)) + 0.12f * ease(elapsed, span)

    fun position(progress: Float): Float {
        val elapsed = progress.coerceIn(0f, 1f) * durationMs.toDouble()
        if (terminal) {
            val release = durationMs - minOf(beatMs, durationMs / 4.0)
            if (dropMix) {
                // Keep the outgoing rhythm under the buildup and open the new deck fully on the hit.
                return if (elapsed < release) 0.44f * ease(elapsed, release)
                    else MixTempo.glideRate(0.44f, 1f, ((elapsed - release) / (durationMs - release)).toFloat())
            }
            return if (elapsed <= release) entrance(elapsed, release)
            else MixTempo.glideRate(0.5f, 1f, ((elapsed - release) / (durationMs - release)).toFloat())
        }
        return if (elapsed <= center) entrance(elapsed, center)
        else 1f - entrance(durationMs - elapsed, durationMs - center)
    }

    fun bassAt(elapsed: Double): Pair<Float, Float> {
        val gains = bassGains(elapsed, durationMs, bassWidthMs, markedCenterMs, terminal)
        if (markedCenterMs == null || terminal || inferredBass) return gains
        // Open the incoming lows during the pickup so the marked attack arrives unattenuated by EQ.
        return equalPowerGains(((elapsed - center + bassWidthMs) / bassWidthMs).toFloat()).first to gains.second
    }
}

/** The audible envelope, sampled on the outgoing deck's media clock by either player. */
internal class FadeEnvelope(
    private val durationMs: Long,
    private val autoMix: Boolean,
    private val beats: BeatMixPlan?,
    private val startMs: Long,
    forceBassMidpoint: Boolean,
    from: TrackStructure? = null,
    to: TrackStructure? = null,
    private val cueMs: Long = beats?.incomingStartMs ?: 0L,
) {
    private val ratio = beats?.tempoRatio ?: 1.0
    val energy = if (autoMix) transitionEnergy(from, to, startMs, startMs + durationMs,
        cueMs, cueMs + (durationMs * ratio).roundToLong()) else EnergyStyle.Neutral
    val bassCenterMs = beats?.bassCenterMs(startMs, durationMs, forceBassMidpoint)
    val terminalBass = beats?.bassEndsOverlap(startMs, durationMs, forceBassMidpoint) == true
    val dropMix = terminalBass && beats?.dropMix == true
    private val blend = beats?.outgoingBeatPeriodMs?.let {
        PhraseBlend(durationMs, it, bassCenterMs, terminalBass, beats.inferredBass, dropMix, energy == EnergyStyle.Driving)
    }
    private val outMid = if (autoMix) Midrange.of(from) else null
    private val inMid = if (outMid != null) Midrange.of(to) else null
    val bassWidthMs get() = blend?.bassWidthMs
    private val compensation = if (autoMix && from?.audioLevels != null && to?.audioLevels != null)
        LoudnessCompensation.create(from.audioLevels, to.audioLevels, startMs, cueMs, durationMs, ratio) {
            gains(position(it))
        }
    else null

    private fun gains(position: Float) = if (beats == null) equalPowerGains(position) else mixGains(position)

    private fun position(progress: Float): Float {
        val base = blend?.position(progress) ?: progress
        return if (terminalBass || beats?.bars == 1) base else energy.shape(base, progress)
    }

    private fun midCut(progress: Float, incoming: Float, damping: Float): Float {
        val fallback = if (blend != null) 3f * damping else 0f
        val elapsed = progress.toDouble() * durationMs
        val outTime = startMs + elapsed.roundToLong()
        val inTime = cueMs + (elapsed * ratio).roundToLong()
        val a = outMid?.presence(outTime, false) ?: return fallback
        val b = inMid?.presence(inTime, true) ?: return fallback
        val audible = MixTempo.glideRate(0f, 1f, (incoming - 0.1f) / 0.8f)
        val cut = (3.6f * a * b * audible).coerceAtMost(4.5f)
        return fallback + (cut - fallback) * minOf(outMid.coverage(outTime), inMid.coverage(inTime))
    }

    data class Levels(val incoming: Float, val outgoing: Float, val bass: Pair<Float, Float>?, val highCut: Float, val midCutDb: Float)

    fun progressAt(elapsedMs: Long): Float = (elapsedMs.toFloat() / durationMs).coerceIn(0f, 1f)

    fun levels(progress: Float, bassPositionMs: Double): Levels {
        val position = position(progress)
        val (incoming, outgoing) = gains(position)
        // A common multiplier preserves the balance. Neither deck may exceed its solo volume.
        val gain = compensation?.gain(progress)?.coerceAtMost(1f / maxOf(incoming, outgoing)) ?: 1f
        val damping = when {
            blend != null -> MixTempo.glideRate(0f, 1f, (position - 0.16f) / 0.65f)
            autoMix -> outgoingDamping(progress)
            else -> 0f
        }
        return Levels((incoming * gain).coerceAtMost(1f), (outgoing * gain).coerceAtMost(1f),
            blend?.bassAt(bassPositionMs), damping, midCut(progress, incoming, damping))
    }
}

/** Measured quiet edges can guide a crossfade even when the two beat grids are incompatible. */
internal fun audibleEdges(
    plan: FadeWindow,
    durationMs: Long,
    incomingDurationMs: Long,
    from: TrackStructure?,
    to: TrackStructure?,
    minFadeMs: Long,
): FadeWindow {
    val tail = from?.takeIf { MixTempo.sameDuration(it.durationMs, durationMs) }?.let {
        it.audioLevels?.lastSoundMs?.takeIf { end -> end in 1 until durationMs && it.durationMs - end >= 250 }
    } ?: durationMs
    val intro = to?.takeIf { MixTempo.sameDuration(it.durationMs, incomingDurationMs) }?.audioLevels
        ?.firstSoundMs?.takeIf { it in 250 until incomingDurationMs } ?: 0
    val incomingAudibleMs = if (intro > 0) incomingDurationMs - intro else Long.MAX_VALUE
    val fadeMs = minOf(plan.fadeMs, tail / 3, incomingAudibleMs / 3)
    if (fadeMs < minFadeMs) return plan
    return plan.copy(startMs = tail - fadeMs, fadeMs = fadeMs, cueMs = intro,
        cueRecordingDurationMs = to?.durationMs?.takeIf { intro > 0 })
}

/** Bring up the incoming rhythm early and keep the outgoing rhythm present until the handoff. */
internal fun mixGains(progress: Float): Pair<Float, Float> {
    val x = progress.coerceIn(0f, 1f)
    val (incoming, outgoing) = equalPowerGains(x)
    val incomingPower = incoming * incoming
    val outgoingPower = outgoing * outgoing
    // The extra power peaks at 0.25 (+0.97 dB for uncorrelated tracks) and vanishes at both ends.
    val overlapPower = incomingPower * outgoingPower
    return sqrt(incomingPower + overlapPower * (1f - x)) to sqrt(outgoingPower + overlapPower * x)
}

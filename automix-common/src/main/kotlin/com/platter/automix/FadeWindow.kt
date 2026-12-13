package com.platter.automix

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

internal data class FadeWindow(
    val startMs: Long,
    val fadeMs: Long,
    val cueMs: Long = 0,
    val cueRecordingDurationMs: Long? = null,
    val incomingVocalMs: Long? = null,
    val vocalOverlap: Boolean = false,
    val releaseMs: Long? = null,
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

internal fun transitionBandGain(baseDb: Float, band: Int, bassGain: Float, damping: Float, clearMids: Boolean = false): Float {
    val lowGain = when (band) {
        0 -> bassGain.coerceAtLeast(0.1f)
        1 -> 0.2f + 0.8f * bassGain
        else -> 1f
    }
    val highCutDb = when (band) {
        3, 4 -> if (clearMids) 3f else 0f
        5 -> 4f
        6 -> 7f
        in 7..9 -> 9f
        else -> 0f
    }
    return (baseDb + 20f * log10(lowGain) - damping * highCutDb).coerceAtLeast(-20f)
}

/** Stage the entrance and release around the bass handoff on the outgoing media clock. */
internal class PhraseBlend(
    private val durationMs: Long,
    private val beatMs: Double,
    private val markedCenterMs: Double?,
    private val terminal: Boolean,
    private val outgoingVocal: Boolean,
    private val inferredBass: Boolean = false,
    localGrid: Boolean = false,
) {
    private val center = markedCenterMs ?: durationMs / 2.0
    // On the local grid we know the pulse but have no bar profiles or bass markers.
    // Avoid a sudden EQ swap in the middle of a quiet intro.
    private val gradual = localGrid && !outgoingVocal && !terminal && markedCenterMs == null
    val bassWidthMs = if (gradual) durationMs.toDouble()
        else if (terminal || markedCenterMs != null && !inferredBass) beatMs
        else minOf(4 * beatMs, durationMs / 2.0, 2 * center, 2 * (durationMs - center))

    private fun ease(elapsed: Double, span: Double): Float =
        MixTempo.glideRate(0f, 1f, (elapsed / span).toFloat())

    // Let the rhythm in over one bar. Under a vocal, save more of the rise for
    // the approach to the bass handoff so the last line stays in front.
    private fun entrance(elapsed: Double, span: Double, underVocal: Boolean = false): Float {
        val early = if (underVocal) 0.22f else 0.38f
        return early * ease(elapsed, minOf(4 * beatMs, span)) + (0.5f - early) * ease(elapsed, span)
    }

    fun position(progress: Float): Float {
        if (gradual) return progress.coerceIn(0f, 1f)
        val elapsed = progress.coerceIn(0f, 1f) * durationMs.toDouble()
        if (terminal) {
            if (outgoingVocal) {
                // Keep the last line clear. Introduce the pickup over the final bar and
                // finish the exchange in the last half beat, just before the new kick.
                val bar = minOf(4 * beatMs, durationMs.toDouble())
                val release = bar / 8
                return 0.04f * ease(elapsed, bar) +
                    0.24f * ease(elapsed - (durationMs - bar), bar - release) +
                    0.72f * ease(elapsed - (durationMs - release), release)
            }
            val release = durationMs - minOf(beatMs, durationMs / 4.0)
            return if (elapsed <= release) entrance(elapsed, release)
            else MixTempo.glideRate(0.5f, 1f, ((elapsed - release) / (durationMs - release)).toFloat())
        }
        return if (elapsed <= center) entrance(elapsed, center, outgoingVocal)
        else 1f - entrance(durationMs - elapsed, durationMs - center)
    }

    fun bassAt(elapsed: Double, incoming: Float, outgoing: Float): Pair<Float, Float> {
        val gains = bassGains(elapsed, durationMs, bassWidthMs, center, terminal)
        if (terminal) return gains
        if (markedCenterMs == null || inferredBass) {
            // The deck faders already reduce both bass lines. Ease the EQ cuts where
            // they overlap to recover unity power, without boosting either band.
            val a = incoming * gains.first
            val b = outgoing * gains.second
            val scale = sqrt(a * a + b * b).coerceIn(0.5f, 1f)
            return (gains.first / scale).coerceAtMost(1f) to (gains.second / scale).coerceAtMost(1f)
        }
        // Open the incoming lows during the pickup so the marked attack arrives unattenuated by EQ.
        return equalPowerGains(((elapsed - center + bassWidthMs) / bassWidthMs).toFloat()).first to gains.second
    }
}

/** The audible envelope, sampled on the outgoing deck's media clock by either player. */
internal class FadeEnvelope(
    private val durationMs: Long,
    private val autoMix: Boolean,
    private val beats: BeatMixPlan?,
    startMs: Long,
    forceBassMidpoint: Boolean,
    private val vocalOverlap: Boolean = false,
    private val releaseMs: Long? = null,
    lateVocal: Boolean = beats?.energy?.lateVocal == true,
) {
    private val useProfile = autoMix && !forceBassMidpoint && beats?.overlapMs?.let {
        kotlin.math.abs(beats.launchMs() - startMs) <= 500 && kotlin.math.abs(it - durationMs) <= 500
    } == true
    private val lateVocal = useProfile && lateVocal
    val bassCenterMs = beats?.bassCenterMs(startMs, durationMs, forceBassMidpoint)
    val terminalBass = beats?.bassEndsOverlap(startMs, durationMs, forceBassMidpoint) == true
    private val blend = beats?.outgoingBeatPeriodMs?.let {
        PhraseBlend(durationMs, it, bassCenterMs, terminalBass, beats.outgoingVocal, beats.inferredBass,
            localGrid = beats.overlapMs == null)
    }
    val bassWidthMs get() = if (lateVocal) durationMs * 0.3 else blend?.bassWidthMs
    val lateVocalExit get() = lateVocal

    data class Levels(val incoming: Float, val outgoing: Float, val bass: Pair<Float, Float>?, val highCut: Float)

    fun progressAt(elapsedMs: Long): Float = (elapsedMs.toFloat() / durationMs).coerceIn(0f, 1f)

    fun levels(progress: Float, bassPositionMs: Double): Levels {
        // Keep the normal preparation window, but shorten the audible exchange when
        // both singers are active. Center it on the attack aligned by the planner.
        val position = when {
            lateVocal -> vocalPosition(progress)
            autoMix && beats == null && releaseMs != null ->
                MixTempo.glideRate(0f, 1f, progress * durationMs / releaseMs.coerceIn(1, durationMs))
            autoMix && beats == null && vocalOverlap -> MixTempo.glideRate(0f, 1f, 2 * progress - 0.5f)
            else -> blend?.position(progress) ?: progress
        }
        val (incoming, outgoing) = if (beats == null) equalPowerGains(position) else mixGains(position)
        val damping = when {
            blend != null -> MixTempo.glideRate(0f, 1f, (position - 0.16f) / 0.65f)
            autoMix -> outgoingDamping(position)
            else -> 0f
        }
        val bass = if (lateVocal) equalPowerGains(vocalPosition((bassPositionMs / durationMs).toFloat()))
            else blend?.bassAt(bassPositionMs, incoming, outgoing)
        val energy = if (useProfile) beats?.energy?.at(progress) else null
        if (energy == null || bass == null) return Levels(incoming, outgoing, bass, damping)
        val lows = maxOf(bass.first, energy.keepIn) to maxOf(bass.second, energy.keepOut)
        return Levels((incoming * energy.gain).coerceAtMost(1f), (outgoing * energy.gain).coerceAtMost(1f), lows, damping)
    }

    // Let the pickup through quietly, then trade the two rhythms near the end of the line.
    private fun vocalPosition(x: Float) = MixTempo.glideRate(0f, 0.16f, x / 0.75f) +
        MixTempo.glideRate(0f, 0.84f, (x - 0.7f) / 0.3f)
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
        it.audioLevels?.lastSoundMs?.takeIf { end -> end in 1 until durationMs && it.durationMs - end >= 250 &&
            it.vocalTiming?.cutsEnding(end) != true }
    } ?: durationMs
    val intro = to?.takeIf { MixTempo.sameDuration(it.durationMs, incomingDurationMs) }?.let {
        it.audioLevels?.firstSoundMs?.takeIf { start -> start in 250 until incomingDurationMs &&
            it.vocalTiming?.skipsOpening(start) != true }
    } ?: 0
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

package com.platter.automix

import com.platter.search.RecordingMetadata
import kotlin.math.abs
import kotlin.math.roundToLong

internal object AutoMixPlanner {
    const val MIN_CROSSFADE_SECONDS = 1
    const val MAX_CROSSFADE_SECONDS = 10
    const val DEFAULT_CROSSFADE_SECONDS = 6
    const val DEFAULT_FADE_MS = DEFAULT_CROSSFADE_SECONDS * 1_000L
    const val MIN_FADE_MS = MIN_CROSSFADE_SECONDS * 1_000L
    const val PLAN_LEAD_MS = 1_000L
    const val PREWARM_MS = 10_000L
    const val CUE_TOLERANCE_MS = 85L
    const val PHASE_TOLERANCE_MS = 55L
    const val PREROLL_MS = 1_200L
    const val MIN_PREROLL_MS = 700L

    enum class CueStatus { READY, UNKNOWN_DURATION, NOT_SEEKABLE, DIFFERENT_RECORDING }

    fun standardFade(durationMs: Long, incomingDurationMs: Long?, wantedMs: Long = DEFAULT_FADE_MS): FadeWindow? {
        val fadeMs = minOf(wantedMs, durationMs / 3, incomingDurationMs?.takeIf { it > 0 }?.div(3) ?: Long.MAX_VALUE)
        return FadeWindow(durationMs - fadeMs, fadeMs).takeIf { fadeMs >= MIN_FADE_MS }
    }

    /** Allow for playback clock and startup delays on the shortest ordinary fades. */
    fun minimumPlayableCrossfadeMs(plannedMs: Long): Long = minOf(MIN_FADE_MS, plannedMs * 2 / 3)

    fun remainingFadeMs(window: FadeWindow, positionMs: Long): Long =
        minOf(window.fadeMs, window.startMs + window.fadeMs - positionMs)

    fun canStartFallback(window: FadeWindow, positionMs: Long): Boolean = remainingFadeMs(window, positionMs) >= MIN_FADE_MS

    fun keepPreparedFallback(prepared: FadeWindow, replacement: FadeWindow, positionMs: Long): Boolean =
        positionMs >= minOf(prepared.startMs, replacement.startMs) - PLAN_LEAD_MS && canStartFallback(prepared, positionMs)

    fun cueStatus(expectedDurationMs: Long, actualDurationMs: Long, seekable: Boolean, requiresSeek: Boolean): CueStatus = when {
        actualDurationMs <= 0 -> CueStatus.UNKNOWN_DURATION
        requiresSeek && !seekable -> CueStatus.NOT_SEEKABLE
        !MixTempo.sameDuration(expectedDurationMs, actualDurationMs) -> CueStatus.DIFFERENT_RECORDING
        else -> CueStatus.READY
    }

    fun matchesCue(actualMs: Long, cueMs: Long): Boolean = actualMs >= 0 && abs(actualMs - cueMs) <= CUE_TOLERANCE_MS

    fun beatMix(
        from: RecordingMetadata,
        to: RecordingMetadata,
        durationMs: Long,
        standard: FadeWindow,
        fromAnalysis: TrackStructure?,
        toAnalysis: TrackStructure?,
        earliestMs: Long,
    ): StructureMix.Selection {
        val advertised = to.duration?.times(1_000L)
        val options = TransitionRanking()
        val search = if (fromAnalysis != null && toAnalysis != null) {
            StructureMix.search(fromAnalysis, toAnalysis, durationMs, advertised, earliestMs, options)
        } else "server analysis unavailable for one or both tracks"
        val outgoing = fromAnalysis?.takeIf { MixTempo.sameDuration(it.durationMs, durationMs) }
        val incoming = toAnalysis?.takeIf { advertised != null && MixTempo.sameDuration(it.durationMs, advertised) }
        val native = shapedFade(outgoing, incoming, durationMs, advertised, standard, earliestMs)
        if (canStartFallback(native, earliestMs - PLAN_LEAD_MS)) {
            options.add(null, native, StructureMix.score(outgoing, incoming, durationMs, native, null))
        }
        val parts = incoming?.sections.orEmpty()
        val voices = VocalOverlap(outgoing, incoming)
        var rejection: String? = null
        for (candidate in LocalBeatGrid.candidates(from, to, durationMs, standard)) {
            val local = candidate.mix
            val launch = local.launchMs()
            val span = local.fadeDurationMs(launch, durationMs, standard.fadeMs)
            val cue = local.incomingStartMs
            val end = cue + (span * local.tempoRatio).roundToLong()
            val reason = when {
                launch < earliestMs -> "local beat cue already passed"
                span < MIN_FADE_MS -> "local beat overlap is too short"
                StructureMix.cutsIntro(parts, 0, cue) -> "local beat grid skips the opening vocal"
                incoming?.vocalTiming?.skipsOpening(cue) == true || outgoing?.vocalTiming?.cutsEnding(launch + span) == true ->
                    "local beat grid cuts timed lyrics"
                !voices.bothComplete && StructureMix.hasVocalOverlap(outgoing?.sections.orEmpty(), parts, launch, launch + span, cue, end) ->
                    "local beat grid overlaps vocals"
                else -> null
            }
            if (reason != null) {
                rejection = reason
                continue
            }
            val window = FadeWindow(launch, span, cue, local.incomingDurationMs)
            val plan = local.copy(timedVocalExit = outgoing?.vocalTiming?.sings(launch, launch + span) == true)
            val blend = plan.outgoingBeatPeriodMs?.let {
                PhraseBlend(span, it, null, false, plan.outgoingVocal, localGrid = true)
            }
            val score = StructureMix.score(outgoing, incoming, durationMs, window, plan, blend,
                timing = candidate.errorMs * 30, voices = voices)
            options.add(plan, window, score, "using the local beat grid, worst error ${candidate.errorMs.roundToLong()}ms")
        }
        val selection = options.select(if (rejection == null) search else "$search; rejected local candidate: $rejection")
        val mix = selection.mix ?: return selection
        if (mix.bars == null || outgoing == null || incoming == null) return selection
        val energy = TransitionEnergy.predict(outgoing, incoming, mix, checkNotNull(selection.window)) ?: return selection
        return selection.copy(mix = mix.copy(energy = energy))
    }

    fun shapedFade(
        from: TrackStructure?,
        to: TrackStructure?,
        durationMs: Long,
        incomingDurationMs: Long?,
        standard: FadeWindow,
        earliestMs: Long,
    ): FadeWindow {
        val advertised = incomingDurationMs ?: 0L
        val maximum = standardFade(durationMs, incomingDurationMs, MAX_CROSSFADE_SECONDS * 1_000L) ?: standard
        val edges = audibleEdges(maximum, durationMs, advertised, from, to, MIN_FADE_MS)
        return StructureMix.crossfade(from, to, durationMs, advertised, edges, earliestMs, MIN_FADE_MS)
    }

    fun prerollCue(mix: BeatMixPlan, positionMs: Long, wantedMs: Long = PREROLL_MS): Long {
        val availableMs = (mix.launchMs() - positionMs - PLAN_LEAD_MS).coerceAtLeast(0)
        val lead = minOf(mix.incomingStartMs, wantedMs, (availableMs * mix.tempoRatio).roundToLong())
        return mix.incomingStartMs - lead
    }
}

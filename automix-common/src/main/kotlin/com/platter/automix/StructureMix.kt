package com.platter.automix

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal object StructureMix {
    private val backing = setOf("intro", "inst", "solo", "outro", "break")
    private val vocals = setOf("verse", "chorus", "bridge")
    private val phraseBars = listOf(8, 4, 2, 1, 12, 16)
    private const val EARLY_HANDOFF_MS = 45_000L
    private const val MAX_VOCAL_OVERLAP_MS = 400L

    data class Selection(val mix: BeatMixPlan?, val detail: String, val window: FadeWindow? = null)

    private data class Phrase(val first: Int, val label: String?, val vocal: TrackSection? = null)
    private enum class PhraseResult { Compatible, Tempo, Grid, Vocals, SkippedAudio }

    // Measure the cut from the audible edge. Leave room for section timestamps rounded
    // to the nearest downbeat, but never jump over a verse to reach an instrumental.
    private const val MAX_INTRO_CUT_MS = 8_000L
    private const val MAX_OUTRO_CUT_MS = 16_000L
    private const val SECTION_TOLERANCE_MS = 900L

    private fun cutsMusic(parts: List<TrackSection>, start: Long, end: Long, limit: Long): Boolean =
        end - start > limit || parts.any {
            it.label in vocals && minOf(end, it.endMs) - maxOf(start, it.startMs) > SECTION_TOLERANCE_MS
        }

    fun cutsIntro(parts: List<TrackSection>, firstSound: Long, cue: Long) =
        cutsMusic(parts, firstSound, cue, MAX_INTRO_CUT_MS)

    fun isVocal(label: String?) = label in vocals

    private val pitchClasses = mapOf(
        "C" to 0, "C#" to 1, "Db" to 1, "D" to 2, "D#" to 3, "Eb" to 3, "E" to 4,
        "F" to 5, "F#" to 6, "Gb" to 6, "G" to 7, "G#" to 8, "Ab" to 8, "A" to 9,
        "A#" to 10, "Bb" to 10, "B" to 11,
    )

    fun plan(from: TrackStructure, to: TrackStructure, durationMs: Long, incomingDurationMs: Long?, earliestMs: Long): Selection {
        val options = TransitionRanking()
        val detail = search(from, to, durationMs, incomingDurationMs, earliestMs, options)
        return options.select(detail)
    }

    fun search(from: TrackStructure, to: TrackStructure, durationMs: Long, incomingDurationMs: Long?,
               earliestMs: Long, options: TransitionRanking): String {
        val advertised = incomingDurationMs ?: return "missing duration for the incoming track"
        if (!MixTempo.sameDuration(from.durationMs, durationMs) || !MixTempo.sameDuration(to.durationMs, advertised))
            return "analysis duration differs from the recording"
        val incoming = passages(to)
        val firstVocal = incoming.firstOrNull { it.label in vocals }
        val outgoing = passages(from)
        val inBars = to.downbeatsMs.orEmpty()
        val outBars = from.downbeatsMs.orEmpty()
        val inBeats = to.beatsMs.orEmpty()
        val outBeats = from.beatsMs.orEmpty()
        val bass = to.bassEntries
        val bassMarkers = bass?.takeIf { it.version in 1..2 }?.downbeatsMs.orEmpty().sorted()
        val bassStatus = when {
            bass == null -> "bass entries missing"
            bass.version !in 1..2 -> "bass entries version ${bass.version} unsupported"
            bassMarkers.isEmpty() -> "bass entries v${bass.version}: no sustained entries detected"
            else -> "bass entries v${bass.version}: ${bassMarkers.size} detected"
        }
        if (inBars.isEmpty() || outBars.isEmpty() || inBeats.isEmpty() || outBeats.isEmpty())
            return "missing beat grid; $bassStatus"
        val outLevels = from.barLevels?.takeIf { it.covers(outBars) }
        val inLevels = to.barLevels?.takeIf { it.covers(inBars) }
        val measuredBars = outLevels != null && inLevels != null
        val firstExit = maxOf(earliestMs, durationMs - minOf(90_000L, durationMs / 3))
        val exits = outgoing.filter { it.endMs >= firstExit && (it.label in backing || it.label in vocals) }
        val profileCost = overlapCostPerMs(from.audioMuse, to.audioMuse)
        val firstSound = to.audioLevels?.firstSoundMs?.takeIf { it in 0..to.durationMs } ?: 0
        val lastSound = from.audioLevels?.lastSoundMs?.takeIf { it in 0..durationMs } ?: durationMs
        val earlyLimit = minOf(EARLY_HANDOFF_MS, to.durationMs / 2)
        val boundaries = SearchStats()
        val early = SearchStats()
        val voices = VocalOverlap(from, to)

        fun consider(entry: Phrase, exit: Phrase, count: Int, pulse: Pulse, expanded: Boolean): PhraseResult {
            val cue = inBars[entry.first]
            val anchor = inBars[entry.first + count * pulse.inStep]
            val launch = outBars[exit.first]
            val end = outBars[exit.first + count * pulse.outStep]
            val overlap = end - launch
            if (cutsIntro(incoming, firstSound, cue) || cutsMusic(outgoing, end, lastSound, MAX_OUTRO_CUT_MS))
                return PhraseResult.SkippedAudio
            val rate = (anchor - cue).toDouble() / overlap
            if (rate !in MixTempo.supportedTempoRatios) return PhraseResult.Tempo
            val playbackRate = if (abs(anchor - cue - overlap) <= 15) 1.0 else rate
            val alignment = alignPulse(from, to, exit.first, entry.first, count, pulse, playbackRate)
                ?: return PhraseResult.Grid
            val advance = alignment.advanceMs
            val start = cue + advance
            val stop = anchor + advance
            val actualLaunch = end - ((anchor - cue) / playbackRate).roundToLong()
            if (actualLaunch < earliestMs || end - actualLaunch < AutoMixPlanner.MIN_FADE_MS ||
                start < 0 || stop > to.durationMs || cutsIntro(incoming, firstSound, start)) return PhraseResult.SkippedAudio
            if (from.vocalTiming?.cutsEnding(end) == true || to.vocalTiming?.skipsOpening(start) == true)
                return PhraseResult.SkippedAudio
            if (!voices.bothComplete && hasVocalOverlap(outgoing, incoming, actualLaunch, end, start, stop))
                return PhraseResult.Vocals
            val timedExit = from.vocalTiming?.sings(actualLaunch, end) == true
            if (count > 8 && (timedExit || to.vocalTiming?.sings(start, stop) == true ||
                    clipsVocal(outgoing, launch, end) || clipsVocal(incoming, cue, anchor))) return PhraseResult.Vocals
            if (count > 8 && (alignment.gridErrorMs > 20 || alignment.afterMs > 20)) return PhraseResult.Grid

            val endsAtFirstVocal = entry.vocal != null && entry.vocal == firstVocal
            val vocalBonus = if (!endsAtFirstVocal) 0 else if (!expanded && !measuredBars) 6_000 else 3_000
            val period = overlap.toDouble() / alignment.beats
            // A chorus can also carry the beat up to a drop. Require measured bass on
            // the outgoing side and a clear low-band onset across the incoming boundary.
            val outEnd = exit.first + count * pulse.outStep
            val inEnd = entry.first + count * pulse.inStep
            val vocalExit = timedExit || isVocal(exit.label)
            // Only tuck a short pickup under the last line, never a long intro.
            val vocalPickup = vocalExit && count * pulse.inStep <= 4 && outgoing.any {
                it.label == exit.label && abs(it.endMs - end) <= 90
            } && to.vocalTiming?.sings(start, stop) != true &&
                (outLevels?.lowDb?.getOrNull(outEnd - 1) ?: -60) >= -6 &&
                (inLevels?.lowDb?.getOrNull(inEnd - 1) ?: 0) <= -12 &&
                (inLevels?.lowDb?.getOrNull(inEnd) ?: -60) >= -6
            val instrumentalTail = !vocalExit && exit.label in backing && outgoing.none {
                it.label in vocals && it.startMs < end - 90 && it.endMs > end - period
            }
            val terminalBass = (vocalPickup || instrumentalTail) && bass?.version == 2 &&
                nearest(bassMarkers, anchor, 45) != null &&
                from.vocalTiming?.sings(end - period.roundToLong(), end) != true &&
                end - period < lastSound &&
                localRhythm(from, end - 2 * period.roundToLong(), end).any { it.measured &&
                    it.timeMs in (end - 2 * period.roundToLong())..end } &&
                !locallyQuiet(from.audioLevels, end - period.roundToLong(), end)
            val bassChoice = bassHandoff(bassMarkers, inBars, entry.first, outBars, exit.first, count, pulse,
                period, terminalBass, vocalExit, outLevels, inLevels)
            val center = bassChoice.outgoingMs
            val plan = BeatMixPlan(end, stop, start, to.durationMs, playbackRate, entry.label, exit.label, overlap,
                count * pulse.outStep, advance, period, center, bassChoice.inferred, timedVocalExit = timedExit)
            val window = FadeWindow(actualLaunch, plan.fadeDurationMs(actualLaunch, durationMs, overlap), start, to.durationMs)
            val tempoHint = tempoCost(from.audioMuse?.tempoBpm, alignment.beats * pulse.outStep * 60_000.0 / overlap) +
                tempoCost(to.audioMuse?.tempoBpm, alignment.beats * pulse.inStep * 60_000.0 / (anchor - cue))
            val timing = maxOf(alignment.gridErrorMs, alignment.afterMs) * 50 +
                (alignment.afterMs - 20).coerceAtLeast(0.0) * overlap / 40
            val arrangement = bassChoice.layerCost + profileCost * (overlap - 8_000).coerceAtLeast(0) +
                (if (exit.label in vocals) 3_000 else 0) - (if (entry.vocal != null) 2_000 else 0) -
                (if (bassChoice.markerMs != null) 2_000 else 0) - vocalBonus
            val score = score(from, to, durationMs, window, plan, bassChoice.blend, tempoHint, timing, arrangement, voices)
            val detail = listOfNotNull(
                "pulse $pulse, ${alignment.attacks} paired attacks",
                alignment.beforeMs?.let { "p95 ${it.roundToInt()} -> ${alignment.afterMs.roundToInt()}ms" },
                "handoff at first vocal (${stop}ms)".takeIf { endsAtFirstVocal },
                "audio attack correction ${advance}ms".takeIf { advance != 0L },
                when {
                    bassChoice.inferred -> "bass from bar levels at ${center}ms"
                    center != null -> "bass entry at ${bassChoice.markerMs}ms maps to ${center}ms"
                    bassMarkers.any { it in cue..anchor } -> "no usable bass entry away from the overlap edge"
                    bassMarkers.isNotEmpty() -> "no bass entry in the selected overlap"
                    else -> null
                },
            ).joinToString("; ")
            options.add(plan, window, score, detail)
            return PhraseResult.Compatible
        }

        for (count in phraseBars) {
            for (pulse in Pulse.values()) {
                if (pulse != Pulse.Normal && (count > 8 || from.beatOffsetsMs == null || to.beatOffsetsMs == null)) continue
                val outCount = count * pulse.outStep
                val inCount = count * pulse.inStep
                val usualEntries = entryPhrases(incoming, inBars, inCount, to.durationMs).toList()
                val usualExits = exitPhrases(exits, outBars, outCount, firstExit, durationMs)
                val entries = (usualEntries + earlyPhrases(incoming, inBars, inCount, earlyLimit)).distinctBy { it.first }
                val alternatives = (usualExits + tailPhrases(exits, outBars, outCount, firstExit, lastSound, durationMs))
                    .distinctBy { it.first }
                for (entry in entries) {
                    for (exit in alternatives) {
                        val expanded = entry !in usualEntries || exit !in usualExits
                        val stats = if (expanded) early else boundaries
                        val result = consider(entry, exit, count, pulse, expanded)
                        stats.record(result, outBars[exit.first], outBars[exit.first + outCount],
                            inBars[entry.first], inBars[entry.first + inCount])
                    }
                }
            }
        }
        return listOfNotNull(
            "boundaries: $boundaries", "early search: $early", bassStatus,
            "bar-level bass and presence available".takeIf { measuredBars },
            "timed vocal regions ${from.vocalTiming?.words?.size ?: 0}/${to.vocalTiming?.words?.size ?: 0}"
                .takeIf { from.vocalTiming != null || to.vocalTiming != null },
            "AudioMuse features available".takeIf { from.audioMuse != null || to.audioMuse != null },
            "local loudness available".takeIf { from.audioLevels != null || to.audioLevels != null },
        ).joinToString("; ")
    }

    private class SearchStats {
        private val counts = IntArray(PhraseResult.values().size)
        private var firstRejected: String? = null

        fun record(result: PhraseResult, launch: Long, end: Long, cue: Long, anchor: Long) {
            counts[result.ordinal]++
            if (result != PhraseResult.Compatible && firstRejected == null)
                firstRejected = "first rejection: $result at $launch..${end}ms -> $cue..${anchor}ms"
        }

        override fun toString(): String {
            fun total(result: PhraseResult) = counts[result.ordinal]
            return "${total(PhraseResult.Compatible)} compatible, ${total(PhraseResult.Tempo)} outside the tempo limit, " +
                "${total(PhraseResult.Grid)} grid, ${total(PhraseResult.Vocals)} vocals, " +
                "${total(PhraseResult.SkippedAudio)} candidates would skip music" +
                firstRejected?.let { " ($it)" }.orEmpty()
        }
    }

    fun score(from: TrackStructure?, to: TrackStructure?, durationMs: Long, window: FadeWindow, beats: BeatMixPlan?,
              blend: PhraseBlend? = null, tempoHint: Double = 0.0, timing: Double = 0.0, arrangement: Double = 0.0,
              voices: VocalOverlap = VocalOverlap(from, to)): TransitionScore {
        val first = to?.audioLevels?.firstSoundMs?.takeIf { it in 0..to.durationMs } ?: 0L
        val last = from?.audioLevels?.lastSoundMs?.takeIf { it in 0..durationMs } ?: durationMs
        val end = window.startMs + window.fadeMs
        val rate = beats?.tempoRatio ?: 1.0
        val anchor = window.cueMs + (window.fadeMs * rate).roundToLong()
        val skipped = (last - end).coerceAtLeast(0) + (window.cueMs - first).coerceAtLeast(0)
        val trimmedSilence = durationMs - maxOf(last, end) + minOf(window.cueMs, first)
        val quiet = (end - maxOf(window.startMs, last)).coerceAtLeast(0) +
            (minOf(anchor, first) - window.cueMs).coerceAtLeast(0) / rate
        val levels = levelCost(from?.audioLevels, to?.audioLevels, window.startMs, end, window.cueMs, anchor, blend, window.releaseMs)
        // Reward only audible, synchronized time. A longer overlap eventually stops helping.
        val reward = if (beats == null) 0.0 else (window.fadeMs - quiet).coerceIn(0.0, 12_000.0) -
            2 * (window.fadeMs - 18_000L).coerceAtLeast(0)
        val vocalCost = voices.cost(window.startMs, end, window.cueMs, rate, blend, window.vocalOverlap)
        return TransitionScore(skipped, trimmedSilence, quiet, levels, tempoChangeCost(rate, window.fadeMs) + tempoHint,
            timing, vocalCost + if (window.vocalOverlap) 3_000 else 0, arrangement - reward)
    }

    /** Pick section boundaries for a fade at native speed, even when the grids cannot be mixed. */
    fun crossfade(from: TrackStructure?, to: TrackStructure?, durationMs: Long, advertisedMs: Long, window: FadeWindow, earliestMs: Long, minFadeMs: Long): FadeWindow {
        val edges = window.shortFallback()
        val outgoing = from?.takeIf { MixTempo.sameDuration(it.durationMs, durationMs) }
        val incoming = to?.takeIf { MixTempo.sameDuration(it.durationMs, advertisedMs) }
        val incomingDuration = incoming?.durationMs ?: 0L
        val incomingParts = incoming?.let(::passages).orEmpty()
        val firstWord = incoming?.vocalTiming?.takeIf { it.complete }?.words?.firstOrNull()?.start
        val firstVocal = (firstWord ?: incomingParts.firstOrNull { it.label in vocals }?.startMs)?.takeIf {
            it >= edges.cueMs + minFadeMs && it <= minOf(120_000L, incomingDuration / 2)
        }
        val introEnd = incomingParts.firstOrNull()?.takeIf { it.label in backing && it.startMs <= edges.cueMs + 1_000 }?.endMs
        val tail = edges.startMs + edges.fadeMs
        val firstExit = maxOf(earliestMs, durationMs - minOf(90_000L, durationMs / 3))
        val outgoingParts = outgoing?.let(::passages).orEmpty()
        val voices = VocalOverlap(outgoing, incoming)
        fun overlapsSections(start: Long, end: Long, cue: Long) = !voices.bothComplete &&
            hasVocalOverlap(outgoingParts, incomingParts, start, end, cue, cue + end - start)
        fun clipsWords(cue: Long, end: Long) = incoming?.vocalTiming?.skipsOpening(cue) == true ||
            outgoing?.vocalTiming?.cutsEnding(end) == true
        val exits = outgoingParts.filter { it.endMs > firstExit && (it.label in backing || it.label in vocals) }
        val introLength = (firstVocal ?: introEnd)?.minus(edges.cueMs)
        val preferred = minOf(introLength ?: window.fadeMs, window.fadeMs)
        var best: FadeWindow? = null
        var bestCost = Double.POSITIVE_INFINITY
        for (exit in exits + TrackSection(firstExit, tail, null)) {
            val end = minOf(exit.endMs, tail)
            if (cutsMusic(outgoingParts, end, tail, MAX_OUTRO_CUT_MS)) continue
            val room = minOf(preferred, end - maxOf(firstExit, exit.startMs))
            if (room < minFadeMs) continue
            val short = minOf(room, edges.fadeMs)
            val spans = if (outgoing?.audioLevels?.momentaryLufs != null || incoming?.audioLevels?.momentaryLufs != null) {
                (room downTo short step 500).toList() + short
            } else listOf(short)
            for (overlap in spans.distinct()) {
                val start = end - overlap
                val vocal = firstVocal?.takeUnless { cutsIntro(incomingParts, edges.cueMs, it - overlap) ||
                    incoming?.vocalTiming?.skipsOpening(it - overlap) == true }
                val cue = vocal?.minus(overlap) ?: edges.cueMs
                if (clipsWords(cue, end) || overlapsSections(start, end, cue)) continue
                // At native speeds, extend the overlap only when one deck is quiet enough to stay in the background.
                if (overlap > short && !locallyQuiet(outgoing?.audioLevels, start, end) &&
                    !locallyQuiet(incoming?.audioLevels, cue, cue + overlap)) continue
                val voicesCost = voices.cost(start, end, cue, 1.0)
                val cost = (tail - end) + (cue - edges.cueMs) + 2 * (room - overlap) + voicesCost +
                    levelCost(outgoing?.audioLevels, incoming?.audioLevels, start, end, cue, cue + overlap) +
                    when (exit.label) {
                        null -> 4_000
                        in vocals -> 3_000
                        else -> 0
                    }
                if (cost >= bestCost) continue
                bestCost = cost
                best = edges.copy(startMs = start, fadeMs = overlap, cueMs = cue,
                    cueRecordingDurationMs = incoming?.durationMs?.takeIf { cue > 0 }, incomingVocalMs = vocal,
                    vocalOverlap = voicesCost > NARROW_VOCAL_COST)
            }
        }
        // If neither a section boundary nor the audible edge avoids two singers,
        // the player can still narrow the exchange around the middle of the fade.
        val selected = best ?: edges.copy(vocalOverlap = overlapsSections(edges.startMs, tail, edges.cueMs) ||
            voices.cost(edges.startMs, tail, edges.cueMs, 1.0) > NARROW_VOCAL_COST)
        if (outgoing != null && incoming != null && selected.incomingVocalMs == null) {
            val adjusted = decayFade(selected, outgoing, incoming, earliestMs, window.fadeMs)
            if (adjusted != null) {
                val stop = adjusted.startMs + adjusted.fadeMs
                val cue = adjusted.cueMs
                val conflict = overlapsSections(adjusted.startMs, stop, cue) ||
                    voices.cost(adjusted.startMs, stop, cue, 1.0) > NARROW_VOCAL_COST
                if (!cutsMusic(outgoingParts, stop, tail, MAX_OUTRO_CUT_MS) && !clipsWords(cue, stop) &&
                    (!conflict || selected.vocalOverlap)) return adjusted
            }
        }
        if (selected.fadeMs > edges.fadeMs || outgoing == null || incoming == null) return selected
        val end = selected.startMs + selected.fadeMs
        val outAttacks = localRhythm(outgoing, selected.startMs - 120, end)
        val inAttacks = localRhythm(incoming, selected.cueMs, selected.cueMs + selected.fadeMs + 160)
        if (outAttacks.isEmpty() || inAttacks.isEmpty()) return selected

        // With two active grids, a shorter overlap limits drift at native speeds. Align the
        // attacks nearest the gain crossover, where the two tracks are equally loud.
        val short = minOf(selected.fadeMs, maxOf(minFadeMs, 1_200L))
        val endMoves = if (selected.incomingVocalMs != null) 0L..120L step 10 else 0L..0L
        val spans = ((short..selected.fadeMs step 10).toList() + selected.fadeMs).distinct()
        var bestRhythm = selected
        var bestRhythmCost = Double.POSITIVE_INFINITY
        for (moveEnd in endMoves) {
            val stop = end - moveEnd
            if (moveEnd > 0 && clipsVocal(outgoingParts, stop, end)) continue
            for (span in spans) {
                val start = stop - span
                if (start < earliestMs) continue
                val baseCue = selected.incomingVocalMs?.minus(span) ?: selected.cueMs
                val cross = closestAttack(outAttacks, start + span / 2) - start
                val hit = closestAttack(inAttacks, baseCue + cross)
                val alignedCue = if (selected.incomingVocalMs == null) (hit - baseCue - cross).coerceIn(0L, 160L) else 0L
                for (move in listOf(0L, alignedCue).distinct()) {
                    val cue = baseCue + move
                    if (cue + span > incomingDuration || cutsIntro(incomingParts, edges.cueMs, cue) ||
                        (move > 0 && clipsVocal(incomingParts, baseCue, cue)) ||
                        clipsWords(cue, stop) || overlapsSections(start, stop, cue)) continue
                    // Require corroborating loudness evidence before treating the lack of measured attacks as a quiet deck.
                    val outHits = outAttacks.any { it.measured && it.timeMs in start..stop }
                    val inHits = inAttacks.any { it.measured && it.timeMs in cue..(cue + span) }
                    val oneRhythm = (outHits && !inHits && locallyQuiet(incoming.audioLevels, cue, cue + span)) ||
                        (inHits && !outHits && locallyQuiet(outgoing.audioLevels, start, stop))
                    val phaseCost = if (oneRhythm) -200L else abs(hit - cue - cross)
                    val voicesCost = voices.cost(start, stop, cue, 1.0)
                    val cost = phaseCost + (span - short) / 2.0 + move / 4.0 + moveEnd / 4.0 + voicesCost
                    if (cost >= bestRhythmCost) continue
                    bestRhythmCost = cost
                    bestRhythm = selected.copy(startMs = start, fadeMs = span, cueMs = cue,
                        vocalOverlap = voicesCost > NARROW_VOCAL_COST,
                        cueRecordingDurationMs = incomingDuration.takeIf { cue > 0 })
                }
            }
        }
        return bestRhythm
    }

    // About 100 ms of simultaneous words at equal power. A single line hint cannot trigger this.
    private const val NARROW_VOCAL_COST = 1_200.0

    private fun clipsVocal(sections: List<TrackSection>, start: Long, end: Long): Boolean =
        sections.any { it.label in vocals && it.startMs < end && it.endMs > start }

    private data class Attack(val timeMs: Long, val measured: Boolean)

    private fun localRhythm(track: TrackStructure, start: Long, end: Long): List<Attack> {
        val beats = track.beatsMs.orEmpty()
        val from = nearest(beats, start, 850) ?: return emptyList()
        val to = nearest(beats, end, 850) ?: return emptyList()
        if (to - from < 2 || (from + 1..to).any { beats[it] - beats[it - 1] !in 240L..850L }) return emptyList()
        return (from..to).map { i ->
            val offset = track.beatOffsetsMs?.getOrNull(i)?.takeIf { it in -65L..85L }
            Attack(beats[i] + (offset ?: 0L), offset != null)
        }
    }

    private fun closestAttack(attacks: List<Attack>, targetMs: Long): Long = attacks.minBy {
        abs(it.timeMs - targetMs) + if (it.measured) 0 else 65
    }.timeMs

    private fun locallyQuiet(levels: TrackAudioLevels?, start: Long, end: Long): Boolean {
        val outside = maxOf(levels?.at(start - 1_500) ?: return false, levels.at(end + 1_500) ?: return false)
        return listOf(start + (end - start) / 4, (start + end) / 2, end - (end - start) / 4).all { time ->
            val level = levels.at(time) ?: return false
            level < -48 || outside - level >= 9
        }
    }

    private fun levelCost(from: TrackAudioLevels?, to: TrackAudioLevels?, launch: Long, end: Long, cue: Long, anchor: Long,
                          blend: PhraseBlend? = null, releaseMs: Long? = null): Double {
        val before = from?.at(launch - 500) ?: return 0.0
        val after = to?.at(anchor + 500) ?: return 0.0
        // Keep the eighths and subdivide long fades down to the cached loudness resolution.
        val intervals = maxOf((end - launch - 1) / from.stepMs, (anchor - cue - 1) / to.stepMs)
        val steps = 8 * (1 + intervals / 8).coerceIn(1, 16).toInt()
        var worst = 0.0
        var jump = 0.0
        var previous = 0.0
        for (step in 1 until steps) {
            val out = from.at(launch + (end - launch) * step / steps) ?: continue
            val incoming = to.at(cue + (anchor - cue) * step / steps) ?: continue
            val progress = step.toFloat() / steps
            val (inGain, outGain) = when {
                blend != null -> mixGains(blend.position(progress))
                releaseMs != null -> equalPowerGains(MixTempo.glideRate(0f, 1f, progress * (end - launch) / releaseMs))
                else -> equalPowerGains(progress)
            }
            // Compare each deck with the nearby solo audio so ReplayGain does not need to be known here.
            val outPower = 10.0.pow((out - before).coerceIn(-24.0, 24.0) / 10) * outGain * outGain
            val inPower = 10.0.pow((incoming - after).coerceIn(-24.0, 24.0) / 10) * inGain * inGain
            val level = 10 * log10(outPower + inPower)
            worst = maxOf(worst, abs(level))
            jump = maxOf(jump, abs(level - previous))
            previous = level
        }
        jump = maxOf(jump, abs(previous))
        return (worst - 2.0).coerceIn(0.0, 8.0) * 800 + (jump - 3.0).coerceIn(0.0, 6.0) * 200
    }

    // AudioMuse can fold a track's tempo by an octave. A local tempo change is also plausible,
    // so favour agreement gently after the actual beat grid has already passed its checks.
    private fun tempoCost(hint: Double?, local: Double): Double {
        if (hint == null || hint !in 1.0..600.0) return 0.0
        val nearest = minOf(abs(local - hint), abs(local - hint * 2), abs(local - hint / 2))
        return (nearest / local - 0.03).coerceIn(0.0, 0.12) * 10_000
    }

    private fun overlapCostPerMs(from: AudioMuseFeatures?, to: AudioMuseFeatures?): Double {
        if (from == null || to == null) return 0.0
        val keyCost = if (harmonicClash(from, to)) 1.25 else 0.0
        val fromEnergy = from.energy?.takeIf { it in 0.0..1.0 }
        val toEnergy = to.energy?.takeIf { it in 0.0..1.0 }
        val energyCost = if (fromEnergy != null && toEnergy != null) abs(fromEnergy - toEnergy) * 0.75 else 0.0
        return keyCost + energyCost
    }

    /** Compare the vocal section intervals on the outgoing deck's timeline. */
    fun hasVocalOverlap(outgoing: List<TrackSection>, incoming: List<TrackSection>, launch: Long, end: Long,
                        cue: Long, anchor: Long): Boolean {
        val duration = end - launch
        if (duration <= 0 || anchor <= cue) return false
        val rate = (anchor - cue).toDouble() / duration
        // The other deck is quiet at either edge. Allow for uncertainty in section timestamps there.
        val margin = minOf(duration / 8, 500L)
        var total = 0L
        for (from in outgoing) {
            if (from.label !in vocals) continue
            val start = maxOf(from.startMs, launch + margin)
            val stop = minOf(from.endMs, end - margin)
            if (stop <= start) continue
            for (to in incoming) {
                if (to.label !in vocals || to.startMs >= anchor || to.endMs <= cue) continue
                val inStart = launch + ((to.startMs - cue) / rate).roundToLong()
                val inEnd = launch + ((to.endMs - cue) / rate).roundToLong()
                total += (minOf(stop, inEnd) - maxOf(start, inStart)).coerceAtLeast(0)
                if (total > MAX_VOCAL_OVERLAP_MS) return true
            }
        }
        return false
    }

    private fun harmonicClash(from: AudioMuseFeatures, to: AudioMuseFeatures): Boolean {
        val a = pitchClasses[from.key] ?: return false
        val b = pitchClasses[to.key] ?: return false
        val fromScale = from.scale?.takeIf { it == "major" || it == "minor" } ?: return false
        val toScale = to.scale?.takeIf { it == "major" || it == "minor" } ?: return false
        val distance = (b - a + 12) % 12
        if (fromScale == toScale) return distance != 0 && distance != 5 && distance != 7
        // Relative minor is three semitones below the major tonic.
        return distance != if (fromScale == "major") 9 else 3
    }

    private fun entryPhrases(sections: List<TrackSection>, bars: List<Long>, count: Int, durationMs: Long) = sequence {
        val lastCue = minOf(75_000L, durationMs / 2)
        for ((i, intro) in sections.withIndex()) {
            if (intro.label !in backing || intro.startMs > lastCue) continue
            val vocal = sections.getOrNull(i + 1)?.takeIf {
                it.label in vocals && adjacent(intro, it) && it.endMs - it.startMs >= 6_000 &&
                    it.startMs <= minOf(120_000L, durationMs / 2)
            }
            val vocalBar = vocal?.let { nearest(bars, it.startMs, 900) }
            // Try both the start of the instrumental passage and a phrase leading directly into the vocal.
            val firstBar = bars.indexOfFirst { it >= intro.startMs - 90 }
            for (first in listOfNotNull(firstBar, vocalBar?.minus(count)).distinct()) {
                if (first < 0 || first + count >= bars.size) continue
                val cue = bars[first]
                val anchor = bars[first + count]
                if (cue < maxOf(0, intro.startMs - 900) || cue > lastCue ||
                    anchor > intro.endMs + 900 || anchor - cue !in minSpanMs(count)..48_000L) continue
                val vocalAtHandoff = vocal?.takeIf { first + count == vocalBar }
                yield(Phrase(first, vocalAtHandoff?.label ?: intro.label, vocalAtHandoff))
            }
        }
    }

    /** Try four-bar boundaries near the start, including phrases that overlap a vocal passage. */
    private fun earlyPhrases(sections: List<TrackSection>, bars: List<Long>, count: Int, limit: Long): List<Phrase> {
        val boundaries = sections.mapNotNull { section ->
            if (section.label !in backing && section.label !in vocals) return@mapNotNull null
            nearest(bars, section.startMs, 900)?.let { it to section }
        }
        return buildList {
            for (handoff in count until bars.size) {
                val end = bars[handoff]
                if (end > limit) break
                val first = handoff - count
                val cue = bars[first]
                if (end - cue !in minSpanMs(count)..48_000L) continue
                val (boundary, section) = boundaries.lastOrNull { (index, _) -> index <= handoff } ?: continue
                if ((handoff - boundary) % minOf(count, 4) != 0 || end > section.endMs + 900) continue
                val start = boundaries.lastOrNull { (index, _) -> index <= first }?.second ?: continue
                if (cue > start.endMs + 900) continue
                val vocal = section.takeIf { handoff == boundary && it.label in vocals }
                add(Phrase(first, vocal?.label ?: start.label, vocal))
            }
        }
    }

    /** Also allow a tail phrase to cross section boundaries if it lands on a later boundary. */
    private fun tailPhrases(sections: List<TrackSection>, bars: List<Long>, count: Int, earliestMs: Long,
                            audibleEndMs: Long, durationMs: Long): List<Phrase> {
        val boundaries = (sections.map { it.endMs } + audibleEndMs).distinct()
        return boundaries.mapNotNull { target ->
            if (sections.none { target in it.startMs..(it.endMs + SECTION_TOLERANCE_MS) }) return@mapNotNull null
            val handoff = nearest(bars, target, 900) ?: return@mapNotNull null
            val first = handoff - count
            if (first < 0 || bars[first] < earliestMs || bars[handoff] !in (bars[first] + 1)..durationMs) return@mapNotNull null
            val start = sections.lastOrNull { bars[first] in (it.startMs - 900) until it.endMs } ?: return@mapNotNull null
            Phrase(first, start.label)
        }
    }

    private fun exitPhrases(sections: List<TrackSection>, bars: List<Long>, count: Int, earliestMs: Long, durationMs: Long) =
        buildList {
            for (exit in sections) {
                val instrumental = exit.label in backing
                if (!instrumental && count > 4) continue
                // A vocal exit finishes on its boundary. An instrumental exit can blend on any full phrase.
                val first = if (instrumental) bars.indexOfFirst { it >= exit.startMs - 90 }
                    else (nearest(bars, exit.endMs, 900) ?: continue) - count
                if (first < 0) continue
                val starts = if (instrumental) first..(bars.lastIndex - count) step 4 else first..first
                for (j in starts) {
                    val launch = bars[j]
                    val end = bars[j + count]
                    if (launch >= exit.endMs || end > minOf(exit.endMs + 900, durationMs)) break
                    if (launch >= maxOf(earliestMs, exit.startMs - 900) && end > launch) add(Phrase(j, exit.label))
                }
            }
        }

    /** The analyser often splits one continuous instrumental bed into several adjacent sections. */
    private fun passages(track: TrackStructure): List<TrackSection> {
        val result = mutableListOf<TrackSection>()
        for (part in track.sections.orEmpty().sortedBy { it.startMs }) {
            if (part.startMs < 0 || part.endMs !in (part.startMs + 1)..track.durationMs) continue
            val last = result.lastOrNull()
            if (last != null && adjacent(last, part) && last.label in backing && part.label in backing)
                result[result.lastIndex] = last.copy(endMs = part.endMs)
            else result.add(part)
        }
        return result
    }

    private fun adjacent(a: TrackSection, b: TrackSection) = abs(a.endMs - b.startMs) <= 1_000

    private fun minSpanMs(bars: Int): Long = when (bars) {
        1 -> AutoMixPlanner.MIN_FADE_MS
        2 -> 1_920L
        else -> 4_000L
    }
}

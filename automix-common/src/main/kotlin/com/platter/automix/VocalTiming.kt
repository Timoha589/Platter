package com.platter.automix

import kotlin.math.pow
import kotlin.math.roundToLong

/** Derived only from the main lyric layer requested by recording ID. No text is retained. */
internal class VocalTiming private constructor(
    val words: List<Span>,
    val hints: List<Long>,
    val complete: Boolean,
) {
    data class Cue(val line: Int?, val start: Int?, val end: Int?)
    data class Span(val start: Long, val end: Long)

    fun skipsOpening(cue: Long) = words.firstOrNull()?.let { cue > it.start } == true
    fun cutsEnding(end: Long) = words.lastOrNull()?.let { end < it.end } == true
    fun sings(start: Long, end: Long): Boolean =
        words.getOrNull(words.firstAfter(start))?.let { it.start < end } == true

    companion object {
        fun from(durationMs: Long, kind: String?, synced: Boolean, offsetMs: Int,
                 lineStarts: List<Int?>, cues: List<Cue>): VocalTiming? {
            if (!synced || durationMs <= 0 || kind != null && !kind.equals("main", true)) return null
            val words = mutableListOf<Span>()
            val hints = mutableSetOf<Long>()
            val covered = mutableSetOf<Int>()
            var partial = false
            // The player displays a word at playbackPosition + offset == word.start.
            fun media(ms: Int) = ms.toLong() - offsetMs
            for (cue in cues) {
                val index = cue.line
                val start = cue.start
                if (index == null || index !in lineStarts.indices || start == null || start < 0) {
                    partial = true
                    continue
                }
                val time = media(start)
                if (time >= durationMs) return null
                val end = cue.end
                // Some servers fill the last end from the next line, including the whole pause.
                if (end == null || end <= start || (end == lineStarts.getOrNull(index + 1) && end - start > 1_200)) {
                    if (time >= 0) hints.add(time)
                    partial = true
                    continue
                }
                if (media(end) > durationMs) return null
                if (media(end) <= 0) continue
                words.add(Span(time.coerceAtLeast(0), media(end)))
                covered.add(index)
            }
            for ((index, start) in lineStarts.withIndex()) {
                if (start == null || start < 0) continue
                val time = media(start)
                if (time >= durationMs) return null
                if (index !in covered && time >= 0) hints.add(time)
            }
            if (words.isEmpty() && hints.isEmpty()) return null
            // Duets and overlapping syllables must not count twice.
            val merged = mutableListOf<Span>()
            for (word in words.sortedBy { it.start }) {
                val last = merged.lastOrNull()
                if (last == null || last.end < word.start) merged.add(word)
                else if (word.end > last.end) merged[merged.lastIndex] = Span(last.start, word.end)
            }
            return VocalTiming(merged, hints.sorted(), !partial && covered.size == lineStarts.size)
        }
    }
}

// Exact intervals are sorted and merged. The planner probes many windows near the end of a song.
private fun List<VocalTiming.Span>.firstAfter(time: Long): Int {
    val hit = binarySearchBy(time) { it.end }
    return if (hit >= 0) hit + 1 else -hit - 1
}

/** Measure simultaneous singing on the outgoing clock, weighted by the two audible gains. */
internal class VocalOverlap(private val from: TrackStructure?, private val to: TrackStructure?) {
    private val timed = from?.vocalTiming != null || to?.vocalTiming != null
    val bothComplete = from?.vocalTiming?.complete == true && to?.vocalTiming?.complete == true

    private fun regions(track: TrackStructure?): List<VocalTiming.Span> {
        if (!timed || track == null) return emptyList()
        val words = track.vocalTiming?.words
        if (!words.isNullOrEmpty()) return words
        return track.sections.orEmpty().filter { StructureMix.isVocal(it.label) && it.endMs > it.startMs }
            .sortedBy { it.startMs }.map { VocalTiming.Span(it.startMs, it.endMs) }
    }
    private val outgoing = regions(from)
    private val incoming = regions(to)

    fun cost(launch: Long, end: Long, cue: Long, rate: Double, blend: PhraseBlend? = null,
             narrow: Boolean = false): Double {
        if (!timed || end <= launch) return 0.0
        val span = end - launch
        fun onOutgoing(ms: Long) = launch + ((ms - cue) / rate).roundToLong()
        fun onIncoming(ms: Long) = cue + ((ms - launch) * rate).roundToLong()
        fun weight(at: Long): Double {
            val x = (at - launch).toFloat() / span
            val (a, b) = when {
                blend != null -> mixGains(blend.position(x))
                narrow -> equalPowerGains(MixTempo.glideRate(0f, 1f, 2 * x - 0.5f))
                else -> equalPowerGains(x)
            }
            // Only attenuate clearly quiet material. Band levels alone do not identify a voice.
            fun audible(db: Double?) = if (db == null) 1.0 else 10.0.pow((db + 24).coerceIn(-40.0, 0.0) / 20)
            val left = b * audible(from?.audioLevels?.at(at))
            val right = a * audible(to?.audioLevels?.at(onIncoming(at)))
            return 2 * minOf(left * left, right * right)
        }

        var cost = 0.0
        if (from?.vocalTiming?.words?.isNotEmpty() == true || to?.vocalTiming?.words?.isNotEmpty() == true) {
            var i = if (from?.vocalTiming?.words?.isNotEmpty() == true) outgoing.firstAfter(launch) else 0
            var j = if (to?.vocalTiming?.words?.isNotEmpty() == true) incoming.firstAfter(cue) else 0
            while (i in outgoing.indices && j in incoming.indices) {
                val a = outgoing[i]
                val b = incoming[j]
                val start = maxOf(launch, a.start, onOutgoing(b.start))
                if (start >= end) break
                val stop = minOf(end, a.end, onOutgoing(b.end))
                var t = start
                while (t < stop) {
                    val next = minOf(t + 100, stop)
                    cost += (next - t) * weight((t + next) / 2) * 12
                    t = next
                }
                if (a.end <= onOutgoing(b.end)) i++ else j++
            }
        }
        // An onset with no end is a small, single penalty, never an interval to the next row.
        for (start in from?.vocalTiming?.hints.orEmpty()) {
            if (start in launch until end && incoming.any { onIncoming(start) in it.start until it.end })
                cost += 250 * weight(start)
        }
        for (start in to?.vocalTiming?.hints.orEmpty()) {
            val t = onOutgoing(start)
            if (t in launch until end && outgoing.any { t in it.start until it.end })
                cost += 250 * weight(t)
        }
        return cost
    }
}

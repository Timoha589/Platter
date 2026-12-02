package com.platter.lyrics

/** A lyric with the UTF-16 text ranges used by both players' text renderers. */
class KaraokeText private constructor(val value: String, val cues: List<Cue>) {
    data class Cue(val from: Int, val until: Int, val startMs: Int, val durationMs: Int) {
        fun fillAt(clockMs: Long): Float {
            val elapsed = clockMs - startMs
            if (elapsed < 0) return 0f
            if (elapsed >= durationMs) return 1f
            return elapsed.toFloat() / durationMs
        }

        fun delayUntilChange(clockMs: Long, frameMs: Long): Long = when {
            clockMs < startMs -> startMs - clockMs
            clockMs < startMs.toLong() + durationMs -> frameMs
            else -> Long.MAX_VALUE
        }
    }

    data class ByteCue(val start: Int?, val end: Int?, val byteStart: Int?, val byteEnd: Int?)
    data class ByteLine(val index: Int?, val value: String?, val end: Int?, val cues: List<ByteCue>)

    val firstStartMs: Int = cues.minOf { it.startMs }

    companion object {
        private const val DEFAULT_CUE_MS = 250

        fun byLine(lines: List<ByteLine>, nextLineStart: (Int) -> Int? = { null }): Map<Int, KaraokeText> =
            lines.mapNotNull { line -> line.index?.let { it to line } }.groupBy({ it.first }, { it.second })
                .mapNotNull { (index, parts) ->
                    val nextStart = nextLineStart(index)
                    val texts = parts.mapNotNull { fromUtf8(it, nextStart) }
                    if (texts.size == parts.size) index to combine(texts) else null
                }.toMap()

        private fun fromUtf8(line: ByteLine, nextLineStart: Int?): KaraokeText? {
            val value = line.value
            val timings = line.cues
            if (value.isNullOrBlank() || timings.isEmpty()) return null

            // The wire offsets are inclusive byte positions. Only UTF-8 character
            // boundaries can be converted to ranges in a UTF-16 String.
            val boundaries = IntArray(value.toByteArray(Charsets.UTF_8).size + 1) { -1 }
            var utf16 = 0
            var bytes = 0
            while (utf16 < value.length) {
                boundaries[bytes] = utf16
                val codePoint = value.codePointAt(utf16)
                bytes += when {
                    codePoint < 0x80 -> 1
                    codePoint < 0x800 -> 2
                    codePoint in 0xD800..0xDFFF -> 1 // Java encodes an unpaired surrogate as '?'
                    codePoint < 0x10000 -> 3
                    else -> 4
                }
                utf16 += Character.charCount(codePoint)
            }
            boundaries[bytes] = utf16

            val cues = buildList<Cue> {
                for ((index, timing) in timings.withIndex()) {
                    val start = timing.start?.takeIf { it >= 0 } ?: continue
                    val byteStart = timing.byteStart ?: continue
                    val byteEnd = timing.byteEnd ?: continue
                    if (byteStart < 0 || byteEnd < byteStart || byteEnd >= bytes) continue
                    val from = boundaries[byteStart]
                    val until = boundaries[byteEnd + 1]
                    if (from < 0 || until < 0) continue

                    val duration = if (index == timings.lastIndex) {
                        finalCueDuration(start, timing.end, line.end, nextLineStart, this)
                    } else {
                        val end = timing.end ?: timings[index + 1].start ?: line.end
                        end?.let { it.coerceAtLeast(start) - start } ?: DEFAULT_CUE_MS
                    }
                    add(Cue(from, until, start, duration))
                }
            }
            return if (cues.isEmpty()) null else KaraokeText(value, cues)
        }

        private fun finalCueDuration(start: Int, end: Int?, lineEnd: Int?, nextLineStart: Int?, earlier: List<Cue>): Int {
            if (end != null && (end != lineEnd || end != nextLineStart)) return end.coerceAtLeast(start) - start

            val recent = earlier.takeLast(5).map { it.durationMs }.filter { it > 0 }.sorted()
            val estimate = recent.getOrNull(recent.size / 2)?.coerceIn(120, 600) ?: DEFAULT_CUE_MS
            if (end == null) return lineEnd?.let { minOf(estimate, it.coerceAtLeast(start) - start) } ?: estimate

            // Navidrome can fill in every cue's end from the next start, including the next row for the final cue.
            // Only shorten a supplied end when the boundaries follow that pattern and the tail is unusually long.
            val duration = end.coerceAtLeast(start) - start
            val contiguous = earlier.isNotEmpty() && earlier.last().let { it.startMs + it.durationMs == start } &&
                earlier.zipWithNext().all { (cue, next) -> cue.startMs + cue.durationMs == next.startMs }
            return if (contiguous && duration > maxOf(1_200, estimate * 3)) estimate else duration
        }

        /** Concurrent vocal parts share the parent row and keep their individual cue clocks. */
        private fun combine(parts: List<KaraokeText>): KaraokeText {
            if (parts.size == 1) return parts.single()
            val value = StringBuilder()
            val cues = mutableListOf<Cue>()
            for (part in parts) {
                if (value.isNotEmpty()) value.append('\n')
                val offset = value.length
                value.append(part.value)
                cues += part.cues.map { it.copy(from = it.from + offset, until = it.until + offset) }
            }
            return KaraokeText(value.toString(), cues)
        }
    }
}

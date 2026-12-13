package com.platter.automix

import kotlin.math.abs
import kotlin.math.roundToInt

/** Costs are in equivalent milliseconds of missed music. A clean native fade is the baseline. */
internal data class TransitionScore(
    val skippedMs: Long,
    val trimmedSilenceMs: Long,
    val quietMs: Double,
    val levels: Double,
    val tempo: Double,
    val timing: Double,
    val vocals: Double,
    val arrangement: Double,
) {
    val total = skippedMs + quietMs + levels + tempo + timing + vocals + arrangement

    override fun toString() = "cost=${total.roundToInt()} skip=${skippedMs}ms trimmedSilence=${trimmedSilenceMs}ms " +
        "quiet=${quietMs.roundToInt()}ms " +
        "levels=${levels.roundToInt()} tempo=${tempo.roundToInt()} timing=${timing.roundToInt()} " +
        "vocals=${vocals.roundToInt()} arrangement=${arrangement.roundToInt()}"
}

internal class TransitionRanking {
    private data class Option(
        val plan: BeatMixPlan?,
        val window: FadeWindow,
        val score: TransitionScore,
        val detail: String,
    ) {
        // Moving the local anchor by a beat does not simplify the same fixed-length fade.
        val complexity = when {
            plan == null -> 0L
            plan.bars == null -> AutoMixPlanner.DEFAULT_FADE_MS
            else -> window.fadeMs
        }

        fun describe(): String {
            val kind = when {
                plan == null -> "native"
                plan.bars == null -> "local"
                else -> "${plan.bars} bars"
            }
            return "$kind at ${window.startMs}ms -> ${window.cueMs}ms for ${window.fadeMs}ms ($score)"
        }
    }

    private val options = mutableListOf<Option>()

    fun add(plan: BeatMixPlan?, window: FadeWindow, score: TransitionScore, detail: String = "") {
        options.add(Option(plan, window, score, detail))
    }

    fun select(search: String): StructureMix.Selection {
        // Compare with the absolute minimum, so a sequence of near ties cannot drift away from it.
        fun pick(): Option? {
            val minimum = options.minOfOrNull { it.score.total } ?: return null
            return options.asSequence().filter { it.score.total <= minimum + 250 }
                .minWith(compareBy<Option> { it.complexity }.thenBy { it.score.total })
        }
        val best = pick() ?: return StructureMix.Selection(null, search)
        options.remove(best)
        val second = pick()
        val reason = when {
            second == null -> "only eligible option"
            abs(second.score.total - best.score.total) <= 250 && second.complexity > best.complexity -> "simpler near tie"
            else -> "lowest cost"
        }
        val detail = listOf("best: ${best.describe()}", "second: ${second?.describe() ?: "none"}",
            reason, best.detail, search).filter { it.isNotEmpty() }.joinToString("; ")
        return StructureMix.Selection(best.plan, detail, best.window)
    }
}

/** Estimate each deck's maximum displacement and the steepest part of the smoothstep ramps. */
internal fun tempoChangeCost(ratio: Double, spanMs: Long): Double {
    val startIn = MixTempo.incomingRate(ratio, 0f)
    val endIn = MixTempo.incomingRate(ratio, 1f)
    val startOut = MixTempo.initialOutgoingRate(ratio)
    val endOut = MixTempo.outgoingRate(ratio, endIn)
    fun displacement(a: Float, b: Float): Double {
        val peak = maxOf(abs(a - 1.0), abs(b - 1.0))
        return 10_000 * peak + 45_000 * (peak - 0.05).coerceAtLeast(0.0)
    }
    val slope = maxOf(abs(startOut - 1.0) / (MixTempo.RAMP_LEAD_MS - MixTempo.SETTLE_LEAD_MS),
        abs(endIn - 1.0) / MixTempo.RECOVERY_MS,
        maxOf(abs(endIn - startIn), abs(endOut - startOut)).toDouble() / spanMs)
    return displacement(startIn, endIn) + displacement(startOut, endOut) + 1.5 * slope * 10_000_000
}

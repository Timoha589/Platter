package com.platter.desktop

import com.google.gson.Gson
import com.platter.automix.AutoMixPlanner
import com.platter.automix.FadeEnvelope
import com.platter.automix.FadeWindow
import com.platter.automix.MixTempo
import com.platter.automix.StructureMix
import com.platter.automix.TrackStructure
import com.platter.automix.matchingDuration
import com.platter.desktop.player.EqSettings
import com.platter.search.RecordingMetadata
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private data class TrialTrack(val id: String, val title: String, val artist: String, val duration: Double) {
    val ms get() = (duration * 1_000).roundToLong()
    fun metadata() = RecordingMetadata(title, artist, null, duration.roundToInt(), null, null, id = id)
}
private data class Fixture(val outgoing: TrackStructure, val incoming: TrackStructure, val positionMs: Long)
private data class TrialPair(val split: String, val from: TrialTrack, val to: TrialTrack)

/** Export the real planner and gain curves without creating a player or opening an audio device. */
fun main(args: Array<String>) {
    val experiments = Path.of(args[0])
    val output = Path.of(args[1])
    val gson = Gson()
    val directory = args.getOrNull(2)?.let { Path.of(it) }?.takeIf { Files.isDirectory(it) }
    if (directory != null) {
        val pairs = gson.fromJson(directory.resolve("pairs.json").readText(), Array<TrialPair>::class.java)
        val analyses = mutableMapOf<String, TrackStructure>()
        fun analysis(track: TrialTrack) = analyses.getOrPut(track.id) {
            require(track.id.matches(Regex("[a-zA-Z0-9_-]+")))
            gson.fromJson(directory.resolve("${track.id}.json").readText(), TrackStructure::class.java).also {
                require(it.barLevels?.covers(it.downbeatsMs.orEmpty()) == true && it.bassEntries?.version == 2 &&
                    !it.sections.isNullOrEmpty() && !it.beatsMs.isNullOrEmpty() && it.beatsMs.size == it.beatOffsetsMs?.size &&
                    !it.audioLevels?.momentaryLufs.isNullOrEmpty() && MixTempo.sameDuration(it.durationMs, track.ms))
            }
        }
        val snapshots = pairs.map { (split, a, b) ->
            snapshot(split, a, b, Fixture(analysis(a), analysis(b), 0))
        }
        Files.createDirectories(output.parent)
        Files.writeString(output, gson.toJson(snapshots), StandardOpenOption.CREATE_NEW)
        return
    }
    val tracks = gson.fromJson(experiments.resolve("beat_trial/tracks.json").readText(),
        Array<TrialTrack>::class.java).associateBy { it.id }
    val rows = experiments.resolve("automix_output/pairs.csv").readLines().drop(1)
    val snapshots = rows.map { row ->
        val (split, a, b) = row.split(',')
        snapshot(split, tracks.getValue(a), tracks.getValue(b))
    }.toMutableList()
    args.getOrNull(2)?.let { path ->
        val pair = gson.fromJson(Path.of(path).readText(), Fixture::class.java)
        fun track(id: String, data: TrackStructure) = TrialTrack(id, id, "", data.durationMs / 1_000.0)
        snapshots += snapshot("fixture", track("outgoing", pair.outgoing), track("incoming", pair.incoming), pair)
    }
    Files.createDirectories(output.parent)
    Files.writeString(output, gson.toJson(snapshots), StandardOpenOption.CREATE_NEW)
}

private fun snapshot(split: String, a: TrialTrack, b: TrialTrack, fixture: Fixture? = null): Map<String, Any?> {
    val standard = checkNotNull(AutoMixPlanner.standardFade(a.ms, b.ms))
    val earliestMs = (fixture?.positionMs ?: 0L) + AutoMixPlanner.PLAN_LEAD_MS
    val decision = if (split == "native") StructureMix.Selection(null, "native")
        else AutoMixPlanner.beatMix(a.metadata(), b.metadata(), a.ms, standard,
            fixture?.outgoing, fixture?.incoming, earliestMs)
    val mix = decision.mix
    val window = if (mix != null) {
        val start = mix.launchMs()
        FadeWindow(start, mix.fadeDurationMs(start, a.ms, standard.fadeMs), mix.incomingStartMs, mix.incomingDurationMs)
    } else {
        AutoMixPlanner.shapedFade(fixture?.outgoing, fixture?.incoming, a.ms, b.ms, standard, earliestMs)
    }
    val envelope = FadeEnvelope(window.fadeMs, true, mix, window.startMs, false,
        fixture?.outgoing.matchingDuration(a.ms), fixture?.incoming.matchingDuration(b.ms), window.cueMs)
    val eq = EqSettings()
    val frames = (0L until window.fadeMs step 20L).toList() + window.fadeMs
    val curve = frames.map { t ->
        val progress = envelope.progressAt(t)
        val levels = envelope.levels(progress, t.toDouble())
        val ratio = mix?.tempoRatio ?: 1.0
        val rate = MixTempo.incomingRate(ratio, progress)
        listOf(t, MixTempo.outgoingRate(ratio, rate), rate, levels.outgoing, levels.incoming) +
            eq.transitionGains(levels.bass?.second ?: 1f, levels.highCut, levels.midCutDb).toList() +
            eq.transitionGains(levels.bass?.first ?: 1f).toList()
    }
    // Include the speed ramps outside the overlap, in wall-clock milliseconds.
    val lead = (0L..MixTempo.RAMP_LEAD_MS step 20L).map { t ->
        mix?.let { MixTempo.outgoingCueRate(it, MixTempo.RAMP_LEAD_MS - t) } ?: 1f
    }
    val recovery = (0L..MixTempo.RECOVERY_MS step 20L).map { t ->
        MixTempo.glideRate(MixTempo.incomingRate(mix?.tempoRatio ?: 1.0, 1f), 1f, t.toFloat() / MixTempo.RECOVERY_MS)
    }
    return mapOf("split" to split, "from" to a, "to" to b, "window" to window, "mix" to mix,
        "decision" to decision.detail, "curve" to curve, "lead" to lead, "recovery" to recovery)
}

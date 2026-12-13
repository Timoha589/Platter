package com.platter.automix

import com.google.gson.annotations.SerializedName
import kotlin.math.roundToInt

internal data class AutoMixResponse(
    @SerializedName("tracks") val tracks: Map<String, TrackStructure>? = null,
    @SerializedName("pending") val pending: List<String>? = null,
)

internal data class TrackStructure(
    @SerializedName("durationMs") val durationMs: Long = 0,
    @SerializedName("beatsMs") val beatsMs: List<Long>? = null,
    @SerializedName("downbeatsMs") val downbeatsMs: List<Long>? = null,
    @SerializedName("sections") val sections: List<TrackSection>? = null,
    @SerializedName("audioMuse") val audioMuse: AudioMuseFeatures? = null,
    @SerializedName("audioLevels") val audioLevels: TrackAudioLevels? = null,
    @SerializedName("beatOffsetsMs") val beatOffsetsMs: List<Long?>? = null,
    @SerializedName("bassEntries") val bassEntries: TrackBassEntries? = null,
    @SerializedName("barLevels") val barLevels: TrackBarLevels? = null,
    @Transient val vocalTiming: VocalTiming? = null,
)

/** Band power relative to the track, indexed by the first downbeat of each complete bar. */
internal data class TrackBarLevels(
    @SerializedName("version") val version: Int = 0,
    @SerializedName("lowDb") val lowDb: List<Int?>? = null,
    @SerializedName("midDb") val midDb: List<Int?>? = null,
) {
    fun covers(bars: List<Long>): Boolean {
        fun valid(band: List<Int?>?) = band != null && band.size == bars.size - 1 &&
            band.all { it != null && it in -60..0 }
        return version == 1 && bars.size >= 2 && valid(lowDb) && valid(midDb)
    }
}

internal data class TrackBassEntries(
    @SerializedName("version") val version: Int = 0,
    @SerializedName("downbeatsMs") val downbeatsMs: List<Long>? = null,
)

internal data class TrackAudioLevels(
    @SerializedName("startMs") val startMs: Long = 0,
    @SerializedName("stepMs") val stepMs: Long = 0,
    @SerializedName("momentaryLufs") val momentaryLufs: List<Double>? = null,
    @SerializedName("firstSoundMs") val firstSoundMs: Long? = null,
    @SerializedName("lastSoundMs") val lastSoundMs: Long? = null,
)

internal fun TrackAudioLevels.at(ms: Long): Double? {
    val samples = momentaryLufs?.takeIf { it.isNotEmpty() } ?: return null
    if (stepMs <= 0) return null
    val index = ((ms - startMs).toDouble() / stepMs).roundToInt().coerceIn(samples.indices)
    return samples[index].takeIf { it.isFinite() }
}

internal data class AudioMuseFeatures(
    @SerializedName("tempoBpm") val tempoBpm: Double? = null,
    @SerializedName("key") val key: String? = null,
    @SerializedName("scale") val scale: String? = null,
    @SerializedName("energy") val energy: Double? = null,
)

internal data class TrackSection(
    @SerializedName("startMs") val startMs: Long = 0,
    @SerializedName("endMs") val endMs: Long = 0,
    @SerializedName("label") val label: String? = null,
)

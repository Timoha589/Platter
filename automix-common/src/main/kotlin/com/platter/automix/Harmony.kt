package com.platter.automix

import kotlin.math.abs

/** Camelot positions, clockwise in fifths. A and B on the same spoke are relative keys. */
private data class Camelot(val number: Int, val minor: Boolean)

private val notes = mapOf(
    "C" to 0, "C#" to 1, "Db" to 1, "D" to 2, "D#" to 3, "Eb" to 3, "E" to 4,
    "F" to 5, "F#" to 6, "Gb" to 6, "G" to 7, "G#" to 8, "Ab" to 8, "A" to 9,
    "A#" to 10, "Bb" to 10, "B" to 11,
)

private fun AudioMuseFeatures.camelot(): Camelot? {
    val name = key?.trim()?.replace('♯', '#')?.replace('♭', 'b')?.replaceFirstChar { it.uppercase() } ?: return null
    val root = notes[name] ?: return null
    val minor = when (scale?.trim()?.lowercase()) {
        "major" -> false
        "minor" -> true
        else -> return null
    }
    val majorRoot = if (minor) root + 3 else root
    return Camelot((7 + 7 * majorRoot) % 12 + 1, minor)
}

internal enum class Harmony(val preferredMs: LongRange) {
    Same(14_000L..20_000L),
    Neighbor(10_000L..16_000L),
    Relative(10_000L..16_000L),
    Clash(4_000L..8_000L),
    Unknown(12_000L..18_000L),
}

internal fun harmony(from: AudioMuseFeatures?, to: AudioMuseFeatures?): Harmony {
    val a = from?.camelot() ?: return Harmony.Unknown
    val b = to?.camelot() ?: return Harmony.Unknown
    val distance = abs(a.number - b.number)
    return when {
        a == b -> Harmony.Same
        distance == 0 -> Harmony.Relative
        a.minor == b.minor && (distance == 1 || distance == 11) -> Harmony.Neighbor
        else -> Harmony.Clash
    }
}

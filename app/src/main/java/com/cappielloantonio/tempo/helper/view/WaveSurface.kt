package com.cappielloantonio.tempo.helper.view

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Split sin(position + phase) so that only four trig calls per layer depend on the frame. */
internal class WaveSurface(width: Int, private val layer: Int, depth: Float) {
    private val samples = width / STEP + 2 // Include the point just beyond the right edge.
    private val taper = FloatArray(samples)
    private val swellSin = DoubleArray(samples)
    private val swellCos = DoubleArray(samples)
    private val rippleSin = DoubleArray(samples)
    private val rippleCos = DoubleArray(samples)

    init {
        val wavelength = width * (0.95f + 0.55f * depth)
        for (i in 0 until samples) {
            val x = i * STEP
            taper[i] = 0.55f + 0.45f * sin(PI * min(x, width) / width).toFloat()
            val k = 2 * PI * x / wavelength
            swellSin[i] = sin(k)
            swellCos[i] = cos(k)
            rippleSin[i] = sin(2.1 * k)
            rippleCos[i] = cos(2.1 * k)
        }
    }

    inline fun trace(phase: Double, height: Float, baseline: Float, point: (Float, Float) -> Unit) {
        val counterPhase = layer * 2.3 - 0.7 * phase
        val a = 0.72 * cos(phase)
        val b = 0.72 * sin(phase)
        val c = 0.28 * cos(counterPhase)
        val d = 0.28 * sin(counterPhase)
        for (i in 0 until samples) {
            val swell = swellSin[i] * a + swellCos[i] * b + rippleSin[i] * c + rippleCos[i] * d
            point((i * STEP).toFloat(), baseline - height * taper[i] * swell.toFloat())
        }
    }

    companion object {
        const val STEP = 6
    }
}

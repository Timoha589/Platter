package com.cappielloantonio.tempo.helper.view

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

class WaveSurfaceTest {
    @Test
    fun cachedSamplesMatchOriginalCurveAcrossSizesAndPhases() {
        for (width in listOf(320, 721, 1080, 1440, 2375)) {
            for (layer in 0..3) {
                val depth = layer / 3f
                val surface = WaveSurface(width, layer, depth)
                val wavelength = width * (0.95f + 0.55f * depth)
                for (phase in listOf(0.0, 0.3, PI, 12.73, 30000 * PI - 0.001)) {
                    var expectedX = 0f
                    surface.trace(phase, 180f, 450f) { x, y ->
                        assertEquals(expectedX, x, 0f)
                        val k = 2 * PI * x / wavelength
                        val taper = 0.55f + 0.45f * sin(PI * min(x, width.toFloat()) / width).toFloat()
                        val swell = 0.72 * sin(k + phase) + 0.28 * sin(2.1 * k - 0.7 * phase + layer * 2.3)
                        assertEquals(450f - 180f * taper * swell.toFloat(), y, 0.0001f)
                        expectedX += 6f
                    }
                    assertEquals((width / 6 + 2) * 6f, expectedX, 0f)
                }
            }
        }
    }
}

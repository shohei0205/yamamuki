// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertNotSame

class PanoramaSequenceTest {
    private val ring = PanoramaRing(4.0, 81)
    private val grid = PanoramaGrid(listOf(ring), listOf(FloatArray(81 * 81) { i ->
        when (i / 81) {
            24 -> 290f
            36 -> 125f
            33 -> Float.NaN
            else -> 95f + (i % 5)
        }
    }))

    @Test
    fun sameDirectionSurvivesZoomAndNorthCrossing() {
        val sequence = PanoramaSequence(grid, 105.0)
        val full = sequence.prepare(PanoramaView(0.1, 10.0, -4.0, 359.9, 1.2))
        val part = sequence.prepare(PanoramaView(0.3, 12.0, -6.0, -0.1, 1.2))
        for (x in 0..3) assertSame(full.columns[1 + 3 * x], part.columns[x])
    }

    @Test
    fun stripsMatchAfterPanningCroppingAndChangingScale() {
        val seq = PanoramaSequence(grid, 105.0)
        val view = PanoramaView(0.125, 12.0, -12.0, 353.0, 14.0)
        val first = seq.colors(view)
        assertSame(first.slices[0].strip, seq.colors(view.copy(topDeg = 6.0)).slices[0].strip)
        for (v in listOf(view.copy(topDeg = 14.0, bottomDeg = -10.0), view,
            view.copy(topDeg = 1.125, bottomDeg = -3.0), view.copy(topDeg = 1.0625),
            view.copy(degPerPx = 0.375), view.copy(topDeg = 0.125, bottomDeg = 0.0))) {
            val colors = seq.colors(v)
            val expected = IntArray(v.width * v.height)
            val actual = IntArray(expected.size)
            TerrainPanorama.render(grid, 105.0, v, PanoramaPalette.VIEW, expected)
            colors.draw(actual)
            assertContentEquals(expected, actual)
            val packed = colors.pack()
            for (i in packed.indices) {
                val slice = colors.slices[i % v.width]
                assertEquals(slice.strip.values[slice.first + i / v.width], packed[i].toInt())
            }
        }
        assertNotSame(first.slices[0].strip, seq.colors(view).slices[0].strip)
    }

    @Test
    fun hiddenValleyAndTransparentMapMatchDirectRendering() {
        val seq = PanoramaSequence(grid, 105.0)
        val cover = PanoramaCover(listOf(ring), listOf(ByteArray(81 * 81) { it.toByte() }),
            listOf(ByteArray(81 * 81) { if (it % 7 == 1) 120 else 0 }))
        val map = PanoramaTexture(listOf(PanoramaTexture.Layer(4.0, 32, IntArray(1024) {
            if (it % 3 == 0) 0 else 0xff000000.toInt() or (it * 713)
        })), 0.6)
        val view = PanoramaView(0.125, 12.0, -12.0, 353.0, 14.0)
        val split = seq.join(listOf(seq.prepare(view, 0, 27), seq.prepare(view, 27, view.width)))
        for (v in listOf(view, view.copy(topDeg = 5.0), view.copy(bottomDeg = 8.0))) {
            for (texture in listOf(null, map)) {
                val expected = IntArray(v.width * v.height)
                val actual = IntArray(expected.size)
                TerrainPanorama.render(grid, 105.0, v, PanoramaPalette.VIEW, expected, cover = cover, texture = texture)
                TerrainPanorama.render(grid, 105.0, v, PanoramaPalette.VIEW, actual, cover = cover, texture = texture, sequence = split)
                assertContentEquals(expected, actual)
                val colors = PanoramaSequence(grid, 105.0, cover, texture).colors(v)
                colors.draw(actual)
                assertContentEquals(expected, actual)
                assertEquals(actual.size, colors.pack().size)
            }
        }
    }
}

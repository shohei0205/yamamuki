// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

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
            val packed = split.pack(v)
            assertEquals(packed.size, v.width + 1 + packed[v.width].toInt() * 4)
            assertTrue((0 until v.width).all { packed[it] <= packed[it + 1] })
            for (texture in listOf(null, map)) {
                val expected = IntArray(v.width * v.height)
                val actual = IntArray(expected.size)
                TerrainPanorama.render(grid, 105.0, v, PanoramaPalette.VIEW, expected, cover = cover, texture = texture)
                TerrainPanorama.render(grid, 105.0, v, PanoramaPalette.VIEW, actual, cover = cover, texture = texture, sequence = split)
                assertContentEquals(expected, actual)
            }
        }
    }
}

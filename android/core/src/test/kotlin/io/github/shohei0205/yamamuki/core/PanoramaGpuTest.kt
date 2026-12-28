// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PanoramaGpuTest {
    private val rings = listOf(PanoramaRing(1.0, 3), PanoramaRing(4.0, 5))

    @Test
    fun packsGridCoverAndPalette() {
        val heights = listOf(FloatArray(9) { it.toFloat() }.also { it[4] = Float.NaN }, FloatArray(25) { 100f + it })
        val grid = PanoramaGrid(rings, heights)
        val forest = listOf(ByteArray(9) { 10 }, ByteArray(25) { 0xF0.toByte() })
        val water = listOf(ByteArray(9) { 1 }, ByteArray(25) { 2 })
        val cover = PanoramaCover(rings, forest, water)
        val view = PanoramaView(degPerPx = 1.0, topDeg = 10.0, bottomDeg = -10.0)
        val palette = PanoramaPalette.VIEW
        val input = PanoramaGpuInput(grid, 1234.5, view, palette, cover)

        val detail = PanoramaView(0.25, 9.0, -5.0, 355.0, 30.0)
        val updated = PanoramaGpuInput(input, detail)
        val fresh = PanoramaGpuInput(grid, 1234.5, detail, palette, cover)
        assertContentEquals(fresh.ints, updated.ints)
        assertContentEquals(fresh.floats, updated.floats)
        assertTrue(input.heights === updated.heights && input.cover === updated.cover)
        assertEquals(360, input.width)
        assertEquals(20, input.height)
        val ih = PanoramaGpuInput.INT_HEADER
        val fh = PanoramaGpuInput.FLOAT_HEADER
        assertContentEquals(intArrayOf(360, 20, 2, 1), input.ints.copyOfRange(0, 4))
        // 段ごとの点の数と始まり。
        assertContentEquals(intArrayOf(3, 0, 5, 9), input.ints.copyOfRange(ih, ih + 4))
        assertContentEquals(floatArrayOf(10f, 1f, 1234.5f, 4f), input.floats.copyOfRange(0, 4))
        assertContentEquals(floatArrayOf(1f, 1f, 4f, 2f), input.floats.copyOfRange(fh, fh + 4))
        val stops = input.ints[4] + input.ints[5] + input.ints[6]
        assertEquals(ih + 4 + stops, input.ints.size)
        assertEquals(fh + 4 + stops, input.floats.size)
        // 求められない標高は代わりの値にし、段は細かい順につなぐ。
        assertEquals(34, input.heights.size)
        assertEquals(PanoramaGpuInput.MISSING_M, input.heights[4])
        assertEquals(3f, input.heights[3])
        assertEquals(124f, input.heights[33])
        // 地表は森林を下位 8 ビット、水域を次の 8 ビットに入れる。
        assertEquals(10 or (1 shl 8), input.cover[0])
        assertEquals(0xF0 or (2 shl 8), input.cover[33])
    }

    @Test
    fun withoutCover() {
        val grid = PanoramaGrid(rings, listOf(FloatArray(9), FloatArray(25)))
        val input = PanoramaGpuInput(grid, 0.0, PanoramaView(), PanoramaPalette.VIEW)
        assertEquals(0, input.ints[3])
        assertContentEquals(intArrayOf(0), input.cover)
    }

    @Test
    fun shaderHasConstants() {
        val glsl = PanoramaGpuShader.GLSL
        assertTrue(glsl.startsWith("#version 310 es"))
        for ((name, _) in PanoramaGpuShader.constants()) assertTrue("const float $name =" in glsl, name)
    }
}

// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertNotSame

class PanoramaSequenceTest {
    @Test
    fun terrainKeepsRidgesSeparateAcrossColumns() {
        val slices = listOf(10, 0, 1).map { count ->
            val data = IntArray(15) { if (it in 2..(count + 1)) 1 else -1 }
            PanoramaSequence.Slice(PanoramaSequence.Strip(0.0, 1.0, data), 1)
        }
        val frame = PanoramaSequence.Colors(slices.toTypedArray(), 14, 0.55)
        val lines = PanoramaSequence.Lines(5, 14)
        val pixels = IntArray(5 * 14)
        lines.terrain(frame, pixels, 0, 3, offset = 1, firstX = 1)
        assertContentEquals(IntArray(10) { (it + 1) * 64 }, lines.rows(1))
        assertContentEquals(intArrayOf(), lines.rows(2))
        assertContentEquals(intArrayOf(64), lines.rows(3))
        assertContentEquals(IntArray(70) { if (it % 5 in 1..3) -1 else 0 }, pixels)
    }

    @Test
    fun rayHeightsMatchIndividualSamplesAtEdgesAndMissingPoints() {
        val rings = listOf(PanoramaRing(1.0, 5), PanoramaRing(4.0, 9))
        val fine = FloatArray(25) { it.toFloat() }
        fine[12] = Float.NaN
        val grid = PanoramaGrid(rings, listOf(fine, FloatArray(81) { 100f + it }))
        val distances = doubleArrayOf(0.0, 0.123, 0.5, 1.0, 1.01, 2.33, 4.0, 5.0)
        val heights = DoubleArray(distances.size)
        for ((x, y) in listOf(0.0 to 1.0, 0.6 to -0.8, -0.8 to 0.6)) {
            val count = grid.rayHeights(x, y, distances, heights)
            assertEquals(7, count)
            for (i in 0 until count) {
                assertEquals(grid.heightAt(distances[i] * x, distances[i] * y), heights[i])
            }
        }
    }

    @Test
    fun terrainChangesColorAtTheFractionalRidgePosition() {
        // 奥から青・赤・緑。連続する境目でも直上の元の色だけを混ぜる。
        val data = intArrayOf(0, 0xff0000ff.toInt(), 0xffff0000.toInt(), 0xff00ff00.toInt(), -1, -1)
        TerrainPanorama.ridgeLine(data, 0, 1, 6, 2, 2.25, false, 0.55, true)
        TerrainPanorama.ridgeLine(data, 0, 1, 6, 3, 3.50, false, 0.55, true)
        val strip = PanoramaSequence.Strip(0.0, 0.1, data)
        val frame = PanoramaSequence.Colors(arrayOf(PanoramaSequence.Slice(strip, 0)), 6, 0.55)
        val pixels = IntArray(6)
        val lines = PanoramaSequence.Lines(1, 6)
        lines.terrain(frame, pixels, 0, 1)
        assertContentEquals(intArrayOf(144, 224), lines.rows(0))
        assertEquals(0xffbf0040.toInt(), pixels[2])
        assertEquals(0xff808000.toInt(), pixels[3])
    }

    @Test
    fun ridgeDistanceControlsOpacityAcrossUpdates() {
        val distances = listOf(0.0, 1.0, 10.0, 20.0, 30.0, 50.0, 100.0, 140.0, 200.0)
        assertEquals(listOf(45, 45, 40, 35, 30, 22, 12, 8, 8), distances.map(TerrainPanorama::ridgeOpacity))
        assertEquals(0.92, TerrainPanorama.fadedShade(0.7, 12), 1e-9)
        val strip = PanoramaSequence.Strip(0.0, 0.1, intArrayOf(0, 0, 1, -1, -1, -1), intArrayOf(2 * 64 + 12))
        val frame = PanoramaSequence.Colors(arrayOf(PanoramaSequence.Slice(strip, 0)), 6, 0.55)
        val lines = PanoramaSequence.Lines(1, 6)
        lines.terrain(frame, IntArray(6), 0, 1)
        val moved = PanoramaSequence.Lines(1, 6)
        moved.copy(lines, 0, 1, 0, 0, 1, 5)
        assertEquals(4096 + 12, moved.joinedRidges()[0].single())
    }

    @Test
    fun joinsOnlyShortGapsBetweenAlignedRidges() {
        fun joined(vararg heights: Int): List<Int> {
            val slices = heights.map { y ->
                val data = IntArray(10) { -1 }
                if (y > 0) data[y] = 1
                PanoramaSequence.Slice(PanoramaSequence.Strip(0.0, 0.1, data), 0)
            }
            val lines = PanoramaSequence.Lines(heights.size, 10)
            val frame = PanoramaSequence.Colors(slices.toTypedArray(), 10, 0.5)
            lines.terrain(frame, IntArray(heights.size * 10), 0, heights.size)
            val result = lines.joinedRows()
            assertEquals(0, lines.rows(2).size)
            return result.map { it.singleOrNull() ?: 0 }
        }
        assertEquals(listOf(64, 128, 192, 256, 320), joined(1, 2, 0, 4, 5))
        assertEquals(192, joined(3, 3, 0, 0, 0, 3, 3)[3])
        assertEquals(0, joined(3, 3, 0, 0, 0, 0, 3, 3)[3])
        assertEquals(0, joined(1, 2, 0, 4, 3)[2])
        assertEquals(0, joined(1, 1, 0, 5, 5)[2])
    }

    @Test
    fun fractionalRidgesKeepSkyAlphaAndMoveWithTerrain() {
        val encoded = IntArray(9) { -1 }
        encoded[0] = 0
        TerrainPanorama.ridgeLine(encoded, 0, 1, 9, 1, 1.75, true, 0.5, true)
        TerrainPanorama.ridgeLine(encoded, 0, 1, 9, 4, 4.25, false, 0.5, true)
        val strip = PanoramaSequence.Strip(0.0, 0.1, encoded)
        val frame = PanoramaSequence.Colors(arrayOf(PanoramaSequence.Slice(strip, 0)), 9, 0.5)
        val lines = PanoramaSequence.Lines(1, 9)
        val pixels = IntArray(9)
        lines.terrain(frame, pixels, 0, 1)
        assertContentEquals(intArrayOf(112, 272), lines.rows(0))
        assertEquals(0x40ffffff, pixels[1])
        assertEquals(-1, pixels[4])
        val shifted = PanoramaSequence.Lines(1, 9)
        shifted.copy(lines, 0, 2, 0, 1, 1, 7)
        assertContentEquals(intArrayOf(208), shifted.rows(0))
        frame.draw(pixels)
        assertEquals(0x40808080, pixels[1])
        assertEquals(listOf(159, 128, 223), pixels.slice(4..6).map { it and 255 })
    }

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
    fun splitColumnsMatchWholeImageWithOverlapsAndCroppedColumns() {
        val color = 0xff8090a0.toInt()
        fun slice(values: IntArray) = PanoramaSequence.Slice(PanoramaSequence.Strip(0.0, 0.1, values), 1)
        val ridge = slice(intArrayOf(0, -color, -color, -color, color, -color, -color))
        val plain = slice(intArrayOf(0, 0, 0, color, color, color, color))
        val frame = PanoramaSequence.Colors(arrayOf(ridge, plain, ridge), 6, 0.55)
        val expected = IntArray(18)
        val actual = IntArray(18)
        frame.draw(expected)
        for (x in 0..2) frame.draw(actual, x, x + 1)
        assertContentEquals(expected, actual)
    }

    @Test
    fun hazeMatchesExponentialAtEdgesAndBetweenSamples() {
        for (km in listOf(0.0, 0.005, 1.234, 45.0, 139.999, 140.0, 199.999, 200.0)) {
            assertEquals(1 - kotlin.math.exp(-km / TerrainPanorama.HAZE_KM), TerrainPanorama.haze(km), 7e-9)
        }
    }

    @Test
    fun longSlopesKeepMapPositionsAcrossLayers() = kotlinx.coroutines.runBlocking {
        val flat = PanoramaGrid(listOf(PanoramaRing(1.0, 81), ring), List(2) { FloatArray(81 * 81) { 100f } })
        val view = PanoramaView(0.05, 1.0, -25.0, 44.0, 2.0)
        val map = PanoramaTexture(listOf(0.1, 1.0, 4.0).mapIndexed { k, half ->
            PanoramaTexture.Layer(half, 16, IntArray(256) { 0xff000000.toInt() or (k shl 16) or (it shl 8) })
        }, 0.6)
        val expected = IntArray(view.width * view.height)
        val actual = IntArray(expected.size)
        PanoramaSequence(flat, 125.0, null, map).colors(view).draw(expected)
        PanoramaSequence.prepared(flat, 125.0, null, map).colors(view).draw(actual)
        assertContentEquals(expected, actual)
    }

    @Test
    fun mapOnlyNeedsLandAtTransparentPixels() = kotlinx.coroutines.runBlocking {
        val view = PanoramaView(0.125, 4.0, -8.0, 353.0, 14.0)
        val cover = PanoramaCover(listOf(ring), listOf(ByteArray(81 * 81) { it.toByte() }),
            listOf(ByteArray(81 * 81) { if (it % 7 == 1) 120 else 0 }))
        val shades = PanoramaMaterials.build(grid, cover, prepareLand = false)
        for (color in listOf(0, 0x80405060.toInt(), 0xff405060.toInt())) {
            val map = PanoramaTexture(listOf(PanoramaTexture.Layer(4.0, 2, IntArray(4) { color })), 0.6)
            val sample = shades.color(0.0, 0.0, -1.0, color, map)
            assertEquals(color ushr 24 == 255, sample != 0)
            if (color ushr 24 == 255) continue
            val expected = IntArray(view.width * view.height)
            val actual = IntArray(expected.size)
            TerrainPanorama.render(grid, 105.0, view, PanoramaPalette.VIEW, expected, cover = cover, texture = map)
            PanoramaSequence.prepared(grid, 105.0, cover, map).colors(view).draw(actual)
            assertContentEquals(expected, actual)
        }
    }

    @Test
    fun preparedColorsKeepWaterEdgesAndFallBackAtMissingHeights() = kotlinx.coroutines.runBlocking {
        val flat = PanoramaGrid(listOf(ring), listOf(FloatArray(81 * 81) { 100f }))
        val cover = PanoramaCover(listOf(ring), listOf(ByteArray(81 * 81) { 80 }),
            listOf(ByteArray(81 * 81) { if (it / 81 == 38) -1 else 0 }))
        val view = PanoramaView(0.1, 1.0, -5.0, 357.0, 6.0)
        val expected = IntArray(view.width * view.height)
        PanoramaSequence(flat, 105.0, cover).colors(view).draw(expected)
        val actual = IntArray(expected.size)
        PanoramaSequence.prepared(flat, 105.0, cover, null).colors(view).draw(actual)
        assertContentEquals(expected, actual)
        val colors = PanoramaMaterials.build(flat, cover)
        assertEquals(255, colors.color(0.0, 0.2, -1.0, 0, null) ushr 24)
        assertEquals(0, colors.color(3.95, 0.0, -1.0, 0, null))
        assertEquals(0, PanoramaMaterials.build(grid, null).color(0.0, 0.7, -1.0, 0, null))
    }

    @Test
    fun sameDirectionSurvivesZoomAndNorthCrossing() {
        val sequence = PanoramaSequence(grid, 105.0)
        val full = sequence.prepare(PanoramaView(0.1, 10.0, -4.0, 359.9, 1.2))
        val part = sequence.prepare(PanoramaView(0.3, 12.0, -6.0, -0.1, 1.2))
        for (x in 0..3) assertSame(full.columns[1 + 3 * x], part.columns[x])
    }

    @Test
    fun zoomedColorsKeepSkyAndMatchAcrossBatchesAtNorth() {
        val v = PanoramaView(0.015, 10.0, -5.0, 359.535, 1.17)
        val seq = PanoramaSequence(grid, 105.0)
        val expected = IntArray(v.width * v.height)
        TerrainPanorama.render(grid, 105.0, v, PanoramaPalette.VIEW, expected)
        val full = IntArray(expected.size)
        seq.colors(v).draw(full)
        val parts = IntArray(expected.size)
        for (x in 0 until v.width step 13) {
            val other = PanoramaSequence(grid, 105.0)
            val count = minOf(13, v.width - x)
            val band = v.copy(leftDeg = Heading.normalize(v.leftDeg + x * v.degPerPx), spanDeg = count * v.degPerPx)
            other.colors(band).draw(parts, firstX = x)
        }
        assertContentEquals(full, parts)
        for (i in full.indices) {
            assertEquals(expected[i] ushr 24, full[i] ushr 24)
            if (i % v.width % 2 == 1) assertEquals(expected[i], full[i])
        }
    }

    @Test
    fun useBothColorsOnlyOnSimilarTerrain() {
        fun slice(value: Int) = PanoramaSequence.Slice(PanoramaSequence.Strip(0.0, 0.015, intArrayOf(0, value)), 1)
        val left = slice(0xff203040.toInt())
        fun mix(right: Int) = PanoramaSequence.Neighbors(left, slice(right), 0).color(0)
        assertEquals(0xff223242.toInt(), mix(0xff243444.toInt()))
        assertEquals(0, mix(0))
        assertEquals(0, mix(1))
        assertEquals(0, mix(0xff20304d.toInt()))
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

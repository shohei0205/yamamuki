// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TerrainRasterTest {
    private val frame = SurfaceFrame(35.3606, 138.7274, 32.0)
    private val levels = (6..13).map { TerrainLevel(it.toLong(), it, 1.0, 1.0, TerrainSlopeMode.LOCAL_HERMITE) }
    private val palette = TerrainPalette(listOf(0.0 to 0x000000, 1000.0 to 0x6464C8))

    @Test
    fun choosesCoarsestLevelFinerThanSamples() {
        // 格子の間隔は 64 km / 128 = 500 m。緯度 35° の制御点の間隔は z10 で約 489 m、z9 で約 978 m。
        assertEquals(10, TerrainRaster.chooseLevel(levels, frame)?.z)
        assertEquals(13, TerrainRaster.chooseLevel(levels, frame.copy(radiusKm = 1.0))?.z)
        assertEquals(6, TerrainRaster.chooseLevel(levels, frame.copy(radiusKm = 2000.0))?.z)
        assertEquals(null, TerrainRaster.chooseLevel(emptyList(), frame))
    }

    @Test
    fun plansSamplesForFinestLevel() {
        // 緯度 35° の制御点の間隔は z12 で約 125 m、z11 で約 249 m、z9 で約 997 m。一辺 64 km。
        assertEquals(TerrainRasterPlan(levels[6], 513), TerrainRaster.plan(levels, frame))
        assertEquals(TerrainRasterPlan(levels[5], 257), TerrainRaster.plan(levels.filter { it.z <= 11 }, frame))
        // 粗い段しか無ければ、点は増やさない
        assertEquals(TerrainRasterPlan(levels[3], 129), TerrainRaster.plan(levels.filter { it.z <= 9 }, frame))
        // 狭い範囲は最も細かい段で、最小の点の数
        assertEquals(TerrainRasterPlan(levels[7], 129), TerrainRaster.plan(levels, frame.copy(radiusKm = 2.0)))
        assertEquals(null, TerrainRaster.plan(emptyList(), frame))
    }

    @Test
    fun samplesFromNorthWestByDistanceAndBearing() {
        val points = TerrainRaster.samplePoints(frame, 3)
        assertEquals(18, points.size)
        // 真ん中の点は中心。
        assertEquals(frame.centerLat, points[8], 1e-9)
        assertEquals(frame.centerLon, points[9], 1e-9)
        // 北西の角は北にも西にもずれ、南東の角は逆。
        assertTrue(points[0] > frame.centerLat && points[1] < frame.centerLon)
        assertTrue(points[16] < frame.centerLat && points[17] > frame.centerLon)
        // 真北の点は中心から 32 km。
        assertEquals(32.0, GeoMath.distanceKm(frame.centerLat, frame.centerLon, points[2], points[3]), 1e-6)
        assertFailsWith<IllegalArgumentException> { TerrainRaster.samplePoints(frame, 1) }
    }

    @Test
    fun paintsElevationAndLeavesSeaTransparent() {
        val samples = 3
        val flat = DoubleArray(samples * samples) { 500.0 }
        val image = TerrainRaster.render(frame, flat, palette, hillshade = true, samples = samples, size = 4)
        // 平らなら陰影は付かず、500 m の色(黒と青紫の中間)になる。
        assertTrue(image.all { it == (0xFF shl 24 or 0x323264) })

        val sea = DoubleArray(samples * samples) { if (it % samples == 0) Double.NaN else -5.0 }
        assertTrue(TerrainRaster.render(frame, sea, palette, hillshade = true, samples = samples, size = 4).all { it == 0 })
        assertFailsWith<IllegalArgumentException> { TerrainRaster.render(frame, DoubleArray(3), palette, hillshade = false, samples = samples) }
    }

    @Test
    fun litFromNorthWest() {
        val samples = 5
        fun image(rising: (Int, Int) -> Double, hillshade: Boolean = true): IntArray {
            val e = DoubleArray(samples * samples) { rising(it % samples, it / samples) }
            return TerrainRaster.render(frame, e, palette, hillshade = hillshade, samples = samples, size = 8)
        }
        fun blue(pixel: Int) = pixel and 0xFF
        // 南東へ上る斜面(北西を向く)は明るく、北西へ上る斜面(南東を向く)は暗い。段彩はどちらも最も高い色。
        val facingNorthWest = image({ a, b -> 3000.0 + 300 * (a + b - 4) })
        val facingSouthEast = image({ a, b -> 3000.0 - 300 * (a + b - 4) })
        val flat = image({ _, _ -> 3000.0 }, hillshade = false)
        val center = 4 * 8 + 4
        assertTrue(blue(facingNorthWest[center]) > blue(flat[center]))
        assertTrue(blue(facingSouthEast[center]) < blue(flat[center]))
        // 陰影を付けなければ、中心の色は平らなときと同じ。
        assertEquals(flat[center], image({ a, b -> 3000.0 + 300 * (a + b - 4) }, hillshade = false)[center], "陰影なし")
    }

    @Test
    fun paletteMixesBetweenStops() {
        assertEquals(0xFF000000.toInt(), palette.paint(-10.0, 1.0))
        assertEquals(0xFF6464C8.toInt(), palette.paint(5000.0, 1.0))
        assertEquals(0xFF191932.toInt(), palette.paint(250.0, 1.0))
        assertEquals(0xFFFFFFFF.toInt(), TerrainPalette(listOf(0.0 to 0xC8C8C8)).paint(0.0, 2.0))
        assertFailsWith<IllegalArgumentException> { TerrainPalette(listOf(1.0 to 0, 0.0 to 0)) }
    }
}

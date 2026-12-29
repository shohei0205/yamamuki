// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PanoramaCoverTest {
    private val ring = PanoramaRing(2.0, 5)

    private fun cover(forest: Int, water: Int) = PanoramaCover(
        listOf(ring),
        listOf(ByteArray(25) { forest.toByte() }),
        listOf(ByteArray(25) { water.toByte() }),
    )

    @Test
    fun sharedWeightsKeepForestAndWaterSeparate() {
        val cover = PanoramaCover(listOf(ring), listOf(ByteArray(25) { ((it % 5) * 50).toByte() }),
            listOf(ByteArray(25) { (if (it / 5 == 3) 153 else 0).toByte() }))
        cover.withCover(0.5, -0.5) { forest, water, _ ->
            assertEquals(125.0 / 255, forest, 1e-12)
            assertEquals(0.5, water, 1e-12)
        }
        cover.withCover(2.1, 0.0) { forest, water, _ ->
            assertTrue(forest.isNaN())
            assertEquals(0.0, water)
        }
    }

    @Test
    fun switchesBetweenPresentAndMissingTilesAcrossTheDateLine() {
        val level = SurfaceLevel(2, 4)
        val lat = SurfaceTiles.latitude(5.5 / 16)
        val points = doubleArrayOf(lat, 180.0, lat, 179.0, lat, -135.0, lat, -180.0)
        val calls = mutableListOf<SurfaceTile>()
        val (forest, water) = PanoramaCover.sample(points, level, listOf(level)) { key, _ ->
            calls += key
            if (key.x == 3) SurfaceRaster.TileLayers(ByteArray(16) { 100 }, null, ByteArray(16) { 60 }) else null
        }
        assertEquals(listOf(50, 54, 0, 50), forest.map { it.toInt() })
        assertEquals(listOf(30, 33, 0, 30), water.map { it.toInt() })
        assertEquals(listOf(3, 0), calls.map { it.x })
    }

    @Test
    fun preparedColorsFallBackOnlyAroundMissingTiles() = kotlinx.coroutines.runBlocking {
        val grid = PanoramaGrid(listOf(ring), listOf(FloatArray(25)))
        val gaps = ByteArray(25).also { it[18] = -1 }
        val land = PanoramaCover(listOf(ring), listOf(ByteArray(25)), listOf(ByteArray(25)), listOf(gaps))
        val colors = PanoramaMaterials.build(grid, land)
        assertTrue(colors.color(-0.5, 0.5, 0.0, 0, null) != 0)
        assertEquals(0, colors.color(0.5, -0.5, 0.0, 0, null))
        land.withCover(0.5, -0.5) { _, _, gap -> assertEquals(0.25, gap) }
    }

    @Test
    fun samplesOffshoreWaterFromGrandparent() {
        val levels = (7..9).map { SurfaceLevel(it, 8) }
        val calls = mutableListOf<SurfaceTile>()
        val (_, water) = PanoramaCover.sample(doubleArrayOf(33.1, 134.17), levels.last(), levels) { t, zoom ->
            calls += t
            assertEquals(t.z, zoom.z)
            if (t.z == 7) SurfaceRaster.TileLayers(null, null, ByteArray(64) { -1 }) else null
        }
        assertEquals(listOf(SurfaceTile(9, 446, 206), SurfaceTile(8, 223, 103), SurfaceTile(7, 111, 51)), calls)
        assertEquals(255, water.single().toInt() and 0xFF)
    }

    @Test
    fun samplesTilePixels() {
        // z2・一辺 4 画素のタイル(2, 1) だけがあり、森林は画素の列の番号×60、水域は行の番号×80。
        val level = SurfaceLevel(2, 4)
        val calls = mutableListOf<SurfaceTile>()
        val layers = SurfaceRaster.TileLayers(
            forest = ByteArray(16) { ((it % 4) * 60).toByte() },
            hillshade = null,
            water = ByteArray(16) { ((it / 4) * 80).toByte() },
        )
        val provide = { t: SurfaceTile -> calls += t; if (t == SurfaceTile(2, 2, 1)) layers else null }
        // 世界全体の画素(16 × 16)の中心の緯度経度。
        fun point(px: Int, py: Int) = doubleArrayOf(SurfaceTiles.latitude((py + 0.5) / 16), SurfaceTiles.longitude((px + 0.5) / 16))
        val points = point(9, 6) + point(10, 7) + point(1, 1)
        val (forest, water, gaps) = PanoramaCover.sample(points, level, listOf(level)) { t, _ -> provide(t) }
        assertEquals(listOf(60, 120, 0), forest.map { it.toInt() and 0xFF })
        assertEquals(listOf(160, 240, 0), water.map { it.toInt() and 0xFF })
        assertEquals(listOf(0, 0, 255), gaps.map { it.toInt() and 0xFF })
        // 同じタイルは 1 回だけ読む。
        assertEquals(calls.toSet().size, calls.size)
    }

    @Test
    fun choosesLevelPerRing() {
        val levels = listOf(SurfaceLevel(9, 512), SurfaceLevel(10, 384), SurfaceLevel(8, 512), SurfaceLevel(6, 512))
        // 緯度 35° の画素の間隔は z10 で約 83 m、z9 で 125 m、z8 で 250 m、z6 で 1,002 m。
        // 段の点の間隔は 25 m・100 m・300 m・1,000 m。どの段も粗い 25 m は、最も細かい z10。
        val z = TerrainPanorama.RINGS.map { PanoramaCover.level(levels, it, 35.0)?.z }
        assertEquals(listOf(10, 10, 8, 8), z)
        assertEquals(null, PanoramaCover.level(emptyList(), ring, 35.0))
    }

    @Test
    fun readsCoverAtPoints() {
        val c = cover(forest = 255, water = 0)
        assertEquals(1.0, c.forestAt(0.3, -0.7), 1e-9)
        assertEquals(0.0, c.waterAt(0.3, -0.7), 1e-9)
        assertTrue(c.forestAt(3.0, 0.0).isNaN(), "格子の外")
        assertEquals(0.0, c.waterAt(3.0, 0.0), 1e-9)
        // 水域の濃さは、0.15 以下の所を塗らず、濃い所を塗り切る。
        assertEquals(0.0, cover(0, 25).waterAt(0.0, 0.0), 1e-9)
        assertEquals(0.55, cover(0, 77).waterAt(0.0, 0.0), 0.01)
        assertEquals(1.0, cover(0, 130).waterAt(0.0, 0.0), 1e-9)
    }

    @Test
    fun keepsFaintWaterBetweenGridPoints() {
        // 木曽付近の z9/451/201 にある、濃さ 51 の細い筋と両岸の並び。
        val water = byteArrayOf(0, 51, 34, 17, 51, 17, 17, 51, 17)
        val river = PanoramaCover(listOf(PanoramaRing(1.0, 3)), listOf(ByteArray(9)), listOf(water))
        for (y in listOf(-1.0, -0.5, 0.0, 0.5, 1.0)) {
            assertTrue(river.waterAt(0.0, y) > 0.0)
            assertEquals(0.0, river.waterAt(-1.0, y))
            assertEquals(0.0, river.waterAt(1.0, y))
        }
        assertEquals(0.0, cover(0, 38).waterAt(0.0, 0.0))
        assertTrue(cover(0, 68).waterAt(0.0, 0.0) in 0.3..0.4)
    }

    @Test
    fun narrowRiverKeepsItsCenterWithoutTintingTheBanks() {
        // 中央の列だけ水域の濃さが 0.4。岸へ向かって左右対称に薄くなる。
        val water = ByteArray(25) { if (it % 5 == 2) 102 else 0 }
        val river = PanoramaCover(listOf(ring), listOf(ByteArray(25)), listOf(water))
        assertEquals(1.0, river.waterAt(0.0, 0.0))
        for (sign in listOf(-1.0, 1.0)) {
            assertEquals(0.5, river.waterAt(sign * 0.25, 0.0), 1e-9)
            assertEquals(0.0, river.waterAt(sign * 0.35, 0.0))
        }
    }

    @Test
    fun paletteMixesForestAndWater() {
        val p = PanoramaPalette(
            listOf(0.0 to 0x808080), sea = 0x0000FF, haze = 0xFFFFFF, skyHorizon = 0xFF0000,
            shadeStrength = 0.0, openStops = listOf(0.0 to 0x000000), forestStops = listOf(0.0 to 0xC8C8C8),
        )
        // 地表データが無ければ標高の段彩だけで塗る。
        assertEquals(0xFF808080.toInt(), p.ground(500.0, false, 1.0, 0.0))
        assertEquals(0xFF646464.toInt(), p.ground(500.0, false, 1.0, 0.0, forest = 0.5))
        assertEquals(0xFF0000FF.toInt(), p.ground(500.0, false, 1.0, 0.0, forest = 0.5, water = 1.0))
        // 水面は空を映す。
        assertEquals(0xFFFF0000.toInt(), p.ground(500.0, false, 1.0, 0.0, forest = 0.0, water = 1.0, reflection = 1.0))
        assertEquals(0xFF800080.toInt(), p.ground(0.0, true, 1.0, 0.0, reflection = 0.5))
    }

    @Test
    fun missingTileGraduallyReplacesFullWaterColor() {
        val water = ByteArray(25) { -1 }.also { it[13] = 0 }
        val gaps = ByteArray(25).also { it[13] = -1 }
        val cover = PanoramaCover(listOf(ring), listOf(ByteArray(25)), listOf(water), listOf(gaps))
        fun color(x: Double) = cover.withCover(x, 0.0) { forest, wet, gap ->
            assertEquals(1.0, wet)
            PanoramaPalette.VIEW.surface(0.0, false, 1.0, forest, wet, 0.0, gap)
        }
        assertEquals(0xFF7FA3BE.toInt(), color(0.0))
        assertEquals(0xFF8CABC1.toInt(), color(0.1))
        assertEquals(0xFFA5BBC6.toInt(), color(0.3))
        assertEquals(0xFFCCD4CE.toInt(), color(0.6))
    }

    @Test
    fun shadesAndHazesMissingTiles() {
        val p = PanoramaPalette(listOf(0.0 to 0), sea = 0, haze = 0, skyHorizon = 0, shadeStrength = 1.0)
        val shaded = p.surface(0.0, false, 0.5, 0.0, 0.0, 0.0, gap = 1.0)
        assertEquals(0xFF807A6C.toInt(), shaded)
        assertEquals(0xFF403D36.toInt(), p.hazed(shaded, 0.5))
    }

    @Test
    fun rendersWaterFromCover() {
        val p = PanoramaPalette(
            listOf(0.0 to 0xFFFFFF), sea = 0x0000FF, haze = 0x0000FF, skyHorizon = 0x0000FF,
            shadeStrength = 0.0, openStops = listOf(0.0 to 0xFFFFFF), forestStops = listOf(0.0 to 0xFFFFFF),
        )
        val view = PanoramaView(degPerPx = 0.5, topDeg = 1.0, bottomDeg = -30.0)
        fun bottom(c: PanoramaCover?, elevation: Float = 100f): Int {
            val flat = PanoramaGrid(listOf(ring), listOf(FloatArray(25) { elevation }))
            val eyeM = TerrainPanorama.eyeAltitude(null, elevation.toDouble())
            val image = IntArray(view.width * view.height)
            TerrainPanorama.render(flat, eyeM, view, p, image, 0, 1, c)
            return image[(view.height - 1) * view.width] and 0xFFFFFF
        }
        val level = SurfaceLevel(9, 8)
        val (f, w, g) = PanoramaCover.sample(DoubleArray(50), level, listOf(level)) { _, _ -> null }
        val absent = PanoramaCover(listOf(ring), listOf(f), listOf(w), listOf(g))
        assertEquals(0xFFF4D8, bottom(absent))
        assertEquals(0xFFF4D8, bottom(absent, Float.NaN))
        absent.withCover(0.0, 0.0) { _, _, gap -> assertEquals(1.0, gap) }
        assertEquals(0xFFFFFF, bottom(null))
        assertEquals(0xFFFFFF, bottom(cover(0, 0)))
        assertEquals(0x0000FF, bottom(cover(0, 255)))
        for (h in listOf(0f, -2.8f, -3.85f)) {
            assertEquals(TerrainPanorama.EYE_ABOVE_GROUND_M, TerrainPanorama.eyeAltitude(null, h.toDouble()))
            assertEquals(0xFFFFFF, bottom(cover(0, 0), h))
            assertEquals(0x0000FF, bottom(cover(0, 255), h))
            assertEquals(0xFFFFFF, bottom(null, h))
        }
        assertEquals(0xFFFFFF, bottom(null, Float.NaN))
        assertEquals(0xFFFFFF, bottom(cover(0, 0), Float.NaN))
        assertEquals(0x0000FF, bottom(cover(0, 255), Float.NaN))
    }
}

// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TerrainPanoramaTest {
    @Test
    fun draftSpacingIncreasesSymmetricallyFromFrontToBack() {
        val view = TerrainPanorama.previewView(350.0).copy(compactDraft = true)
        assertEquals(0.08, view.degPerPx)
        assertEquals(0.0, view.columnAngle(0.0))
        assertEquals(180.0, view.columnAngle(780.0))
        assertEquals(360.0, view.columnAngle(1560.0))
        var previous = 0.0
        for (i in 0 until 780) {
            val angle = view.columnAngle(i.toDouble())
            assertEquals(i.toDouble(), view.x(view.leftDeg + angle), 1e-6)
            assertEquals(360.0, angle + view.columnAngle(1560.0 - i), 1e-10)
            val step = view.columnAngle(i + 1.0) - angle
            assertTrue(step >= previous - 1e-10)
            previous = step
        }
        assertEquals(0.08, view.columnAngle(1.0), 1e-9)
        assertTrue(previous < 1.0)
        assertEquals(8.0, view.copy(compactDraft = false).columnAngle(100.0))
    }

    @Test
    fun resumedRaysMatchFullTraversal() {
        val base = PanoramaView(0.125, 8.0, -8.0, 355.0, 10.0)
        for (altitude in listOf(eye, 1200.0, eye)) {
            for (v in listOf(base, base.copy(bottomDeg = 1.0), base.copy(topDeg = -1.0))) {
                fun draw(saved: Boolean) = IntArray(v.width * v.height).also {
                    TerrainPanorama.render(grid, altitude, v, PanoramaPalette.VIEW, it, rememberRays = saved)
                }
                assertContentEquals(draw(false), draw(true))
            }
        }
        // 200 km まで延ばしても、140 km までにたどる地点は変わらない。
        assertEquals(1060, TerrainPanorama.distances.count { it <= 140 })
        assertEquals(1131, TerrainPanorama.distances.size)
    }

    @Test
    fun shadeTablesMatchDirectColor() {
        val p = PanoramaPalette(listOf(0.0 to 0x000000, 2550.0 to 0xFFFFFF), 0, 0, 0, shadeStrength = 0.5)
        for (h in listOf(0.0, 4.9, 5.1, 100.5, 2549.0, 5000.0)) {
            for (s in listOf(0.0, 0.7, 1.0, 1.6)) {
                val c = ((h / 2550.0).coerceAtMost(1.0) * 255).roundToInt()
                val lit = (c * (1 + (s - 1) * 0.5)).roundToInt().coerceAtMost(255)
                assertEquals((0xFF shl 24) or (lit * 0x010101), p.surface(h, false, s, Double.NaN, 0.0, 0.0))
            }
        }
    }

    /** 標高 100 m の平地の、北へ 10 km の所に高さ 1,100 m・裾の半径 3 km の円すいの山がある地形。 */
    private fun ground(east: Double, north: Double): Double = 100 + max(0.0, 1000 * (1 - hypot(east, north - 10) / 3))

    private val rings = listOf(PanoramaRing(2.0, 81), PanoramaRing(20.0, 401))
    private val grid = PanoramaGrid(rings, rings.map { ring ->
        FloatArray(ring.samples * ring.samples) {
            val a = it % ring.samples
            val b = it / ring.samples
            ground(a * ring.stepKm - ring.halfKm, ring.halfKm - b * ring.stepKm).toFloat()
        }
    })
    private val eye = TerrainPanorama.eyeAltitude(100.0)

    @Test
    fun eyeStaysFixedAtHaruna() {
        // 榛名山の登録標高と地形 z11 での補間値。従来は足もとを下げても地面の中にいた。
        val summit = 1218.51
        val terrain = 1248.6484375
        val flat = PanoramaGrid(listOf(PanoramaRing(1.0, 81)), listOf(FloatArray(81 * 81) { terrain.toFloat() }))
        val eyeM = TerrainPanorama.eyeAltitude(summit, flat.heightAt(0.0, 0.0))
        assertEquals(summit + TerrainPanorama.EYE_ABOVE_GROUND_M, eyeM)
        val lowered = PanoramaFoot.lowered(flat, eyeM)
        assertTrue(lowered.heightAt(0.0, 0.0) <= eyeM - 1.99)
        assertEquals(terrain, lowered.heightAt(0.0, 0.25))
        assertEquals(terrain + 40, PanoramaFoot.of(flat, eyeM).lower(terrain + 40, 0.05))
        assertEquals(TerrainPanorama.eyeAltitude(summit), TerrainPanorama.eyeAltitude(summit, 1217.45))
        assertEquals(TerrainPanorama.eyeAltitude(summit), TerrainPanorama.eyeAltitude(summit, Double.NaN))
        assertEquals(TerrainPanorama.eyeAltitude(terrain), TerrainPanorama.eyeAltitude(null, terrain))
        assertEquals(TerrainPanorama.eyeAltitude(terrain), TerrainPanorama.eyeAltitude(Double.NaN, terrain))
        assertEquals(TerrainPanorama.EYE_ABOVE_GROUND_M, TerrainPanorama.eyeAltitude(null, Double.NaN))
    }

    @Test
    fun heightsFromFinestRing() {
        assertEquals(100.0, grid.heightAt(0.5, -1.0), 1e-3)
        assertEquals(1100.0, grid.heightAt(0.0, 10.0), 1.0)
        assertEquals(600.0, grid.heightAt(1.5, 10.0), 10.0)
        assertTrue(grid.heightAt(25.0, 0.0).isNaN(), "格子の外")
        assertEquals(0.05, grid.stepAt(1.0, 1.0), 1e-9)
        assertEquals(0.1, grid.stepAt(5.0, 1.0), 1e-9)
    }

    @Test
    fun drawsMountainWhereItIsSeen() {
        val view = PanoramaView(degPerPx = 0.1, topDeg = 10.0, bottomDeg = -5.0)
        val image = IntArray(view.width * view.height)
        TerrainPanorama.render(grid, eye, view, PanoramaPalette.VIEW, image)
        val x = view.x(0.0).toInt()
        val peakRow = view.y(GeoMath.elevationAngleDeg(eye, 1100.0, 10.0)).roundToInt()
        // 山頂の少し上は空、少し下は地面
        assertEquals(TerrainPanorama.SKY, image[(peakRow - 3) * view.width + x])
        assertNotEquals(TerrainPanorama.SKY, image[(peakRow + 3) * view.width + x])
        // 東には山が無いので、同じ高さは空
        val east = view.x(90.0).toInt()
        assertEquals(TerrainPanorama.SKY, image[(peakRow + 3) * view.width + east])
        // 地平線の下は地面で埋まる
        val below = view.y(-1.0).toInt()
        assertNotEquals(TerrainPanorama.SKY, image[below * view.width + east])
    }

    @Test
    fun hidesPeaksBehindNearMountain() {
        assertFalse(TerrainPanorama.isVisible(grid, eye, 15.0, 0.0, 500.0), "山の向こうの低い山")
        assertTrue(TerrainPanorama.isVisible(grid, eye, 15.0, 0.0, 3000.0), "山より高く見える山")
        assertTrue(TerrainPanorama.isVisible(grid, eye, 5.0, 0.0, 300.0), "手前の山")
        assertTrue(TerrainPanorama.isVisible(grid, eye, 15.0, 90.0, 500.0), "山の無い方角")
        assertTrue(TerrainPanorama.isVisible(grid, eye, 10.0, 0.0, 1100.0), "山頂そのもの")
        assertFalse(TerrainPanorama.isVisible(grid, eye, 30.0, 90.0, 500.0), "格子の外")
    }

    /** 一辺 [halfKm] km・[samples] 点の 1 段だけの格子。標高は [height](東・北の km から m)。 */
    private fun singleRing(halfKm: Double, samples: Int, height: (Double, Double) -> Double): PanoramaGrid {
        val ring = PanoramaRing(halfKm, samples)
        return PanoramaGrid(listOf(ring), listOf(FloatArray(samples * samples) {
            val a = it % samples
            val b = it / samples
            height(a * ring.stepKm - halfKm, halfKm - b * ring.stepKm).toFloat()
        }))
    }

    @Test
    fun skipUnusedSurfaceColors() {
        val p = PanoramaPalette.VIEW
        val reflected = p.blend(p.sea, p.skyHorizon, 0.4)
        for (forest in listOf(0.0, 0.35, 1.0)) {
            val land = p.blend(p.openStops.first().second, p.forestStops.first().second, forest)
            for (water in listOf(0.0, 0.65, 1.0)) {
                assertEquals(p.blend(land, reflected, water), p.surface(0.0, false, 1.0, forest, water, 0.4))
            }
        }
        assertEquals(reflected, p.surface(0.0, true, 0.3, 0.0, 0.0, 0.4))
        val map = 0xFF56789A.toInt()
        assertEquals(map, p.draped(0, map, false, 1.0, 0.7))
        assertEquals(map, p.draped(0, map, true, 0.3, 0.7))
    }

    @Test
    fun sharedShadeMatchesFourHeights() {
        val light = doubleArrayOf(0.3, -0.4, 0.8)
        for (east in listOf(0.0, 0.123, 1.999, 2.01, 2.213, 19.99)) {
            for (north in listOf(-0.721, 0.0, 9.367)) {
                val s = grid.stepAt(east, north)
                val dx = (grid.heightAt(east + s, north) - grid.heightAt(east - s, north)) / (2 * s * 1000)
                val dy = (grid.heightAt(east, north + s) - grid.heightAt(east, north - s)) / (2 * s * 1000)
                val lambert = (-dx * light[0] - dy * light[1] + light[2]) / kotlin.math.sqrt(dx * dx + dy * dy + 1)
                val expected = if (lambert.isNaN()) 1.0 else (lambert / light[2]).coerceIn(0.0, 1.6)
                assertEquals(expected, grid.shade(east, north, light))
            }
        }
    }

    @Test
    fun heightAtEveryCornerAndJustOutside() {
        val ring = PanoramaRing(1.0, 4)
        val terrain = PanoramaGrid(listOf(ring), listOf(FloatArray(16) { it.toFloat() }))
        assertEquals(0.0, terrain.heightAt(-1.0, 1.0))
        assertEquals(3.0, terrain.heightAt(1.0, 1.0))
        assertEquals(12.0, terrain.heightAt(-1.0, -1.0))
        assertEquals(15.0, terrain.heightAt(1.0, -1.0))
        assertTrue(terrain.heightAt(-1.00001, 1.0).isNaN())
    }

    @Test
    fun interpolateInsideCellAndOnEdge() {
        val grid = PanoramaGrid(listOf(PanoramaRing(1.0, 2)), listOf(floatArrayOf(10f, 50f, 90f, 130f)))
        assertEquals(80.0, grid.heightAt(-0.5, -0.5))
        assertEquals(60.0, grid.heightAt(0.5, 0.5))
        assertEquals(70.0, grid.heightAt(-1.0, -0.5))
        assertEquals(130.0, grid.heightAt(1.0, -1.0))
    }

    @Test
    fun missingNeighbourDoesNotLoseTheHeightOnAGridPoint() {
        // 中心の東隣の 1 点だけが求められない。中心の標高は、重みが 0 の東隣に関わらず求まる。
        val ring = PanoramaRing(1.0, 21)
        val center = 10 * 21 + 10
        val heights = FloatArray(21 * 21) { 100f }.also { it[center + 1] = Float.NaN }
        val single = PanoramaGrid(listOf(ring), listOf(heights))
        assertEquals(100.0, single.heightAt(0.0, 0.0), 1e-9)
        assertEquals(100.0 + TerrainPanorama.EYE_ABOVE_GROUND_M, TerrainPanorama.eyeAltitude(single.heightAt(0.0, 0.0)), 1e-9)
        // 点の間で求められない点があれば、求められた点だけで重みを割り直す。
        assertEquals(100.0, single.heightAt(0.05, 0.02), 1e-6)
        // 細かい段で求められない点があれば、粗い段で求め直す。
        val coarse = PanoramaRing(2.0, 21)
        val twoRings = PanoramaGrid(listOf(ring, coarse), listOf(heights, FloatArray(21 * 21) { 200f }))
        assertEquals(200.0, twoRings.heightAt(0.05, 0.02), 1e-6)
        assertEquals(100.0, twoRings.heightAt(0.0, 0.0), 1e-9)
    }

    @Test
    fun ridgeInFrontOfThePeakHidesIt() {
        // 標高 100 m の平地で、北へ 0.8 km に標高 200 m の尾根(東西に延びる)、1 km に標高 120 m の山頂がある。
        val ridge = singleRing(2.0, 161) { _, north -> if (abs(north - 0.8) <= 0.03) 200.0 else 100.0 }
        val eyeM = TerrainPanorama.eyeAltitude(100.0)
        assertFalse(TerrainPanorama.isVisible(ridge, eyeM, 1.0, 0.0, 120.0), "手前の高い尾根に隠れる")
        // 山頂より低い自分の斜面は、山頂のすぐ手前で見上げる角度が高くても隠さない。
        val slope = singleRing(2.0, 161) { _, north -> if (north in 0.9..1.0) 100 + 20 * (north - 0.9) / 0.1 else 100.0 }
        assertTrue(TerrainPanorama.isVisible(slope, eyeM, 1.0, 0.0, 120.0), "山頂の手前の自分の斜面")
    }

    @Test
    fun ridgeSurvivesWhenTheFarSlopeStartsInTheSameRow() {
        // 手前の尾根は約 1.14°。奥の斜面が同じ行から見え始めても、列ごとに線が残る。
        val grid = singleRing(4.0, 161) { _, north ->
            if (north <= 1.0) 100 + 20 * north else 100 + maxOf(0.0, north - 2) * 80
        }
        val view = PanoramaView(0.25, 6.0, -1.0, -1.0, 2.0)
        val white = PanoramaPalette(listOf(0.0 to 0xffffff), sea = 0xffffff, haze = 0xffffff, skyHorizon = 0, shadeStrength = 0.0)
        val pixels = IntArray(view.width * view.height)
        TerrainPanorama.render(grid, 100.0, view, white, pixels, 0, view.width)
        for (x in 0 until view.width) {
            assertTrue((pixels[20 * view.width + x] and 255) < 200, "x=$x")
        }
    }

    @Test
    fun flatGroundHasOnlyTheSkylineLine() {
        // 標高 100 m の平地では、幅 2 画素の線が空との境の 3 行にまたがる。
        val flat = singleRing(20.0, 401) { _, _ -> 100.0 }
        val white = PanoramaPalette(listOf(0.0 to 0xFFFFFF), sea = 0xFFFFFF, haze = 0xFFFFFF, skyHorizon = 0x000000, shadeStrength = 0.0)
        val view = PanoramaView(degPerPx = 0.06, topDeg = 1.0, bottomDeg = -3.0)
        val image = IntArray(view.width * view.height)
        val eyeM = TerrainPanorama.eyeAltitude(100.0)
        TerrainPanorama.render(flat, eyeM, view, white, image, 0, 1)
        val column = (0 until view.height).map { image[it * view.width] and 0xFFFFFF }
        val top = column.indexOfFirst { it != 0 }
        val darkened = column.withIndex().filter { (y, c) -> y >= top && c != 0xFFFFFF }.map { it.index }
        assertEquals(listOf(top, top + 1, top + 2), darkened)
    }

    @Test
    fun ridgeLineIsNotDrawnOnTheBottomRows() {
        // 空との境が画像の下端の近くに来るとき、下の 2 行には線を引かない(画面で下へ引き伸ばすため)。
        val flat = singleRing(20.0, 401) { _, _ -> 100.0 }
        val white = PanoramaPalette(listOf(0.0 to 0xFFFFFF), sea = 0xFFFFFF, haze = 0xFFFFFF, skyHorizon = 0x000000, shadeStrength = 0.0)
        val eyeM = TerrainPanorama.eyeAltitude(100.0)
        fun column(rows: Int): List<Int> {
            val view = PanoramaView(degPerPx = 0.06, topDeg = 1.0, bottomDeg = 1.0 - rows * 0.06)
            assertEquals(rows, view.height)
            val image = IntArray(view.width * view.height)
            TerrainPanorama.render(flat, eyeM, view, white, image, 0, 1)
            return (0 until rows).map { image[it * view.width] and 0xFFFFFF }
        }
        val top = column(60).indexOfFirst { it != 0 }
        for (below in 0..3) {
            val darkened = column(top + 1 + below).drop(top).map { it != 0xFFFFFF }
            assertEquals(List(below + 1) { it < below - 1 }, darkened, "below=$below")
        }
    }

    @Test
    fun groundUnderfootIsNotPaintedWithOneColor() {
        // 標高 100 m の平地の、視点から 20 m より外だけを水域にする。30 m 先から描き始めていたときは、足もとまで水の色で塗っていた。
        val ring = PanoramaRing(0.5, 201)
        val flat = singleRing(ring.halfKm, ring.samples) { _, _ -> 100.0 }
        val water = ByteArray(ring.samples * ring.samples) { i ->
            val e = i % ring.samples * ring.stepKm - ring.halfKm
            val n = ring.halfKm - i / ring.samples * ring.stepKm
            if (hypot(e, n) > 0.02) -1 else 0
        }
        val cover = PanoramaCover(listOf(ring), listOf(ByteArray(water.size)), listOf(water))
        val view = PanoramaView(degPerPx = 0.1, topDeg = 1.0, bottomDeg = -30.0)
        val image = IntArray(view.width * view.height)
        val eyeM = TerrainPanorama.eyeAltitude(100.0)
        TerrainPanorama.render(flat, eyeM, view, PanoramaPalette.VIEW, image, 0, 1, cover)
        fun colorAt(km: Double) = image[view.y(GeoMath.elevationAngleDeg(eyeM, 100.0, km)).toInt() * view.width]
        assertNotEquals(colorAt(0.04), colorAt(0.01))
    }

    @Test
    fun viewGrowsForSteepPeaks() {
        assertEquals(PanoramaView(), TerrainPanorama.fitView(listOf(5.0, 12.0)))
        assertEquals(28.0, TerrainPanorama.fitView(listOf(5.0, 26.6)).topDeg)
        assertEquals(TerrainPanorama.MAX_TOP_DEG, TerrainPanorama.fitView(listOf(70.0)).topDeg)
        assertEquals(PanoramaView(), TerrainPanorama.fitView(emptyList()))
    }

    @Test
    fun viewGrowsDownForSteepSlopesUnderfoot() {
        // 1 km 下ると 1,000 m 下がる円錐の山頂では、足もとの斜面を 45° より深く見下ろすので、画像の下端を広げる。
        val cone = singleRing(2.0, 201) { e, n -> 1000 - 1000 * hypot(e, n) }
        val lowest = TerrainPanorama.lowestGroundDeg(cone, TerrainPanorama.eyeAltitude(1000.0))
        assertTrue(lowest < -45 && lowest > -50, "lowest=$lowest")
        val view = TerrainPanorama.fitView(listOf(5.0), lowestDeg = lowest)
        assertEquals(kotlin.math.floor(lowest - 1), view.bottomDeg)
        assertEquals(PanoramaView().topDeg, view.topDeg)
        // 平地では足もとが浅いので広げない。崖は下限で止める。
        val flat = singleRing(2.0, 41) { _, _ -> 100.0 }
        val flatLowest = TerrainPanorama.lowestGroundDeg(flat, TerrainPanorama.eyeAltitude(100.0))
        assertEquals(PanoramaView(), TerrainPanorama.fitView(listOf(5.0), lowestDeg = flatLowest))
        assertEquals(TerrainPanorama.MIN_BOTTOM_DEG, TerrainPanorama.fitView(listOf(5.0), lowestDeg = -80.0).bottomDeg)
        val empty = PanoramaGrid(listOf(PanoramaRing(2.0, 3)), listOf(FloatArray(9) { Float.NaN }))
        assertTrue(TerrainPanorama.lowestGroundDeg(empty, 100.0).isNaN())
    }

    @Test
    fun previewDrawingStopsShortOfCompletionUntilShown() {
        assertEquals(0.8f, TerrainPanorama.previewDrawProgress(0f))
        assertEquals(0.895f, TerrainPanorama.previewDrawProgress(0.5f), 1e-6f)
        assertEquals(0.99f, TerrainPanorama.previewDrawProgress(1f), 1e-6f)
    }

    @Test
    fun previewAndFullShareTerrainAndVerticalRange() {
        val k = TerrainPanorama.PREVIEW_COARSENESS.toDouble()
        val draft = TerrainPanorama.previewView(312.0).copy(topDeg = 36.0, bottomDeg = -27.0)
        assertEquals(PanoramaView(topDeg = 36.0, bottomDeg = -27.0), TerrainPanorama.fullView(draft))
        assertEquals(PanoramaView().degPerPx * k, TerrainPanorama.PREVIEW_VIEW.degPerPx, 1e-12)
        assertEquals(PanoramaView().width / TerrainPanorama.PREVIEW_COARSENESS, TerrainPanorama.PREVIEW_VIEW.width)
    }

    @Test
    fun footColorAveragesTheBottomRow() {
        val view = PanoramaView(degPerPx = 90.0, topDeg = 0.0, bottomDeg = -180.0)
        val pixels = IntArray(view.width * view.height) { 0xFF000000.toInt() }
        val row = (view.height - 1) * view.width
        pixels[row] = 0xFF204060.toInt()
        pixels[row + 1] = 0xFF4060A0.toInt()
        pixels[row + 2] = 0xFF204060.toInt()
        pixels[row + 3] = 0xFF4060A0.toInt()
        assertEquals(0xFF305080.toInt(), TerrainPanorama.footColor(pixels, view))
    }

    @Test
    fun choosesLevelPerRing() {
        val levels = (9..13).map { TerrainLevel(it.toLong(), it, 1.0, 1.0, TerrainSlopeMode.LOCAL_HERMITE) }
        // 緯度 35° の制御点の間隔は z13 で約 62 m、z12 で 125 m、z11 で 250 m、z10 で 501 m、z9 で 1,002 m。
        val z = TerrainPanorama.RINGS.map { TerrainPanorama.ringLevel(levels, it, 35.0)?.z }
        assertEquals(listOf(13, 13, 11, 10), z)
        assertEquals(null, TerrainPanorama.ringLevel(emptyList(), TerrainPanorama.RINGS[0], 35.0))
    }

    @Test
    fun ringPointsAroundViewer() {
        val ring = PanoramaRing(10.0, 3)
        val p = TerrainPanorama.ringPoints(35.0, 138.0, ring)
        assertEquals(18, p.size)
        // 真ん中は視点、北西の角は方位 315° へ 14.1 km
        assertEquals(35.0, p[8], 1e-9)
        assertEquals(138.0, p[9], 1e-9)
        assertEquals(hypot(10.0, 10.0), GeoMath.distanceKm(35.0, 138.0, p[0], p[1]), 1e-6)
        assertEquals(315.0, GeoMath.bearingDeg(35.0, 138.0, p[0], p[1]), 0.1)
    }

    @Test
    fun ringPointsMatchDestinationAcrossDateLine() {
        for (n in listOf(8, 9)) {
            val ring = PanoramaRing(144.0, n)
            val points = TerrainPanorama.ringPoints(36.3, 179.9, ring)
            for (i in 0 until n * n) {
                val east = i % n * ring.stepKm - ring.halfKm
                val north = ring.halfKm - i / n * ring.stepKm
                val (lat, lon) = GeoMath.destination(36.3, 179.9, hypot(east, north), Math.toDegrees(kotlin.math.atan2(east, north)))
                assertEquals(lat, points[i * 2], 1e-10)
                assertEquals(lon, points[i * 2 + 1], 1e-10)
            }
        }
    }

    @Test
    fun ringPointsByRows() {
        val ring = PanoramaRing(16.0, 9)
        val whole = TerrainPanorama.ringPoints(36.3, 137.6, ring)
        // 行を分けて別々に書いても、まとめて求めたものと同じになる。
        val out = DoubleArray(whole.size)
        TerrainPanorama.ringPoints(36.3, 137.6, ring, out, 5, 9)
        TerrainPanorama.ringPoints(36.3, 137.6, ring, out, 0, 5)
        assertContentEquals(whole, out)
        assertFailsWith<IllegalArgumentException> { TerrainPanorama.ringPoints(36.3, 137.6, ring, out, 3, 10) }
    }

    @Test
    fun viewMapsAnglesToPixels() {
        val view = PanoramaView(degPerPx = 0.5, topDeg = 10.0, bottomDeg = -10.0)
        assertEquals(720, view.width)
        assertEquals(40, view.height)
        assertEquals(180.0, view.x(90.0), 1e-9)
        assertEquals(0.0, view.x(360.0), 1e-9)
        assertEquals(20.0, view.y(0.0), 1e-9)
        assertTrue(abs(view.y(10.0)) < 1e-9)
    }

    @Test
    fun paletteBlendsHazeAndSea() {
        val p = PanoramaPalette(listOf(0.0 to 0x000000, 1000.0 to 0xC8C8C8), sea = 0x0000FF, haze = 0xFFFFFF,
            skyHorizon = 0x000000, shadeStrength = 0.0)
        assertEquals(0xFF646464.toInt(), p.ground(500.0, false, 1.0, 0.0))
        assertEquals(0xFFFFFFFF.toInt(), p.ground(500.0, false, 1.0, 1.0))
        assertEquals(0xFF0000FF.toInt(), p.ground(500.0, true, 0.3, 0.0))
    }

    @Test
    fun listsVisiblePeaksByPriority() {
        fun peak(id: String, distance: Double, bearing: Double, elevation: Double?, tags: List<String> = emptyList()) =
            NearbyMountain(Mountain(id, id, 0.0, 0.0, elevation, tags = tags), distance, bearing)
        val peaks = listOf(
            peak("behind", 15.0, 0.0, 500.0),
            peak("cone", 10.0, 0.0, 1100.0),
            peak("east", 8.0, 90.0, 400.0),
            peak("famous", 12.0, 180.0, 300.0, listOf("日本百名山")),
            peak("unknown", 5.0, 200.0, null),
            peak("here", 0.01, 0.0, 100.0),
        )
        val visible = TerrainPanorama.visiblePeaks(grid, eye, peaks)
        // 山として見えている高さの順。タグ 1 つの上乗せ(1°)では、高さの小さい famous は east を抜かない。
        assertEquals(listOf("cone", "east", "famous"), visible.map { it.peak.mountain.id })
        assertEquals(GeoMath.elevationAngleDeg(eye, 1100.0, 10.0), visible[0].angleDeg, 1e-9)
        // 画像の範囲(上端 5°)の外になる cone(約 5.7°)は除く。
        val inView = TerrainPanorama.visiblePeaks(grid, eye, peaks, PanoramaView(topDeg = 5.0))
        assertEquals(listOf("east", "famous"), inView.map { it.peak.mountain.id })
    }

    @Test
    fun drawsAndNamesFarPeaksOnlyWithinTheChosenDistance() {
        // 北へ 157 km(筑波山から富士山まで)に、標高 3,776 m の山を置く。
        fun build(km: Int): PanoramaGrid {
            val rings = TerrainPanorama.rings(km)
            return PanoramaGrid(rings, rings.map { ring ->
                FloatArray(ring.samples * ring.samples) {
                    val east = it % ring.samples * ring.stepKm - ring.halfKm
                    val north = ring.halfKm - it / ring.samples * ring.stepKm
                    max(0.0, 3776 * (1 - hypot(east, north - 157) / 15)).toFloat()
                }
            }, limitKm = km.toDouble())
        }
        val eye = 880.0
        val fuji = listOf(NearbyMountain(Mountain("fuji", "富士山", 0.0, 0.0, 3776.0), 157.0, 0.0))
        val view = PanoramaView(degPerPx = 0.1, topDeg = 5.0, bottomDeg = -5.0, leftDeg = 359.0, spanDeg = 2.0)
        for ((km, seen) in listOf(140 to false, 200 to true)) {
            val grid = build(km)
            assertEquals(km.toDouble(), grid.viewKm, 1e-9)
            assertEquals(grid.viewKm, PanoramaFoot.lowered(grid, eye).viewKm, 1e-9)
            assertEquals(if (seen) listOf("fuji") else emptyList(),
                TerrainPanorama.visiblePeaks(grid, eye, fuji).map { it.peak.mountain.id })
            // 山頂の少し下の行が、地面の色で塗られているか。
            val row = view.y(GeoMath.elevationAngleDeg(eye, 3000.0, 157.0)).toInt()
            val direct = IntArray(view.width * view.height)
            TerrainPanorama.render(grid, eye, view, PanoramaPalette.VIEW, direct)
            assertEquals(seen, direct[row * view.width + view.width / 2] != TerrainPanorama.SKY)
            // 本番の描画に使う記録も、同じ距離で打ち切る。
            val column = PanoramaSequence(grid, eye).prepare(view).columns[view.width / 2]
            assertTrue(TerrainPanorama.distances[column.sample(column.count - 1)] <= km)
            assertEquals(seen, column.angle(column.count - 1) > 0)
        }
    }

    @Test
    fun ringsFollowTheChosenDistance() {
        // 既定(140 km)は今までの段のまま。
        assertEquals(TerrainPanorama.RINGS, TerrainPanorama.rings(TerrainPanorama.DEFAULT_DISTANCE_KM))
        assertTrue(TerrainPanorama.DEFAULT_DISTANCE_KM in TerrainPanorama.DISTANCE_CHOICES_KM)
        assertEquals(TerrainPanorama.MAX_DISTANCE_KM, TerrainPanorama.DISTANCE_CHOICES_KM.last().toDouble())
        // 200 km は、外側の段だけを同じ間隔のまま広げる。
        val far = TerrainPanorama.rings(200)
        assertEquals(TerrainPanorama.RINGS.dropLast(1), far.dropLast(1))
        assertEquals(TerrainPanorama.RINGS.last().stepKm, far.last().stepKm, 1e-9)
        assertTrue(far.last().halfKm > 200)
        // 短くすると、内側の 2 段の外に、その距離までの 1 段だけを置く。
        for (km in listOf(30, 50)) {
            val rings = TerrainPanorama.rings(km)
            assertEquals(TerrainPanorama.RINGS.take(2), rings.take(2))
            assertEquals(3, rings.size)
            assertEquals(km.toDouble(), PanoramaGrid(rings, rings.map { FloatArray(it.samples * it.samples) }).reachKm, 1e-9)
        }
        // 下書きと本番に共通の格子。
        val preview = TerrainPanorama.rings(30)
        assertEquals(listOf(4.0, 16.0, 30.0), preview.map { it.halfKm })
        // 遠い山は格子の外なので見えない。
        assertFalse(TerrainPanorama.isVisible(singleRing(30.0, 61) { _, _ -> 0.0 }, 100.0, 40.0, 0.0, 3000.0))
    }

    @Test
    fun prefersNearPeaksThatLookLargeOverFarFamousPeaks() {
        // 標高 2,000 m の山頂(裾の半径 2 km)から見る。北へ 6 km に標高 1,500 m の山(裾の半径 3 km)、
        // 東へ 40 km に、平地から頭だけ出る標高 1,400 m のタグ 2 つの山。
        val grid = singleRing(50.0, 401) { east, north ->
            100 + max(0.0, 1900 * (1 - hypot(east, north) / 2)) + max(0.0, 1400 * (1 - hypot(east, north - 6) / 3))
        }
        val eye = TerrainPanorama.eyeAltitude(2000.0)
        fun peak(id: String, distance: Double, bearing: Double, elevation: Double, tags: List<String> = emptyList()) =
            NearbyMountain(Mountain(id, id, 0.0, 0.0, elevation, tags = tags), distance, bearing)
        val near = peak("near", 6.0, 0.0, 1500.0)
        val far = peak("far", 40.0, 90.0, 1400.0, listOf("日本百名山", "日本の主な山岳標高"))
        val visible = TerrainPanorama.visiblePeaks(grid, eye, listOf(far, near))
        // 見上げる角度は far の方が大きい(near は見下ろす)が、山として大きく見える near を先にする。
        assertTrue(visible.first { it.peak.mountain.id == "far" }.angleDeg > visible.first { it.peak.mountain.id == "near" }.angleDeg)
        assertEquals(listOf("near", "far"), visible.map { it.peak.mountain.id })
        // near は麓から山頂まで見えるので 10° を超え、far は 2° 程度。
        assertTrue(visible[0].apparentDeg > 10, "near: ${visible[0].apparentDeg}")
        assertEquals(2.0, visible[1].apparentDeg, 1.0)
    }

    @Test
    fun placesPeaksOnScreen() {
        val screen = PanoramaScreen(widthPx = 600.0, headingDeg = 350.0, pxPerDeg = PanoramaScreen.pxPerDeg(600.0, 60.0), horizonY = 300.0)
        assertEquals(10.0, screen.pxPerDeg, 1e-9)
        assertEquals(60.0, screen.fovDeg, 1e-9)
        assertEquals(400.0, screen.x(0.0), 1e-9)
        assertEquals(100.0, screen.x(330.0), 1e-9)
        assertEquals(250.0, screen.y(5.0), 1e-9)
        assertEquals(30.0, PanoramaScreen.zoomedFov(60.0, 2f), 1e-9)
        assertEquals(PanoramaScreen.MAX_FOV_DEG, PanoramaScreen.zoomedFov(60.0, 0.1f), 1e-9)
        // 幅 800 画素に 60° なので、右へ 200 画素で 15° 左を向く。北をまたいでも 0〜360° に収める。
        assertEquals(355.0, PanoramaScreen.swipedHeading(10.0, 200.0, 800.0, 60.0), 1e-9)
        assertEquals(20.0, PanoramaScreen.swipedHeading(350.0, -400.0, 800.0, 60.0), 1e-9)
        assertEquals(10.0, PanoramaScreen.swipedHeading(10.0, 200.0, 0.0, 60.0), 1e-9)
        // 縦を強調すると、縦の位置だけが伸びる
        val tall = screen.copy(verticalScale = 2.5)
        assertEquals(175.0, tall.y(5.0), 1e-9)
        assertEquals(400.0, tall.x(0.0), 1e-9)
    }

    @Test
    fun initialFovPutsImageBottomAtIcons() {
        // 画像の下端が、画面の下端から inset の高さに来る。
        fun bottomY(fov: Double, width: Double, height: Double, skyline: Double, bottom: Double): Double {
            val pxPerDeg = PanoramaScreen.pxPerDeg(width, fov)
            val screen = PanoramaScreen(width, 0.0, pxPerDeg, PanoramaScreen.horizonY(height, pxPerDeg, skyline))
            return PanoramaPerspective(screen, height).y(0.0, bottom)
        }
        // iPhone SE の大きさ
        val small = PanoramaScreen.initialFov(375.0, 647.0, 146.0, skylineDeg = 2.5, bottomDeg = -15.0)
        assertTrue(small > 30 && small < 35, "$small")
        assertEquals(647.0 - 146, bottomY(small, 375.0, 647.0, 2.5, -15.0), 0.01)
        // 地平線が上限・下限に当たるとき、稜線が分からないとき
        for (skyline in listOf(-8.0, 12.0, Double.NaN)) {
            val fov = PanoramaScreen.initialFov(400.0, 800.0, 100.0, skyline, -20.0)
            if (fov > 30 && fov < 60) assertEquals(700.0, bottomY(fov, 400.0, 800.0, skyline, -20.0), 0.01, "$skyline")
            else assertTrue(fov == 30.0 || fov == 60.0)
        }
        // 縦に長い画面の平地では下限で止める。足もとまで描いた山頂では広げたままにする。
        assertEquals(30.0, PanoramaScreen.initialFov(411.0, 870.0, 140.0, 1.0, -15.0), 1e-9)
        assertEquals(60.0, PanoramaScreen.initialFov(411.0, 870.0, 140.0, 1.0, -60.0), 1e-9)
        // 横画面など、範囲を変えられる。
        val wide = PanoramaScreen.initialFov(870.0, 411.0, 60.0, 1.0, -15.0, maxDeg = PanoramaScreen.MAX_FOV_DEG)
        assertTrue(wide > 60 && wide < 120, "$wide")
        assertEquals(351.0, bottomY(wide, 870.0, 411.0, 1.0, -15.0), 0.01)
        // 稜線を置く高さを変えると、その高さで画像の下端を合わせる。
        val ratio = PanoramaScreen.LANDSCAPE_SKYLINE_RATIO
        val lowered = PanoramaScreen.initialFov(870.0, 411.0, 60.0, 1.0, -15.0, maxDeg = 120.0, skylineRatio = ratio)
        val vertical = PanoramaScreen.pxPerDeg(870.0, lowered)
        assertTrue(lowered > wide && lowered < 120, "$lowered")
        val screen = PanoramaScreen(870.0, 0.0, vertical, PanoramaScreen.horizonY(411.0, vertical, 1.0, ratio))
        assertEquals(351.0, PanoramaPerspective(screen, 411.0).y(0.0, -15.0), 0.01)
        // 大きさが決まる前は既定の幅
        assertEquals(60.0, PanoramaScreen.initialFov(0.0, 0.0, 0.0, 1.0, -15.0), 1e-9)
    }

    @Test
    fun originRuleDoesNotFlickerAtBoundary() {
        // 30m で離れたとみなし、20m 以内に戻るまでは離れたまま。
        assertFalse(PanoramaOriginRule.left(false, 0.029))
        assertTrue(PanoramaOriginRule.left(false, 0.03))
        assertTrue(PanoramaOriginRule.left(true, 0.021))
        assertFalse(PanoramaOriginRule.left(true, 0.02))
        // 現在地が分からないあいだは変えない。
        assertTrue(PanoramaOriginRule.left(true, null))
        assertFalse(PanoramaOriginRule.left(false, null))
    }

    @Test
    fun previewRequiresSameViewpointAndDistance() {
        val key = PanoramaPreviewKey(35.0, 139.0, null, 140)
        assertEquals(key, key.copy())
        assertNotEquals(key, key.copy(lat = 35.00001))
        assertNotEquals(key, key.copy(lon = 139.00001))
        assertNotEquals(key, key.copy(groundM = 0.0))
        assertNotEquals(key, key.copy(distanceKm = 50))
        val current = key.copy(gps = GpsAltitude(266.0, 5.0))
        assertNotEquals(key, current)
        assertNotEquals(current, key.copy(gps = GpsAltitude(266.0, 50.0)))
    }

    @Test
    fun skylineMatchesMaximumAngleAtEveryPoint() {
        // 北は山頂、南は平地。山頂より高い視点からの負の仰角も比べる。
        for (altitude in listOf(eye, 1500.0)) {
            val angles = TerrainPanorama.skylineAngles(grid, altitude, stepDeg = 180.0)
            for ((i, direction) in listOf(1.0, -1.0).withIndex()) {
                var best = Double.NEGATIVE_INFINITY
                var d = TerrainPanorama.START_KM
                while (d <= grid.reachKm) {
                    best = max(best, GeoMath.elevationAngleDeg(altitude, grid.heightAt(0.0, d * direction), d))
                    d += max(TerrainPanorama.MIN_STEP_KM, d * TerrainPanorama.STEP_RATIO)
                }
                assertEquals(best, angles[i], 1e-10)
            }
        }
    }

    @Test
    fun skylineSectionsMatchFullCircle() {
        val expected = TerrainPanorama.skylineAngles(grid, eye)
        for (workers in 2..4) {
            val parts = (0 until workers).flatMap { i ->
                TerrainPanorama.skylineAngles(grid, eye, fromDeg = 360 * i / workers, untilDeg = 360 * (i + 1) / workers)
            }
            assertEquals(expected, parts)
        }
    }

    @Test
    fun skylineFollowsTerrain() {
        // 北の山の方位だけ高く、ほかの方位は平地なので地平線(0° のわずか下)
        val peak = GeoMath.elevationAngleDeg(eye, 1100.0, 10.0)
        assertEquals(peak, TerrainPanorama.skylineDeg(grid, eye, fraction = 1.0), 0.2)
        val median = TerrainPanorama.skylineDeg(grid, eye, fraction = 0.5)
        assertTrue(median < 0.0 && median > -0.5, "平地の方位の稜線は地平線のすぐ下: $median")
        val empty = PanoramaGrid(listOf(PanoramaRing(2.0, 3)), listOf(FloatArray(9) { Float.NaN }))
        assertTrue(TerrainPanorama.skylineDeg(empty, eye).isNaN())
    }

    @Test
    fun needsTerrainWithinReach() {
        assertTrue(TerrainPanorama.hasTerrain(grid))
        val rings = listOf(PanoramaRing(2.0, 11), PanoramaRing(20.0, 11))
        fun withKnown(near: Int, far: Int) =
            PanoramaGrid(rings, listOf(near, far).map { count -> FloatArray(121) { if (it < count) 100f else Float.NaN } })
        // どの段もデータの外(遠い沖、海外など)なら、眺望を作らない。
        assertFalse(TerrainPanorama.hasTerrain(withKnown(0, 0)))
        // 船の上のように視点のまわりが海だけでも、遠くに陸があれば作る。
        assertTrue(TerrainPanorama.hasTerrain(withKnown(0, 1)))
        assertTrue(TerrainPanorama.hasTerrain(withKnown(1, 0)))
        assertEquals(25.0 / 121, withKnown(25, 0).knownFraction(0), 1e-12)
    }

    @Test
    fun seesPeakFromTheSea() {
        // 視点のまわり 8 km は標高が分からない(海)。北 15 km に、標高 1,000 m の円すいの島がある。
        val rings = listOf(PanoramaRing(4.0, 41), PanoramaRing(40.0, 161))
        val sea = PanoramaGrid(rings, rings.map { ring ->
            FloatArray(ring.samples * ring.samples) { i ->
                val east = i % ring.samples * ring.stepKm - ring.halfKm
                val north = ring.halfKm - i / ring.samples * ring.stepKm
                val h = 1000 - kotlin.math.hypot(east, north - 15) * 250
                if (h > 0) h.toFloat() else Float.NaN
            }
        })
        assertTrue(TerrainPanorama.hasTerrain(sea))
        val eyeM = TerrainPanorama.eyeAltitude(null, TerrainPanorama.observerGroundM(sea.heightAt(0.0, 0.0), GpsAltitude(12.0, 5.0)))
        assertEquals(TerrainPanorama.EYE_ABOVE_GROUND_M, eyeM)
        // 海岸の近くの海は補間で標高が負になることがある。視点が海面の下に入らないようにする。
        assertEquals(TerrainPanorama.EYE_ABOVE_GROUND_M, TerrainPanorama.eyeAltitude(null, -16.0))
        val lowered = PanoramaFoot.lowered(sea, eyeM)
        val island = NearbyMountain(Mountain("island", "island", 0.0, 0.0, 1000.0), 15.0, 0.0)
        assertEquals(1, TerrainPanorama.visiblePeaks(lowered, eyeM, listOf(island)).size)
        // 足もとの標高が分からなくても、画像の範囲は決まり、島は空に重なり、手前は平らな面として描かれる。
        val view = TerrainPanorama.fitView(
            TerrainPanorama.skylineAngles(lowered, eyeM), PanoramaView(degPerPx = 0.5), TerrainPanorama.footBottomDeg(sea, lowered, eyeM))
        val pixels = IntArray(view.width * view.height)
        TerrainPanorama.render(lowered, eyeM, view, PanoramaPalette.VIEW, pixels)
        assertTrue(pixels[view.y(2.0).toInt() * view.width] != TerrainPanorama.SKY)
        assertEquals(TerrainPanorama.SKY, pixels[view.y(2.0).toInt() * view.width + view.width / 2])
        assertTrue((0 until view.width).all { pixels[(view.height - 1) * view.width + it] != TerrainPanorama.SKY })
    }

    @Test
    fun stopsCheckingPeaksWhenCancelled() {
        val peaks = listOf(NearbyMountain(Mountain("cone", "cone", 0.0, 0.0, 1100.0), 10.0, 0.0))
        assertEquals(1, TerrainPanorama.visiblePeaks(grid, eye, peaks).size)
        assertEquals(emptyList(), TerrainPanorama.visiblePeaks(grid, eye, peaks) { true })
    }

    @Test
    fun horizonKeepsSkylineInView() {
        // 稜線 2° を、縦 20 画素/° で高さ 1,000 画素の 45% に置く
        assertEquals(490.0, PanoramaScreen.horizonY(1000.0, 20.0, 2.0), 1e-9)
        // 谷底で稜線が高くても、地平線は画面の 8 割より下に下げない
        assertEquals(800.0, PanoramaScreen.horizonY(1000.0, 20.0, 30.0), 1e-9)
        // 山頂で稜線が地平線より下でも、3.5 割より上に上げない
        assertEquals(350.0, PanoramaScreen.horizonY(1000.0, 20.0, -10.0), 1e-9)
        assertEquals(600.0, PanoramaScreen.horizonY(1000.0, 20.0, Double.NaN), 1e-9)
        // 横画面は稜線を下げ、上に山名の札の余白をとる。
        assertEquals(540.0, PanoramaScreen.horizonY(1000.0, 20.0, 2.0, PanoramaScreen.LANDSCAPE_SKYLINE_RATIO), 1e-9)
    }

    @Test
    fun picksNearestLabelWithinReach() {
        // 4 だけ離れて縦に並ぶ札。
        val boxes = listOf(PanoramaLabels.Area(100.0, 100.0, 180.0, 116.0), PanoramaLabels.Area(100.0, 120.0, 180.0, 136.0))
        assertEquals(0, PanoramaLabels.nearest(boxes, 140.0, 110.0, 12.0))
        // 先の札からも 12 以内だが、中に入っている後の札を選ぶ。
        assertEquals(1, PanoramaLabels.nearest(boxes, 140.0, 121.0, 12.0))
        assertEquals(1, PanoramaLabels.nearest(boxes, 140.0, 148.0, 12.0))
        assertNull(PanoramaLabels.nearest(boxes, 140.0, 149.0, 12.0))
        assertNull(PanoramaLabels.nearest(emptyList(), 140.0, 110.0, 12.0))
    }

    @Test
    fun stacksLabelsWithoutOverlap() {
        val c = { x: Double -> PanoramaLabels.Candidate(x, 200.0, 80.0, 20.0) }
        val placed = PanoramaLabels.place(listOf(c(100.0), c(120.0), c(140.0), c(160.0), c(400.0), c(590.0)), 600.0, maxCount = 10)
        // 近い 4 つのうち 3 つを 3 段に積み、4 つ目は出さない。画面からはみ出す札も出さない。
        assertEquals(
            listOf(PanoramaLabels.Placed(0, 200.0), PanoramaLabels.Placed(1, 176.0), PanoramaLabels.Placed(2, 152.0), PanoramaLabels.Placed(4, 200.0)),
            placed,
        )
        assertEquals(2, PanoramaLabels.place(listOf(c(100.0), c(120.0), c(400.0)), 600.0, maxCount = 2).size)
        // 上の目盛りにかかる段は使わず、下のボタンにかかる札は上の段へずらす。どの段も収まらない札は出さず、数にも入れない。
        // 0 段目は 180〜200、1 段目は 156〜176、2 段目は 132〜152(上の目盛り 150 にかかるので使わない)。
        val bounded = PanoramaLabels.place(
            listOf(c(100.0), c(120.0), c(140.0), c(500.0)), 600.0, maxCount = 3, minTop = 150.0, maxBottom = 210.0,
        )
        assertEquals(listOf(PanoramaLabels.Placed(0, 200.0), PanoramaLabels.Placed(1, 176.0), PanoramaLabels.Placed(3, 200.0)), bounded)
        // 下端 230 の札は、0 段目(210〜230)が下のボタン 210 にかかるので 1 段目(186〜206)に置く。
        val shifted = PanoramaLabels.place(
            listOf(PanoramaLabels.Candidate(300.0, 230.0, 80.0, 20.0)), 600.0, 5, minTop = 150.0, maxBottom = 210.0,
        )
        assertEquals(listOf(PanoramaLabels.Placed(0, 206.0)), shifted)
    }

    @Test
    fun keepsLabelsAwayFromAvoidedArea() {
        val c = { x: Double -> PanoramaLabels.Candidate(x, 200.0, 80.0, 20.0) }
        // 右端のボタン(540〜600、170〜210)にかかる札は、1 段目(156〜176)でもかかるので 2 段目(132〜152)に置く。
        val button = listOf(PanoramaLabels.Area(540.0, 170.0, 600.0, 210.0))
        assertEquals(
            listOf(PanoramaLabels.Placed(0, 152.0), PanoramaLabels.Placed(1, 200.0)),
            PanoramaLabels.place(listOf(c(550.0), c(300.0)), 600.0, maxCount = 5, avoid = button),
        )
        // どこにも置けなければ出さず、数にも入れない。
        assertEquals(
            listOf(PanoramaLabels.Placed(1, 200.0)),
            PanoramaLabels.place(listOf(c(550.0), c(300.0)), 600.0, maxCount = 1, minTop = 160.0, maxBottom = 210.0, avoid = button),
        )
    }

    @Test
    fun slidesLabelsWhenTopIsBlocked() {
        // 札の高さ 20、山頂は札の下端の 10 下。上端 100。
        fun placed(vararg peakY: Double) = PanoramaLabels.place(
            peakY.map { PanoramaLabels.Candidate(300.0, it - 10, 80.0, 20.0, it) }, 600.0, maxCount = 5,
            minTop = 100.0, maxBottom = 300.0, visibleTop = 0.0,
        )
        fun place(vararg peakY: Double) = placed(*peakY).map { it.index to it.bottom }
        fun pointers(vararg peakY: Double) = placed(*peakY).map { it.pointer }
        // 余白があれば山頂の上、足りなければ上端(100)に付ける。山頂が札より上に来ても、画面に見えていれば出す。
        assertEquals(listOf(0 to 130.0), place(140.0))
        assertEquals(listOf(0 to 120.0), place(125.0))
        assertEquals(listOf(0 to 120.0), place(20.0))
        // 上端に付けると山頂(110)にかかるときは、山頂を隠さないように 10 下(120〜140)へ置く。
        assertEquals(listOf(0 to 140.0), place(110.0))
        assertEquals(listOf(0 to 140.0, 1 to 164.0), place(110.0, 110.0))
        assertEquals(emptyList(), place(-1.0))
        // 同じ場所の 2 つ目は、上が空いていれば上、空いていなければ山頂の下。
        assertEquals(listOf(0 to 150.0, 1 to 126.0), place(160.0, 160.0))
        assertEquals(listOf(0 to 120.0, 1 to 155.0), place(125.0, 125.0))
        // 上の段が上端にかかっても、すきまがあれば 1 つ目の上の空いた所に置く。
        assertEquals(listOf(0 to 144.0, 1 to 120.0), place(154.0, 156.0))
        // 離れすぎる所までは動かさない。
        assertEquals(listOf(0 to 120.0, 1 to 155.0, 2 to 179.0), place(125.0, 125.0, 125.0, 125.0))
        // ほかの札に押されて山頂の下に来た札には線を引く。1 枚だけでも山頂の上に収まらないほど拡大したら、
        // 山頂のすぐ下(札 1 枚分のずれまで)では引かず、それより離れたら引く。
        assertEquals(listOf(true, true), pointers(125.0, 125.0))
        assertEquals(listOf(true), pointers(120.0))
        assertEquals(listOf(false, false, true), pointers(119.0, 119.0, 119.0))
        assertEquals(listOf(false), pointers(20.0))
    }

    @Test
    fun observerUsesGpsAltitudeOnlyWhenClearlyHigher() {
        // 日和田山の山頂近く(低精細の地形では 179 m、GPS では 266 m)と、上空。
        assertEquals(266.0, TerrainPanorama.observerGroundM(179.0, GpsAltitude(266.0, 5.0)))
        assertEquals(1500.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(1500.0, 5.0)))
        // 差が小さい・GPS の方が低い・GPS の標高が分からないときは、地形の標高。
        assertEquals(230.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(230.0, 5.0)))
        assertEquals(200.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(229.9, 5.0)))
        assertEquals(200.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(100.0, 5.0)))
        assertEquals(200.0, TerrainPanorama.observerGroundM(200.0, null))
        assertEquals(200.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(Double.NaN, 5.0)))
        // 誤差が大きければ、その 2 倍以上高いときだけ使う。誤差が分からなければ使わない。
        assertEquals(200.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(279.0, 40.0)))
        assertEquals(280.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(280.0, 40.0)))
        assertEquals(200.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(1500.0, null)))
        assertEquals(200.0, TerrainPanorama.observerGroundM(200.0, GpsAltitude(1500.0, -1.0)))
        // 海(0 m 未満)とデータの外は 0 m と比べる。
        assertEquals(40.0, TerrainPanorama.observerGroundM(Double.NaN, GpsAltitude(40.0, 5.0)))
        assertTrue(TerrainPanorama.observerGroundM(Double.NaN, GpsAltitude(10.0, 5.0)).isNaN())
    }

    @Test
    fun labelsDoNotHideOtherSummits() {
        // 手前の低い山(0)の札が、奥の高い山(1)の山頂(300, 185)にちょうど重なる。
        val candidates = listOf(
            PanoramaLabels.Candidate(310.0, 195.0, 80.0, 20.0, 205.0),
            PanoramaLabels.Candidate(300.0, 175.0, 80.0, 20.0, 185.0),
        )
        val summits = candidates.map { PanoramaLabels.Summit(it.x, it.peakY) }
        fun place(summits: List<PanoramaLabels.Summit>, minTop: Double) =
            PanoramaLabels.place(candidates, 600.0, maxCount = 5, minTop = minTop, summits = summits).map { it.index to it.bottom }
        assertEquals(195.0, place(emptyList(), 0.0).first().second)
        // 1 段上げて山頂を見せる。奥の山の札は、それを避けてさらに上へ置く。
        assertEquals(listOf(0 to 171.0, 1 to 127.0), place(summits, 0.0))
        // 隠さずに置ける所が無ければ、隠れても札を出す。
        val low = PanoramaLabels.place(candidates.take(1), 600.0, maxCount = 5, minTop = 170.0, maxBottom = 200.0, summits = summits)
        assertEquals(195.0, low.single().bottom)
    }
}

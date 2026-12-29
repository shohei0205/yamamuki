// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PanoramaDetailTest {
    @Test
    fun prefetchStaysOutsideViewAndFollowsMovement() {
        val base = PanoramaView()
        val v = PanoramaView(0.125, 4.0, -4.0, 356.0, 8.0)
        val sides = PanoramaDetail.prefetch(base, null, v)
        assertEquals(listOf(4.0, 354.5), sides.map { it.leftDeg })
        assertEquals(listOf(12, 12), sides.map { it.width })
        assertEquals(sides, PanoramaDetail.prefetch(base, v.copy(degPerPx = 0.25), v))
        assertTrue(PanoramaDetail.prefetch(base, null, base).isEmpty())
        val up = v.copy(topDeg = 5.0, bottomDeg = -3.0)
        assertEquals(listOf(PanoramaDetail.ahead(base, v, up)!!), PanoramaDetail.prefetch(base, v, up))
        assertTrue(PanoramaDetail.prefetch(base, v, up.copy(leftDeg = 358.0)).isEmpty())
        val wide = v.copy(degPerPx = 0.005, spanDeg = 100.0)
        assertTrue(PanoramaDetail.prefetch(base, null, wide).sumOf { it.width * it.height } <= PanoramaDetail.TILE_PIXELS / 4)
    }

    @Test
    fun tilesAndLookAheadRespectPixelAlignment() {
        val a = PanoramaView(0.125, 4.0, -4.0, 356.0, 8.0)
        val b = a.copy(leftDeg = 358.0)
        assertEquals(32 to 8, PanoramaDetail.tileOffset(a, PanoramaView(0.125, 3.0, 0.0, 0.0, 2.0)))
        assertNull(PanoramaDetail.tileOffset(a, a.copy(leftDeg = 356.01)))
        assertNull(PanoramaDetail.tileOffset(a, a.copy(degPerPx = 0.25)))
        val side = assertNotNull(PanoramaDetail.ahead(PanoramaView(), a, b))
        assertEquals(6.0, side.leftDeg)
        assertEquals(16, side.width)
        val up = a.copy(topDeg = 5.0, bottomDeg = -3.0)
        val strip = assertNotNull(PanoramaDetail.ahead(PanoramaView(), a, up))
        assertEquals(6.0, strip.topDeg)
        assertEquals(8, strip.height)
        assertNull(PanoramaDetail.ahead(up, a, up))
        assertNull(PanoramaDetail.ahead(PanoramaView(), a, up.copy(leftDeg = 358.0)))
    }

    private val base = PanoramaView()

    /** iPhone SE(750×1334 画素)で、方位の幅 [fov] 度を入れたときの画面。 */
    private fun screen(fov: Double, heading: Double = 100.0, width: Double = 750.0) =
        PanoramaScreen(width, heading, PanoramaScreen.pxPerDeg(width, fov), horizonY = 700.0)

    @Test
    fun stripAcrossNorth() {
        val old = PanoramaView(0.5, leftDeg = 358.0, spanDeg = 20.0)
        val next = old.copy(leftDeg = 2.0)
        val right = assertNotNull(PanoramaDetail.update(old, next))
        assertEquals(8, right.strips.single().view.width)
        assertEquals(18.0, right.strips.single().view.leftDeg)
        assertEquals(listOf(32, 8, 0), listOf(right.strips.single().x, right.oldX, right.newX))
        val left = assertNotNull(PanoramaDetail.update(next, old))
        assertEquals(358.0, left.strips.single().view.leftDeg)
        assertEquals(listOf(0, 0, 8), listOf(left.strips.single().x, left.oldX, left.newX))
        assertNull(PanoramaDetail.update(old, old))
        assertNull(PanoramaDetail.update(old, next.copy(leftDeg = 2.1)))
        assertNull(PanoramaDetail.update(old, next.copy(leftDeg = 18.0)))
        assertNull(PanoramaDetail.update(old, next.copy(topDeg = 21.1)))
        assertNull(PanoramaDetail.update(old, next.copy(degPerPx = 0.25)))
    }

    @Test
    fun gpuOnlyRedrawsWholeImageWhenBothAxesNeedStrips() {
        val old = PanoramaView(0.125, 5.0, -5.0, 30.0, 20.0)
        val up = old.copy(topDeg = 6.0, bottomDeg = -4.0)
        val diagonal = up.copy(leftDeg = 31.0)
        assertNull(PanoramaDetail.update(old, diagonal, gpu = true))
        assertNull(PanoramaDetail.update(diagonal, old, gpu = true))
        assertEquals(2, assertNotNull(PanoramaDetail.update(old, diagonal, gpu = false)).strips.size)
        assertNotNull(PanoramaDetail.update(old, up, gpu = true))
        assertNotNull(PanoramaDetail.update(up, diagonal, gpu = true))
    }

    @Test
    fun verticalStripHandlesClippedEdges() {
        val old = PanoramaView(0.125, 5.0, -5.0, 30.0, 20.0)
        val up = old.copy(topDeg = 6.0, bottomDeg = -3.0)
        val top = assertNotNull(PanoramaDetail.update(old, up))
        assertEquals(listOf(0, 8, 0, 8, 64), listOf(top.strips.single().y, top.strips.single().view.height, top.oldY, top.newY, top.copyHeight))
        val bottom = assertNotNull(PanoramaDetail.update(up, old))
        assertEquals(listOf(64, 16, 8, 0, 64), listOf(bottom.strips.single().y, bottom.strips.single().view.height, bottom.oldY, bottom.newY, bottom.copyHeight))
        assertEquals(2, PanoramaDetail.padded(bottom.strips.single().view, old).firstRow)
        assertEquals(18, PanoramaDetail.padded(bottom.strips.single().view, old).view.height)
        assertNull(PanoramaDetail.update(old, up.copy(topDeg = 6.01)))
        assertNull(PanoramaDetail.update(old, up.copy(bottomDeg = 5.0)))
        assertEquals(2, assertNotNull(PanoramaDetail.update(old, up.copy(bottomDeg = -6.0))).strips.size)
        val diagonal = assertNotNull(PanoramaDetail.update(old, up.copy(leftDeg = 31.0)))
        assertEquals(listOf(8, 0, 0, 8, 152, 64), with(diagonal) {
            listOf(oldX, oldY, newX, newY, copyWidth, copyHeight)
        })
        assertEquals(listOf(listOf(152, 0, 8, 72), listOf(0, 0, 152, 8)),
            diagonal.strips.map { listOf(it.x, it.y, it.view.width, it.view.height) })
    }

    @Test
    fun verticalPanKeepsColumnsWhenHeadingDrifts() {
        val screen = PanoramaScreen(1600.0, 90.0, 1600.0 / 15, 1152.0)
        val old = assertNotNull(PanoramaDetail.view(base, screen, 2560.0))
        val next = assertNotNull(PanoramaDetail.view(base, screen.copy(headingDeg = 93.0, horizonY = 1472.0), 2560.0, old))
        val strip = assertNotNull(PanoramaDetail.update(old, next))
        assertEquals(old.leftDeg, next.leftDeg)
        assertEquals(200, strip.strips.single().view.height)
        assertEquals(old.width, strip.strips.single().view.width)
    }

    @Test
    fun loadingUsesRequestedRidgeWidth() {
        val zoom = screen(15.0)
        val target = assertNotNull(PanoramaDetail.view(base, zoom, 1334.0))
        assertEquals(2.0, PanoramaDetail.ridgeWidth(base, target, zoom), 1e-9)
        assertEquals(PanoramaDetail.ridgeWidth(target, null, zoom), PanoramaDetail.ridgeWidth(base, target, zoom))
        assertEquals(1.5, PanoramaDetail.ridgeWidth(base, null, screen(60.0)), 1e-9)
        assertEquals(1.0, PanoramaDetail.ridgeWidth(base, null, screen(60.0, width = 300.0)))
    }

    @Test
    fun drawsOnlyWhenMagnified() {
        assertNull(PanoramaDetail.view(base, screen(60.0), 1334.0), "360° の画像で足りる")
        assertNull(PanoramaDetail.view(base, screen(31.0), 1334.0))
        assertEquals(0.03, assertNotNull(PanoramaDetail.view(base, screen(29.0), 1334.0)).degPerPx, 1e-12)
        assertEquals(0.02, assertNotNull(PanoramaDetail.view(base, screen(15.0), 1334.0)).degPerPx, 1e-12)
        // 画素の多い端末でも、細かさは上限まで。
        assertEquals(0.015, assertNotNull(PanoramaDetail.view(base, screen(15.0, width = 1320.0), 2868.0)).degPerPx, 1e-12)
        assertNull(PanoramaDetail.view(base, screen(15.0, width = 0.0), 1334.0))
    }

    @Test
    fun coversTheScreenAndStaysInsideTheBase() {
        for (heading in listOf(0.0, 3.0, 100.0, 359.9)) {
            val view = assertNotNull(PanoramaDetail.view(base, screen(15.0, heading), 1334.0))
            val center = Heading.delta(view.leftDeg + view.spanDeg / 2, heading)
            assertTrue(abs(center) + 7.5 <= view.spanDeg / 2, "左右が画面を覆う")
            // 上は地平線から 14°、下は 12.68°。
            assertTrue(view.topDeg >= 14 && view.topDeg < 14.0601, "top=${view.topDeg}")
            assertTrue(view.bottomDeg <= -12.68 && view.bottomDeg > -12.7401, "bottom=${view.bottomDeg}")
            assertTrue(view.width * view.height < base.width * base.height, "360° の画像より画素が少ない")
        }
        // 画像の範囲の外は描かない。
        val view = assertNotNull(PanoramaDetail.view(PanoramaView(topDeg = 5.0, bottomDeg = -5.0), screen(15.0), 1334.0))
        assertEquals(5.0, view.topDeg, 1e-9)
        assertEquals(-5.0, view.bottomDeg, 1e-9)
    }

    @Test
    fun keepsTheCurrentRangeWhileItIsEnough() {
        val view = assertNotNull(PanoramaDetail.view(base, screen(15.0), 1334.0))
        assertEquals(view, PanoramaDetail.view(base, screen(15.0, heading = 104.0), 1334.0, view))
        assertEquals(view.degPerPx, PanoramaDetail.view(base, screen(15.5), 1300.0, view)?.degPerPx)
        assertNotEquals(view, PanoramaDetail.view(base, screen(15.0, heading = 110.0), 1334.0, view), "端に近づいた")
        assertNotEquals(view, PanoramaDetail.view(base, screen(25.0), 1334.0, view), "細かさが変わった")
        assertNull(PanoramaDetail.view(base, screen(60.0), 1334.0, view))
    }

    @Test
    fun limitsPixelsOnLargeScreens() {
        // 折りたたみ端末やタブレットでも、画素数の上限に収め、画面を覆う。
        for ((width, height) in listOf(2076.0 to 2152.0, 1848.0 to 2960.0, 2960.0 to 1848.0)) {
            for (step in 0..42) {
                for (bottomDeg in listOf(-15.0, -60.0)) {
                    val fov = 15 + step * 2.5
                    val large = PanoramaScreen(width, 100.0, PanoramaScreen.pxPerDeg(width, fov), horizonY = height * 0.5)
                    val view = PanoramaDetail.view(PanoramaView(topDeg = 45.0, bottomDeg = bottomDeg), large, height) ?: continue
                    assertTrue(view.width * view.height <= PanoramaDetail.MAX_PIXELS * 1.01, "$width $fov°: ${view.width}×${view.height}")
                    val center = Heading.delta(view.leftDeg + view.spanDeg / 2, 100.0)
                    assertTrue(abs(center) + fov / 2 <= view.spanDeg / 2, "$width $fov°")
                }
            }
        }
        val fold = assertNotNull(PanoramaDetail.view(base, screen(60.0, width = 2076.0), 2152.0), "拡大しなくても粗く見える画面では描き直す")
        assertEquals(0.03, fold.degPerPx, 1e-12)
    }

    private fun hills(): PanoramaGrid = PanoramaGrid(
        listOf(PanoramaRing(10.0, 201)),
        listOf(FloatArray(201 * 201) { (500 + 300 * sin(it % 201 / 9.0) * cos(it / 201 / 7.0)).toFloat() }),
    )

    private fun render(grid: PanoramaGrid, eyeM: Double, view: PanoramaView) =
        IntArray(view.width * view.height).also { TerrainPanorama.render(grid, eyeM, view, PanoramaPalette.VIEW, it) }

    @Test
    fun partOfTheViewMatchesTheWholeImage() {
        // 同じ細かさなら、一部の方位・仰角だけを描いても 360° の画像と同じ絵になる(北をまたぐ範囲も)。
        val grid = hills()
        val eye = TerrainPanorama.eyeAltitude(grid.heightAt(0.0, 0.0))
        val whole = PanoramaView(0.5, 20.0, -30.0)
        val part = PanoramaView(0.5, 10.0, -30.0, leftDeg = 350.0, spanDeg = 30.0)
        val a = render(grid, eye, whole)
        val b = render(grid, eye, part)
        assertEquals(60, part.width)
        assertEquals(10.0, part.x(355.0), 1e-9)
        val different = b.indices.count { i ->
            b[i] != a[(i / part.width + 20) * whole.width + (700 + i % part.width) % 720]
        }
        // 北をまたぐと角度の端数が変わるので、ごく一部の画素は違ってよい。
        assertTrue(different < b.size * 0.01, "different=$different")
    }

    @Test
    fun slopeIsNotPaintedInFlatBands() {
        // 1 歩(10 m)が 10 行ほどになる急な斜面でも、行ごとの標高の色で塗る。1 歩ごとの色なら 91 色までしか出ない。
        val slope = PanoramaGrid(
            listOf(PanoramaRing(4.0, 321)),
            listOf(FloatArray(321 * 321) { max(0, 160 - it / 321) * 20f }),
        )
        val gray = PanoramaPalette(listOf(0.0 to 0x000000, 1100.0 to 0xFFFFFF), sea = 0, haze = 0, skyHorizon = 0, shadeStrength = 0.0)
        val view = PanoramaView(0.015, 36.0, 30.0, leftDeg = 0.0, spanDeg = 0.15)
        val image = IntArray(view.width * view.height).also { TerrainPanorama.render(slope, 100.0, view, gray, it) }
        val colors = List(view.height) { image[it * view.width] }.toSet().size
        assertTrue(colors > 130, "colors=$colors")
    }

    @Test
    fun fadesFootLikeTheWholeImage() {
        val whole = PanoramaView(0.5, 20.0, -20.0)
        val part = PanoramaView(0.25, 0.0, -20.0, leftDeg = 10.0, spanDeg = 5.0)
        val white = 0xFFFFFFFF.toInt()
        val foot = 0xFF000000.toInt()
        val image = IntArray(part.width * part.height) { white }
        TerrainPanorama.fadeFoot(image, part, whole, foot)
        // 360° の画像は 80 行のうち下の 5 行(2.5°)でなじませるので、倍の細かさでは 10 行になる。
        assertEquals(white, image[69 * part.width])
        assertNotEquals(white, image[70 * part.width])
        assertEquals(foot, image[79 * part.width])
    }

    @Test
    fun gpuInputHasTheLeftBearing() {
        val part = PanoramaView(0.5, 10.0, -10.0, leftDeg = 350.0, spanDeg = 30.0)
        val input = PanoramaGpuInput(hills(), 0.0, part, PanoramaPalette.VIEW)
        assertEquals(60, input.width)
        assertEquals(350f, input.floats[7])
    }
}

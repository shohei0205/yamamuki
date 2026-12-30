// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PanoramaFrameTest {
    /** 足もとを 40° 見下ろせる山頂からの、縦画面の眺望。 */
    private val summit = PanoramaFrame(400.0, 870.0, 220.0, skylineDeg = 0.0, highestDeg = 2.0, bottomDeg = -40.0, initialFovDeg = 60.0)

    @Test
    fun onlyPerspectivePansAtFullZoomOut() {
        val flat = summit.copy(perspective = false)
        for (fov in listOf(60.0, 90.0, PanoramaScreen.MAX_FOV_DEG)) {
            val start = PanoramaAim(10.0, fov)
            assertEquals(0.0..0.0, flat.tiltRange(fov))
            assertEquals(0.0, flat.swiped(start, 0.0, -100.0, turns = false).tiltDeg)
            for (dy in listOf(-500.0, -100.0, 100.0, 500.0)) {
                val after = summit.swiped(start, 0.0, dy, turns = false)
                assertEquals(dy.coerceIn(-174.0, 174.0), summit.screen(after).horizonY - summit.screen(start).horizonY, 1e-9)
                assertEquals(start.headingDeg, after.headingDeg)
            }
        }
        val nothing = summit.copy(skylineDeg = Double.NaN, highestDeg = Double.NaN, bottomDeg = Double.NaN)
        assertEquals(0.0..0.0, nothing.tiltRange(20.0))
    }

    @Test
    fun looksDownUntilImageBottom() {
        val aim = summit.swiped(PanoramaAim(10.0, 15.0), 30.0, -5000.0, turns = false)
        val screen = summit.screen(aim)
        // 画像の下端をふだんより画面の高さの 20 % 上に動かせる。
        assertEquals(650.0 - 174.0, PanoramaPerspective(screen, summit.heightPx).y(0.0, -40.0), 1e-9)
        assertTrue(screen.horizonY < 0)
        // 方位モードでは向きを変えない。
        assertEquals(10.0, aim.headingDeg)
        // 見上げる側も、最も高い稜線を画面の高さの 20 % だけ下に動かせる。
        val up = summit.screen(summit.swiped(PanoramaAim(10.0, 15.0), 0.0, 5000.0, turns = false))
        assertEquals(870 * PanoramaScreen.SKYLINE_RATIO + 174.0, PanoramaPerspective(up, summit.heightPx).y(0.0, 2.0), 1e-9)
    }

    @Test
    fun perspectiveKeepsExtraTravelInLandscape() {
        // 地形が上下の基準に届かない場合でも、透視投影なら両方向に動かせる。
        val flat = PanoramaFrame(900.0, 400.0, 60.0, 0.0, 0.0, -1.0, 90.0, skylineRatio = 0.5)
        for (zoom in listOf(0.75, 1.0, kotlin.math.sqrt(1.5), 1.5, 3.0)) {
            val extra = 80.0
            val aim = PanoramaAim(0.0, 90.0 / zoom)
            val travel = flat.travel(aim)
            assertEquals(-extra, travel.start, 1e-9)
            assertEquals(extra, travel.endInclusive, 1e-9)
            assertEquals(0.0..0.0, flat.copy(perspective = false).travel(aim))
        }
    }

    @Test
    fun pullMovesOnlyTheDisplayPastEachEdge() {
        val start = PanoramaAim(10.0, 15.0)
        for (sign in listOf(-1.0, 1.0)) {
            val (dy, pull) = EdgePull().move(sign * 5000, summit.travel(start))
            val edge = summit.swiped(start, 0.0, dy, false)
            val shift = (summit.displayTilt(edge, pull) - edge.tiltDeg) * summit.screen(edge).pxPerDeg
            assertTrue(shift * sign in (summit.heightPx * 0.14)..(summit.heightPx * 0.16))
            val (back, rest) = pull.move(-sign * 5000, summit.travel(edge))
            assertEquals(-dy, back, 1e-9)
            assertEquals(0.0, rest.distance)
        }
        assertEquals(EdgePull(), EdgePull().move(50.0, summit.travel(start.copy(fovDeg = 60.0))).second)
    }

    @Test
    fun pinchPastInitialZoomKeepsReturningTiltOnScreen() {
        val before = PanoramaAim(0.0, 59.9)
        val after = PanoramaAim(0.0, 60.1)
        val pull = EdgePull(90.0)
        fun offset(aim: PanoramaAim, remaining: EdgePull) =
            summit.displayTilt(aim, remaining) * summit.screen(aim).pxPerDeg
        assertEquals(offset(before, pull), offset(after, pull), 1e-9)
        val middle = offset(after, pull.returning(0.1, 0.0))
        assertTrue(middle > 0 && middle < offset(after, pull))
        assertEquals(0.0, offset(after, pull.returning(0.5, 0.0)))
    }

    @Test
    fun swipeFollowsFinger() {
        val before = PanoramaAim(100.0, 20.0, -5.0)
        val after = summit.swiped(before, 30.0, -40.0, turns = true)
        assertEquals(summit.screen(before).x(95.0) + 30, summit.screen(after).x(95.0), 1e-9)
        assertEquals(summit.screen(before).y(-10.0) - 40, summit.screen(after).y(-10.0), 1e-9)
    }

    @Test
    fun pinchKeepsSceneBetweenFingers() {
        val before = PanoramaAim(100.0, 30.0, -8.0)
        fun camera(aim: PanoramaAim) = PanoramaPerspective(summit.screen(aim), summit.heightPx)
        val x = camera(before).x(6.0)
        val y = camera(before).y(6.0, -12.0)
        val after = summit.pinched(before, 1.5, x, y, x - 20, y + 15, turns = true)
        assertEquals(20.0, after.fovDeg, 1e-5)
        assertEquals(x - 20, camera(after).x(106 - after.headingDeg), 1e-6)
        assertEquals(y + 15, camera(after).y(106 - after.headingDeg, -12.0), 1e-6)
        // 方位モードでは、上下だけを合わせる。
        val fixed = summit.pinched(before, 1.5, x, y, x, y, turns = false)
        assertEquals(100.0, fixed.headingDeg)
        assertEquals(y, camera(fixed).y(6.0, -12.0), 1e-6)
    }

    @Test
    fun cylindricalViewKeepsAnglesAndPinchAnchor() {
        val frame = summit.copy(perspective = false)
        val aim = PanoramaAim(350.0, 30.0, -8.0)
        val screen = frame.screen(aim)
        val camera = PanoramaPerspective(screen, frame.heightPx, false)
        assertEquals(screen, camera.source)
        assertEquals(frame.heightPx, camera.sourceHeight)
        val x = camera.x(12.0)
        val y = camera.y(12.0, -12.0)
        assertEquals(screen.x(2.0), x, 1e-9)
        assertEquals(screen.y(-12.0), y, 1e-9)
        val next = frame.pinched(aim, 1.5, x, y, x - 20, y + 15, true)
        assertEquals(x - 20, frame.screen(next).x(2.0), 1e-6)
        assertEquals(y + 15, frame.screen(next).y(-12.0), 1e-6)
        assertEquals(650.0, frame.screen(PanoramaAim(0.0, 15.0, -90.0)).y(-40.0), 1e-9)
    }

    @Test
    fun perspectiveAcrossNorth() {
        val p = PanoramaPerspective(PanoramaScreen(900.0, 350.0, 10.0, -80.0), 500.0)
        assertEquals(900.0, p.x(Heading.delta(350.0, 35.0)), 1e-9)
        assertEquals(370.0, p.y(0.0, -45.0), 1e-9)
        for (x in listOf(0.0, 450.0, 900.0)) for (y in listOf(0.0, 500.0)) {
            val angle = p.elevation(x, y)
            assertEquals(y, p.y(p.offset(x), angle), 1e-9)
            assertTrue(p.source.y(angle) in -1e-9..(p.sourceHeight + 1e-9))
        }
    }

    @Test
    fun returnsSmoothlyWhenZoomedOut() {
        var aim = PanoramaAim(100.0, 15.0, -30.0)
        var last = summit.screen(aim).horizonY
        while (aim.fovDeg < PanoramaScreen.MAX_FOV_DEG) {
            aim = summit.pinched(aim, 0.99, 200.0, 435.0, 200.0, 435.0, turns = false)
            val y = summit.screen(aim).horizonY
            assertTrue(kotlin.math.abs(y - last) < 40, "$last -> $y")
            last = y
        }
        assertTrue(aim.tiltDeg < 0)
        assertTrue(summit.screen(PanoramaAim(100.0, aim.fovDeg)).horizonY - last in 0.0..174.0)
    }

    @Test
    fun ordersCenterFirstWhenZoomedIn() {
        val peaks = listOf(
            PanoramaFocus.Peak(5.0, 0.9, false), PanoramaFocus.Peak(3.0, 0.1, false), PanoramaFocus.Peak(1.0, 0.0, false),
        )
        assertEquals(listOf(0, 1, 2), PanoramaFocus.order(peaks, 1.0))
        assertEquals(listOf(0, 1, 2), PanoramaFocus.order(peaks, 0.5))
        // 2 倍では 1.4・2.6・1.0、4 倍では −2.2・2.2・1.0 になる。
        assertEquals(listOf(1, 0, 2), PanoramaFocus.order(peaks, 2.0))
        assertEquals(listOf(1, 2, 0), PanoramaFocus.order(peaks, 4.0))
        // ほぼ同じ山では、もう出ている方を先にする。
        val close = listOf(PanoramaFocus.Peak(2.0, 0.30, false), PanoramaFocus.Peak(2.0, 0.35, true))
        assertEquals(listOf(1, 0), PanoramaFocus.order(close, 2.0))
    }
}

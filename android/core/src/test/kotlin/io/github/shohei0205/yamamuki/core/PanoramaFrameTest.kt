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
    fun keepsHeightUntilZoomedIn() {
        for (fov in listOf(60.0, 90.0)) {
            assertEquals(0.0..0.0, summit.tiltRange(fov))
            assertEquals(0.0, summit.swiped(PanoramaAim(10.0, fov), 0.0, -100.0, turns = false).tiltDeg)
        }
        val nothing = summit.copy(skylineDeg = Double.NaN, highestDeg = Double.NaN, bottomDeg = Double.NaN)
        assertEquals(0.0..0.0, nothing.tiltRange(20.0))
    }

    @Test
    fun looksDownUntilImageBottom() {
        val aim = summit.swiped(PanoramaAim(10.0, 15.0), 30.0, -5000.0, turns = false)
        val screen = summit.screen(aim)
        // 画像の下端がふだんの高さに来て、地平線は画面の上に隠れる。
        assertEquals(650.0, screen.y(-40.0), 1e-9)
        assertTrue(screen.horizonY < 0)
        // 方位モードでは向きを変えない。
        assertEquals(10.0, aim.headingDeg)
        // 見上げる側は、最も高い稜線がふだんの稜線の高さに来るまで。
        val up = summit.screen(summit.swiped(PanoramaAim(10.0, 15.0), 0.0, 5000.0, turns = false))
        assertEquals(870 * PanoramaScreen.SKYLINE_RATIO, up.y(2.0), 1e-9)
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
        val old = summit.screen(before)
        val bearing = 106.0
        val elevation = -12.0
        val after = summit.pinched(before, 1.5, old.x(bearing), old.y(elevation), old.x(bearing) - 20, old.y(elevation) + 15, turns = true)
        assertEquals(20.0, after.fovDeg, 1e-5)
        assertEquals(old.x(bearing) - 20, summit.screen(after).x(bearing), 1e-6)
        assertEquals(old.y(elevation) + 15, summit.screen(after).y(elevation), 1e-6)
        // 方位モードでは、上下だけを合わせる。
        val fixed = summit.pinched(before, 1.5, old.x(bearing), old.y(elevation), old.x(bearing), old.y(elevation), turns = false)
        assertEquals(100.0, fixed.headingDeg)
        assertEquals(old.y(elevation), summit.screen(fixed).y(elevation), 1e-6)
    }

    @Test
    fun returnsSmoothlyWhenZoomedOut() {
        var aim = PanoramaAim(100.0, 15.0, -30.0)
        var last = summit.screen(aim).horizonY
        while (aim.fovDeg < 60) {
            aim = summit.pinched(aim, 0.99, 200.0, 435.0, 200.0, 435.0, turns = false)
            val y = summit.screen(aim).horizonY
            assertTrue(kotlin.math.abs(y - last) < 40, "$last -> $y")
            last = y
        }
        assertEquals(0.0, aim.tiltDeg)
        assertEquals(summit.screen(PanoramaAim(100.0, aim.fovDeg)).horizonY, last, 1e-9)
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

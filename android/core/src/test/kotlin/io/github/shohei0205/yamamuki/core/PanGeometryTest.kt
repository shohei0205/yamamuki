// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.*

class PanGeometryTest {
    @Test fun fanUsesFarthestSummitInsideScreen() {
        val screen = PanoramaScreen(100.0, 355.0, 5.0, 40.0, 2.0)
        fun peak(km: Double, bearing: Double, angle: Double) = PanoramaPeak(
            NearbyMountain(Mountain("m", "山", 0.0, 0.0, 1000.0), km, bearing), angle, 1.0)
        val outside = listOf(peak(90.0, 6.0, 0.0), peak(80.0, 344.0, 0.0),
            peak(70.0, 355.0, 4.1), peak(60.0, 355.0, -6.1))
        assertNull(PanGeometry.farthestPeakKm(screen, 100.0, outside))
        val peaks = outside + listOf(peak(10.0, 350.0, 0.0), peak(42.75, 5.0, -6.0), peak(20.0, 355.0, 0.0))
        assertEquals(42.75, PanGeometry.farthestPeakKm(screen, 100.0, peaks))
        assertEquals(20.0, PanGeometry.farthestPeakKm(screen.copy(pxPerDeg = 10.0), 100.0, peaks.takeLast(3)))
    }

    @Test fun fanRadiusFollowsDistanceAndZoom() {
        assertEquals(15.0, PanGeometry.fanRadius(30.0, 0.5))
        assertEquals(25.0, PanGeometry.fanRadius(50.0, 0.5))
        assertEquals(70.0, PanGeometry.fanRadius(140.0, 0.5))
        assertEquals(100.0, PanGeometry.fanRadius(200.0, 0.5))
        assertEquals(2000.0, PanGeometry.fanRadius(200.0, 10.0))
    }

    @Test fun fanOnRotatedMapStartsAwayFromCenter() {
        val aim = PanoramaAim(90.0, 60.0)
        val offset = PlanOffset(40.0, 150.0)
        assertEquals(-120.0, PanGeometry.fanStartDeg(aim, 90.0))
        assertEquals(-350.0, PanGeometry.bearingTip(aim.headingDeg - 90.0, 100.0, 200.0, offset).y, 1e-8)
        assertEquals(60.0, PanGeometry.bearingTip(aim.headingDeg, 100.0, 200.0, offset).x, 1e-8)
        assertEquals(-140.0, PanGeometry.bearingTip(aim.headingDeg - 180.0, 100.0, 200.0, offset).x, 1e-8)
    }

    @Test fun fanFollowsMapWhileFading() {
        for (origin in listOf(tokyo, MapCenter(35.7, 139.8))) {
            val viewport = PanGeometry.centeredViewport(origin, 0.0, range800, 800.0)
            val moved = PanGeometry.pan(tokyo, viewport, 73.0, -42.0, 10.0, 0.0)
            val before = PanGeometry.fanOffset(tokyo, viewport, origin, 0.0, 10.0)
            val after = PanGeometry.fanOffset(tokyo, moved, origin, 0.0, 10.0)
            assertEquals(73.0, after.x - before.x, 1e-6)
            assertEquals(-42.0, after.y - before.y, 1e-6)
        }
        assertEquals(-120.0, PanGeometry.fanStartDeg(PanoramaAim(90.0, 60.0), 90.0))
    }

    @Test fun fanFadesOnTheOriginalScheduleDuringMapOperations() {
        assertEquals(1000, PanGeometry.FAN_HOLD_MS)
        assertEquals(3000, PanGeometry.FAN_HOLD_MS + PanGeometry.FAN_FADE_MS)
    }

    @Test fun fanMatchesPanoramaAcrossNorthAndAfterZoom() {
        val wide = PanoramaAim(350.0, 120.0)
        assertEquals(200.0, PanGeometry.fanStartDeg(wide))
        assertEquals(252.5, PanGeometry.fanStartDeg(wide.copy(fovDeg = 15.0)))
        assertEquals(-30.0, PanGeometry.fanStartDeg(PanoramaAim(90.0, 60.0)))
    }

    @Test fun bearingTipKeepsDirectionWithinMap() {
        val ne = PanGeometry.bearingTip(45.0, 100.0, 200.0)
        assertEquals(100.0, ne.x, 1e-8)
        assertEquals(-100.0, ne.y, 1e-8)
        assertEquals(200.0, PanGeometry.bearingTip(180.0, 100.0, 200.0).y, 1e-8)
        assertEquals(-100.0, PanGeometry.bearingTip(270.0, 100.0, 200.0).x, 1e-8)
    }

    private val tokyo = MapCenter(35.696, 139.814)
    /** 高さ 800dp の画面で 1km = 10dp になる表示範囲。 */
    private val range800 = (800.0 - DialGeometry.chartInsetFor(DialGeometry.ORIGIN_BOTTOM_DP)) / 10.0

    /** コンパスのタップで北へ回すときの、進み具合 [progress] での向き。 */
    private fun northUpHeading(heading: Double, progress: Double) = HeadingTurn(heading, 0.0).headingAt(0.0, progress)

    /** コンパスのタップで北へ回すときの、進み具合 [progress] での表示位置。 */
    private fun northUpViewport(observer: MapCenter, viewport: MapCenter, heading: Double,
        rangeKm: Double, canvasHeight: Double, progress: Double = 1.0, aroundCenter: Boolean = true) =
        PanGeometry.rotateViewport(observer, viewport, heading, northUpHeading(heading, progress), rangeKm, canvasHeight, aroundCenter)

    @Test fun returnPathIsStraightOnScreenWhileHeadingAndGpsChange() {
        for (offset in listOf(PlanOffset(12.0, -8.0), PlanOffset(-30.0, 20.0), PlanOffset(0.0, 0.0))) {
            for (targetHeading in listOf(10.0, 90.0, 180.0, 270.0)) {
                for (t in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
                    val fraction = t * t * (3 - 2 * t)
                    // 復帰中に GPS の現在地が少しずつ動いても、双眼鏡は画面上の直線に沿って戻る。
                    val observer = MapCenter(tokyo.latitude + 0.004 * t, tokyo.longitude + 0.006 * t)
                    val heading = HeadingTurn(350.0, targetHeading).headingAt(targetHeading, t)
                    val viewport = PanGeometry.returnViewport(observer, offset, heading, fraction)
                    val actual = PanGeometry.observerOffset(observer, viewport, heading)
                    assertEquals(offset.x * (1 - fraction), actual.x, 1e-7)
                    assertEquals(offset.y * (1 - fraction), actual.y, 1e-7)
                    if (t == 1.0) assertEquals(observer, viewport)
                }
            }
        }
    }

    @Test fun headingTurnCrossesNorthTheShortWay() {
        assertEquals(0.0, HeadingTurn(350.0, 10.0).headingAt(10.0, 0.5), 1e-8)
        assertEquals(340.0, HeadingTurn(10.0, 310.0).headingAt(310.0, 0.5), 1e-8)
        assertEquals(350.0, HeadingTurn(350.0, 10.0).headingAt(10.0, 0.0), 1e-8)
        assertEquals(10.0, HeadingTurn(350.0, 10.0).headingAt(10.0, 1.0), 1e-8)
    }

    @Test fun headingDragKeepsChosenPivotAcrossNorthAndRepeatedUpdates() {
        for (aroundCenter in listOf(false, true)) {
            var viewport = PanGeometry.drag(tokyo, -100.0, -100.0, 10.0, 359.0)
            var heading = 359.0
            val pivot = if (aroundCenter) PlanOffset(0.0, DialGeometry.ORIGIN_BOTTOM_DP - 800.0 / 2) else screenPoint(tokyo, viewport, heading, 10.0)
            val landmark = if (aroundCenter) PanGeometry.transformViewport(tokyo, viewport,
                pivot, PlanOffset(0.0, 0.0), 10.0, 10.0, heading, heading) else tokyo
            for (dx in listOf(-12.0, -60.0, 180.0, -360.0)) {
                val nextHeading = DialGeometry.swipedHeading(heading, dx, 360.0)
                viewport = PanGeometry.rotateViewport(tokyo, viewport, heading, nextHeading, range800, 800.0, aroundCenter)
                heading = nextHeading
                val actual = screenPoint(landmark, viewport, heading, 10.0)
                assertEquals(pivot.x, actual.x, 1e-6)
                assertEquals(pivot.y, actual.y, 1e-6)
            }
        }
    }

    @Test fun visibleBinocularsStayFixedEvenAfterPanning() {
        for (heading in listOf(45.0, 90.0, 270.0, 359.0)) {
            val viewport = PanGeometry.drag(tokyo, -100.0, -100.0, 10.0, heading)
            assertTrue(PanGeometry.isObserverVisible(tokyo, viewport, heading, range800, 360.0, 800.0))
            val before = screenPoint(tokyo, viewport, heading, 10.0)
            for (progress in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
                val next = northUpViewport(tokyo, viewport, heading, range800, 800.0, progress, aroundCenter = false)
                val after = screenPoint(tokyo, next, northUpHeading(heading, progress), 10.0)
                assertEquals(before.x, after.x, 1e-6)
                assertEquals(before.y, after.y, 1e-6)
            }
            for ((dx, dy) in listOf(300.0 to -100.0, -300.0 to -100.0, 0.0 to -750.0, 0.0 to 100.0)) {
                val outside = PanGeometry.drag(tokyo, dx, dy, 10.0, heading)
                assertFalse(PanGeometry.isObserverVisible(tokyo, outside, heading, range800, 360.0, 800.0))
            }
        }
    }

    @Test fun northUpKeepsScreenCenterAfterPanningAtDifferentSizesAndRanges() {
        val panned = PanGeometry.drag(tokyo, 100.0, -50.0, 10.0, 30.0)
        for (viewport in listOf(tokyo, panned)) for (height in listOf(480.0, 900.0)) {
            for (range in listOf(10.0, 80.0)) for (heading in listOf(0.0, 45.0, 90.0, 180.0, 359.0)) {
                val scale = (height - DialGeometry.chartInsetFor(DialGeometry.ORIGIN_BOTTOM_DP)) / range
                val pivotY = DialGeometry.ORIGIN_BOTTOM_DP - height / 2
                val center = DialGeometry.project(
                    GeoMath.distanceKm(tokyo.latitude, tokyo.longitude, viewport.latitude, viewport.longitude),
                    GeoMath.bearingDeg(tokyo.latitude, tokyo.longitude, viewport.latitude, viewport.longitude), 0.0)
                val angle = Math.toRadians(heading)
                val east = -pivotY * kotlin.math.sin(angle) / scale
                val north = -pivotY * kotlin.math.cos(angle) / scale
                val landmark = PanGeometry.drag(tokyo, -(center.x + east), center.y + north, 1.0, 0.0)
                val before = screenPoint(landmark, viewport, heading, scale)
                assertEquals(0.0, before.x, 1e-6)
                assertEquals(pivotY, before.y, 1e-6)
                for (progress in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
                    val animated = northUpViewport(tokyo, viewport, heading, range, height, progress)
                    val position = screenPoint(landmark, animated, northUpHeading(heading, progress), scale)
                    assertEquals(before.x, position.x, 1e-6)
                    assertEquals(before.y, position.y, 1e-6)
                    val normal = northUpViewport(tokyo, tokyo, heading, range, height, progress, aroundCenter = false)
                    assertEquals(tokyo, normal)
                    val binoculars = screenPoint(tokyo, normal, northUpHeading(heading, progress), scale)
                    assertEquals(0.0, binoculars.x, 1e-6)
                    assertEquals(0.0, binoculars.y, 1e-6)
                }
                val next = northUpViewport(tokyo, viewport, heading, range, height)
                val after = screenPoint(landmark, next, 0.0, scale)
                assertEquals(before.x, after.x, 1e-6)
                assertEquals(before.y, after.y, 1e-6)
                assertEquals(next, northUpViewport(tokyo, next, 0.0, range, height))
            }
        }
    }

    @Test fun headingSwipeMovesTapeTicksWithFingerAcrossNorth() {
        val width = 360.0
        for (dx in listOf(-90.0, 90.0)) {
            val next = DialGeometry.swipedHeading(0.0, dx, width)
            val northTick = DialGeometry.tapeTicks(next, DialGeometry.TAPE_SPAN_DEG).first { it.angleDeg == 0 }
            assertEquals(dx, northTick.offsetDeg / DialGeometry.TAPE_SPAN_DEG * width, 1e-8)
        }
        assertEquals(0.0, DialGeometry.swipedHeading(0.0, 2160.0, width), 1e-8)
        assertEquals(45.0, DialGeometry.swipedHeading(45.0, 10.0, 0.0))
    }

    @Test fun northUpAnimationUsesShortestTurnAndStopsExactlyAtNorth() {
        assertEquals(45.0, northUpHeading(90.0, 0.5), 1e-8)
        assertEquals(315.0, northUpHeading(270.0, 0.5), 1e-8)
        assertEquals(359.5, northUpHeading(359.0, 0.5), 1e-8)
        assertEquals(90.0, northUpHeading(90.0, 0.0))
        assertEquals(0.0, northUpHeading(359.0, 1.0))
    }

    private fun screenPoint(point: MapCenter, viewport: MapCenter, heading: Double, scale: Double): PlanOffset {
        val p = DialGeometry.project(GeoMath.distanceKm(tokyo.latitude, tokyo.longitude, point.latitude, point.longitude),
            GeoMath.bearingDeg(tokyo.latitude, tokyo.longitude, point.latitude, point.longitude), heading)
        val offset = PanGeometry.observerOffset(tokyo, viewport, heading)
        return PlanOffset((p.x + offset.x) * scale, -(p.y + offset.y) * scale)
    }

    @Test fun rotationPreservesOffCenterFingerPivotAcrossNorth() {
        val viewport = PanGeometry.drag(tokyo, 100.0, -50.0, 10.0, 30.0)
        val landmark = PanGeometry.drag(tokyo, -70.0, 120.0, 10.0, 0.0)
        for (heading in listOf(0.0, 45.0, 270.0, 359.0)) {
            val pivot = screenPoint(landmark, viewport, heading, 10.0)
            val nextHeading = Heading.normalize(heading - 70.0)
            val next = PanGeometry.transformViewport(tokyo, viewport, pivot, pivot, 10.0, 10.0, heading, nextHeading)
            val actual = screenPoint(landmark, next, nextHeading, 10.0)
            assertEquals(pivot.x, actual.x, 1e-6)
            assertEquals(pivot.y, actual.y, 1e-6)
        }
    }

    @Test fun simultaneousPinchRotationAndPanKeepLandmarkUnderFingers() {
        val landmark = PanGeometry.drag(tokyo, -80.0, 100.0, 10.0, 0.0)
        val before = screenPoint(landmark, tokyo, 20.0, 10.0)
        val after = PlanOffset(before.x + 60.0, before.y - 40.0)
        val viewport = PanGeometry.transformViewport(tokyo, tokyo, before, after, 10.0, 17.0, 20.0, 315.0)
        val actual = screenPoint(landmark, viewport, 315.0, 17.0)
        assertEquals(after.x, actual.x, 1e-6)
        assertEquals(after.y, actual.y, 1e-6)
    }

    @Test fun observerAndRingsFollowDragAtEveryHeading() {
        for (heading in listOf(0.0, 45.0, 90.0, 180.0, 270.0, 359.0)) {
            val viewport = PanGeometry.drag(tokyo, 60.0, -120.0, 10.0, heading)
            val offset = PanGeometry.observerOffset(tokyo, viewport, heading)
            assertEquals(60.0, offset.x * 10.0, 1e-7)
            assertEquals(-120.0, -offset.y * 10.0, 1e-7)
        }
    }

    @Test fun resetViewportRestoresObserverToOrigin() {
        val offset = PanGeometry.observerOffset(tokyo, tokyo, 123.0)
        assertEquals(0.0, kotlin.math.abs(offset.x))
        assertEquals(0.0, kotlin.math.abs(offset.y))
    }

    @Test fun draggingDownMovesCenterAheadAtEveryHeading() {
        for (heading in listOf(0.0, 90.0, 180.0, 270.0, 359.0)) {
            val p = PanGeometry.drag(tokyo, 0.0, 100.0, 10.0, heading)
            assertEquals(10.0, GeoMath.distanceKm(tokyo.latitude, tokyo.longitude, p.latitude, p.longitude), 1e-8)
            assertEquals(0.0, Heading.delta(heading, GeoMath.bearingDeg(tokyo.latitude, tokyo.longitude, p.latitude, p.longitude)), 1e-8)
        }
    }

    @Test fun draggingRightMovesCenterToTheLeftOfHeading() {
        val p = PanGeometry.drag(tokyo, 50.0, 0.0, 10.0, 90.0)
        assertEquals(5.0, GeoMath.distanceKm(tokyo.latitude, tokyo.longitude, p.latitude, p.longitude), 1e-8)
        assertEquals(0.0, Heading.delta(0.0, GeoMath.bearingDeg(tokyo.latitude, tokyo.longitude, p.latitude, p.longitude)), 1e-8)
    }

    @Test fun ignoresInvalidScaleAndNoMovement() {
        assertEquals(tokyo, PanGeometry.drag(tokyo, 10.0, 5.0, 0.0, 0.0))
        assertEquals(tokyo, PanGeometry.drag(tokyo, 0.0, 0.0, 10.0, 0.0))
        assertEquals(tokyo, PanGeometry.drag(tokyo, Double.NaN, 0.0, 10.0, 0.0))
    }

    @Test fun centeredViewportPutsObserverAtScreenCenter() {
        for (heading in listOf(0.0, 75.0, 200.0, 359.0)) {
            val viewport = PanGeometry.centeredViewport(tokyo, heading, range800, 800.0)
            val offset = PanGeometry.observerOffset(tokyo, viewport, heading)
            // 1km = 10dp。双眼鏡は原点(下端から ORIGIN_BOTTOM_DP)から画面の中央(400dp)まで上がる。
            assertEquals(0.0, offset.x * 10.0, 1e-6)
            assertEquals(400.0 - DialGeometry.ORIGIN_BOTTOM_DP, offset.y * 10.0, 1e-6)
            assertTrue(PanGeometry.isObserverVisible(tokyo, viewport, heading, range800, 400.0, 800.0))
        }
    }

    @Test fun originHeightFromTheAppIsUsedForCenteringAndVisibility() {
        // 双眼鏡を下端から 120dp に置くとき。1km = 10dp になる表示範囲。
        val origin = 120.0
        val range = (800.0 - DialGeometry.chartInsetFor(origin)) / 10.0
        val viewport = PanGeometry.centeredViewport(tokyo, 30.0, range, 800.0, origin)
        assertEquals(400.0 - origin, PanGeometry.observerOffset(tokyo, viewport, 30.0).y * 10.0, 1e-6)
        // 原点から 100dp 下は画面内(下端から 20dp)、150dp 下は画面の外。既定の高さ(68dp)なら 100dp 下でも外。
        assertTrue(PanGeometry.isObserverVisible(tokyo, PanGeometry.drag(tokyo, 0.0, 100.0, 10.0, 0.0), 0.0, range, 360.0, 800.0, origin))
        assertFalse(PanGeometry.isObserverVisible(tokyo, PanGeometry.drag(tokyo, 0.0, 150.0, 10.0, 0.0), 0.0, range, 360.0, 800.0, origin))
        assertFalse(PanGeometry.isObserverVisible(tokyo, PanGeometry.drag(tokyo, 0.0, 100.0, 10.0, 0.0), 0.0, range800, 360.0, 800.0))
    }

    @Test fun centeredViewportKeepsObserverWhenCanvasIsUnknown() {
        assertEquals(tokyo, PanGeometry.centeredViewport(tokyo, 30.0, range800, 0.0))
        assertEquals(tokyo, PanGeometry.centeredViewport(tokyo, 30.0, 0.0, 800.0))
    }

    @Test fun wrapsLongitudeAcrossDateLine() {
        val p = PanGeometry.drag(MapCenter(0.0, 179.99), -100.0, 0.0, 10.0, 0.0)
        assertTrue(p.longitude < -179 && p.longitude >= -180)
    }

    @Test fun compassTapFacesDeviceOnlyWhenNorthIsUp() {
        // 北が上なら端末の向きに合わせる。
        assertTrue(PanGeometry.compassTapFacesDevice(0.0))
        assertTrue(PanGeometry.compassTapFacesDevice(0.3))
        assertTrue(PanGeometry.compassTapFacesDevice(359.8))
        // 北が上でなければ北を上にする。
        assertFalse(PanGeometry.compassTapFacesDevice(45.0))
        assertFalse(PanGeometry.compassTapFacesDevice(180.0))
        assertFalse(PanGeometry.compassTapFacesDevice(359.0))
        // 境界(±0.5° ちょうど)は北が上とみなさない。
        assertTrue(PanGeometry.compassTapFacesDevice(0.49))
        assertTrue(PanGeometry.compassTapFacesDevice(359.51))
        assertFalse(PanGeometry.compassTapFacesDevice(0.5))
        assertFalse(PanGeometry.compassTapFacesDevice(359.5))
    }

    @Test fun headingTurnKeepsDirectionWhenTargetCrossesBehind() {
        // 時計回りに回し始めたら、行き先が 180° をまたいでも時計回りのまま。
        val clockwise = HeadingTurn(0.0, 179.9)
        assertEquals(89.95, clockwise.headingAt(179.9, 0.5), 1e-8)
        assertEquals(90.05, clockwise.headingAt(180.1, 0.5), 1e-8)
        assertEquals(180.1, clockwise.headingAt(180.1, 1.0), 1e-8)
        // 反時計回りも同じ。
        val counter = HeadingTurn(0.0, 180.1)
        assertEquals(270.05, counter.headingAt(180.1, 0.5), 1e-8)
        assertEquals(269.95, counter.headingAt(179.9, 0.5), 1e-8)
        assertEquals(179.9, counter.headingAt(179.9, 1.0), 1e-8)
    }

    @Test fun headingTurnFollowsMovingTargetAcrossNorth() {
        val turn = HeadingTurn(90.0, 10.0)
        assertEquals(90.0, turn.headingAt(10.0, 0.0), 1e-8)
        // 行き先が北をまたいで 350° へ動いても、近い向きで付いていく。
        assertEquals(40.0, turn.headingAt(350.0, 0.5), 1e-8)
        assertEquals(350.0, turn.headingAt(350.0, 1.0), 1e-8)
        // 読めなかった向きは無視する。
        assertEquals(350.0, turn.headingAt(Double.NaN, 1.0), 1e-8)
    }

    @Test fun headingTurnStartsInPlaceWhenFirstTargetIsUnreadable() {
        val turn = HeadingTurn(0.0, Double.NaN)
        assertEquals(0.0, turn.headingAt(Double.NaN, 0.5), 1e-8)
        // あとから読めた向きへ回す。
        assertEquals(45.0, turn.headingAt(90.0, 0.5), 1e-8)
        assertEquals(90.0, turn.headingAt(90.0, 1.0), 1e-8)
        val infinite = HeadingTurn(10.0, Double.POSITIVE_INFINITY)
        assertEquals(10.0, infinite.headingAt(Double.NaN, 1.0), 1e-8)
    }

    /** [center] からの距離と方位で置いたときの、[viewport] から見た地点 [place] の画面上の位置(1km = 10px、y は下向き)。 */
    private fun planePoint(center: MapCenter, viewport: MapCenter, place: MapCenter, heading: Double): PlanOffset {
        val a = PanGeometry.observerOffset(center, viewport, heading)
        val b = PanGeometry.observerOffset(center, place, heading)
        return PlanOffset((a.x - b.x) * 10, -(a.y - b.y) * 10)
    }

    @Test fun redrawingTheMapImageFarAwayDoesNotRotateIt() {
        for (bearing in listOf(0.0, 60.0, 90.0, 200.0, 270.0)) {
            for (heading in listOf(0.0, 37.0, 250.0)) {
                fun away(km: Double, bearing: Double, from: MapCenter = tokyo) =
                    GeoMath.destination(from.latitude, from.longitude, km, bearing).let { MapCenter(it.first, it.second) }
                val viewport = away(200.0, bearing)
                for (placeBearing in listOf(0.0, 90.0, 215.0)) {
                    val place = away(60.0, placeBearing, viewport)
                    // 山は現在地からの距離と方位で置く。
                    val mountain = planePoint(tokyo, viewport, place, heading)
                    // 作り直す前(現在地が中心)、途中で一度作った画像、作り直した後(移動先が中心)。
                    for (center in listOf(tokyo, away(90.0, 120.0), viewport)) {
                        val point = planePoint(center, viewport, place, PanGeometry.imageHeading(tokyo, viewport, center, heading))
                        // 1km = 10px なので、0.02km まで。補正しないと東西では 1km 以上ずれる。
                        assertEquals(mountain.x, point.x, 0.2)
                        assertEquals(mountain.y, point.y, 0.2)
                    }
                }
            }
        }
    }

    @Test fun imageHeadingIsUnchangedWithoutPanning() {
        assertEquals(123.0, PanGeometry.imageHeading(tokyo, tokyo, tokyo, 123.0), 1e-9)
    }

    @Test fun convergenceMatchesTheChangeOfBearing() {
        for ((a, b) in listOf(tokyo to MapCenter(35.0, 137.0), tokyo to MapCenter(43.0, 145.0), MapCenter(-30.0, 179.0) to MapCenter(-32.0, -179.0))) {
            val outward = GeoMath.bearingDeg(b.latitude, b.longitude, a.latitude, a.longitude) + 180
            val expected = Heading.delta(GeoMath.bearingDeg(a.latitude, a.longitude, b.latitude, b.longitude), Heading.normalize(outward))
            assertEquals(expected, GeoMath.convergenceDeg(a.latitude, a.longitude, b.latitude, b.longitude), 1e-8)
        }
        assertEquals(0.0, GeoMath.convergenceDeg(35.0, 139.0, 35.0, 139.0), 1e-12)
    }

    @Test fun oneFingerPanFollowsTheFingerFarFromTheObserver() {
        val start = GeoMath.destination(tokyo.latitude, tokyo.longitude, 500.0, 270.0).let { MapCenter(it.first, it.second) }
        for (heading in listOf(0.0, 75.0, 310.0)) {
            val before = PanGeometry.observerOffset(tokyo, start, heading)
            val after = PanGeometry.observerOffset(tokyo, PanGeometry.pan(tokyo, start, 80.0, -30.0, 10.0, heading), heading)
            assertEquals(8.0, after.x - before.x, 1e-6)
            assertEquals(3.0, after.y - before.y, 1e-6)
        }
        assertEquals(start, PanGeometry.pan(tokyo, start, 0.0, 0.0, 10.0, 0.0))
        assertEquals(start, PanGeometry.pan(tokyo, start, Double.NaN, 0.0, 10.0, 0.0))
        assertEquals(start, PanGeometry.pan(tokyo, start, 10.0, 0.0, 0.0, 0.0))
    }
}

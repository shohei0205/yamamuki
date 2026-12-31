// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HeadingTest {
    @Test
    fun deltaTakesShortestWay() {
        assertEquals(2.0, Heading.delta(359.0, 1.0), 1e-9)
        assertEquals(-2.0, Heading.delta(1.0, 359.0), 1e-9)
        assertEquals(-180.0, Heading.delta(0.0, 180.0), 1e-9)
    }

    @Test
    fun directionIndexes() {
        assertEquals(0, Heading.directionIndex(0.0))
        assertEquals(0, Heading.directionIndex(355.0))
        assertEquals(1, Heading.directionIndex(20.0))
        assertEquals(6, Heading.directionIndex(135.0))
        assertEquals(12, Heading.directionIndex(-90.0))
        assertEquals(15, Heading.directionIndex(340.0))
    }

    @Test
    fun azimuthWhenFlat() {
        // 水平、上端が北
        assertEquals(0.0, Heading.azimuthFromRotationMatrix(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))!!, 1e-6)
        // 水平、上端が東(端末の X 軸が南)
        assertEquals(90.0, Heading.azimuthFromRotationMatrix(floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f))!!, 1e-6)
    }

    @Test
    fun azimuthWhenUpright() {
        // 縦に立てて背面が北(Y 軸が上、Z 軸が南)
        assertEquals(0.0, Heading.azimuthFromRotationMatrix(floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f))!!, 1e-6)
        // 縦に立てて背面が西(X 軸が南、Z 軸が東)
        assertEquals(270.0, Heading.azimuthFromRotationMatrix(floatArrayOf(0f, 0f, 1f, -1f, 0f, 0f, 0f, 1f, 0f))!!, 1e-6)
    }

    @Test
    fun azimuthKeepsBackDirectionWhenRolled() {
        for (roll in listOf(-5.0, 5.0)) {
            val c = cos(Math.toRadians(roll)).toFloat()
            val s = sin(Math.toRadians(roll)).toFloat()
            // 背面を北に向けたまま、縦画面と横画面で左右に傾ける。
            val portrait = floatArrayOf(c, s, 0f, 0f, 0f, -1f, -s, c, 0f)
            val landscape = floatArrayOf(s, -c, 0f, 0f, 0f, -1f, c, s, 0f)
            assertEquals(0.0, Heading.azimuthFromRotationMatrix(portrait)!!, 1e-6)
            assertEquals(0.0, Heading.azimuthFromRotationMatrix(landscape, 90)!!, 1e-6)
        }
    }

    @Test
    fun azimuthKeepsBackDirectionWithPortraitScreenLocked() {
        // 縦画面のまま背面を東に向け、左右どちらの側面が上になる場合も確かめる。
        for (roll in -90..90) {
            val c = cos(Math.toRadians(roll.toDouble())).toFloat()
            val s = sin(Math.toRadians(roll.toDouble())).toFloat()
            val matrix = floatArrayOf(0f, 0f, -1f, -c, -s, 0f, -s, c, 0f)
            assertEquals(90.0, Heading.azimuthFromRotationMatrix(matrix, 0)!!, 1e-6)
        }
    }

    @Test
    fun sidewaysPhoneKeepsBearingWhenAimingUpAndDown() {
        // 縦画面のまま左右の側面を上にして、背面を北から上下に 45° まで傾ける。
        for (side in listOf(-1f, 1f)) {
            for (pitch in -45..45) {
                val c = cos(Math.toRadians(pitch.toDouble())).toFloat()
                val s = sin(Math.toRadians(pitch.toDouble())).toFloat()
                val matrix = floatArrayOf(0f, side, 0f, side * s, 0f, -c, -side * c, 0f, -s)
                val angle = Heading.azimuthFromRotationMatrix(matrix, 0)!!
                assertEquals(0.0, Heading.delta(0.0, angle), 1e-6)
            }
        }
    }

    /** 背面を [back] の方位へ向け、上へ [pitch]、右の辺が上がる向きへ [roll] 傾けた端末の回転行列。 */
    private fun rotation(back: Double, pitch: Double, roll: Double): FloatArray {
        val b = Math.toRadians(back)
        val p = Math.toRadians(pitch)
        val q = Math.toRadians(roll)
        val forward = listOf(sin(b) * cos(p), cos(b) * cos(p), sin(p))
        val right = listOf(cos(b), -sin(b), 0.0)
        val up = listOf(-sin(b) * sin(p), -cos(b) * sin(p), cos(p))
        return (0..2).flatMap {
            listOf(cos(q) * right[it] + sin(q) * up[it], -sin(q) * right[it] + cos(q) * up[it], -forward[it])
        }.map { it.toFloat() }.toFloatArray()
    }

    @Test
    fun azimuthDoesNotFlipWhenLookingUp() {
        // 縦に持って見上げる。45° を超えても方位が裏返らない。
        for (pitch in 0..85) {
            for ((roll, tolerance) in listOf(0.0 to 1e-4, 5.0 to 5.1)) {
                val angle = Heading.azimuthFromRotationMatrix(rotation(120.0, pitch.toDouble(), roll))!!
                assertEquals(0.0, Heading.delta(120.0, angle), tolerance, "上 ${pitch}° 左右 ${roll}°")
            }
        }
    }

    @Test
    fun azimuthBlendsFromTopToBackAcrossNorth() {
        // 上端が北から西へ 5° ずれた状態から、背面を北に向けて起こす。
        val c = cos(Math.toRadians(5.0)).toFloat()
        val s = sin(Math.toRadians(5.0)).toFloat()
        var previous = -5.0
        for (tilt in 0..90) {
            val a = cos(Math.toRadians(tilt.toDouble())).toFloat()
            val b = sin(Math.toRadians(tilt.toDouble())).toFloat()
            val matrix = floatArrayOf(c, -s, 0f, a * s, a * c, -b, b * s, b * c, a)
            val angle = Heading.delta(0.0, Heading.azimuthFromRotationMatrix(matrix)!!)
            assertTrue(abs(angle - previous) < 0.2, "傾き ${tilt}° で $previous から $angle に変化")
            if (tilt == 0) assertEquals(-5.0, angle, 1e-6)
            if (tilt == 45) assertTrue(angle in -4.0..-3.0)
            previous = angle
        }
        assertEquals(0.0, previous, 1e-6)
    }

    @Test
    fun azimuthFaceDownAndDegenerate() {
        // 画面を真下に向け、上端は北。立てた端末を南へ見上げていった先の姿勢なので、上端の逆の南になる。
        assertEquals(180.0, Heading.azimuthFromRotationMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, -1f))!!, 1e-6)
        // 上下を逆さに持って 45° 見下ろすと、上端と背面の水平成分が打ち消し合うので方位なし
        val a = cos(Math.toRadians(45.0)).toFloat()
        assertNull(Heading.azimuthFromRotationMatrix(floatArrayOf(1f, 0f, 0f, 0f, a, a, 0f, -a, a)))
    }

    @Test
    fun azimuthFollowsScreenRotation() {
        // 北を向いて端末を立てたまま、反時計回り(90)・時計回り(270)に倒して横画面にする。どちらも北のまま。
        assertEquals(0.0, Heading.azimuthFromRotationMatrix(floatArrayOf(0f, -1f, 0f, 0f, 0f, -1f, 1f, 0f, 0f), 90)!!, 1e-6)
        assertEquals(0.0, Heading.azimuthFromRotationMatrix(floatArrayOf(0f, 1f, 0f, 0f, 0f, -1f, -1f, 0f, 0f), 270)!!, 1e-6)
        // 水平に置き、画面の上を東へ向ける。
        assertEquals(90.0, Heading.azimuthFromRotationMatrix(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), 90)!!, 1e-6)
        assertEquals(270.0, Heading.azimuthFromRotationMatrix(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), 270)!!, 1e-6)
        assertEquals(180.0, Heading.azimuthFromRotationMatrix(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), 180)!!, 1e-6)
    }

    @Test
    fun filterFollowsAcrossNorth() {
        val filter = HeadingFilter(alpha = 0.5)
        assertEquals(350.0, filter.update(350.0), 1e-9)
        assertEquals(355.0, filter.update(0.0), 1e-9)
        assertEquals(357.5, filter.update(0.0), 1e-9)
    }

    @Test
    fun filterAlphaKeepsResponseTimeForSlowerSensor() {
        assertEquals(0.15, HeadingFilter.alphaForPeriod(20.0), 1e-9)
        // 60 ミリ秒ごとに 1 回動かした結果は、20 ミリ秒ごとに 3 回動かした結果と同じになる。
        val fast = HeadingFilter(alpha = HeadingFilter.alphaForPeriod(20.0))
        val slow = HeadingFilter(alpha = HeadingFilter.alphaForPeriod(60.0))
        fast.update(0.0)
        slow.update(0.0)
        fast.update(90.0)
        fast.update(90.0)
        assertEquals(fast.update(90.0), slow.update(90.0), 1e-9)
    }
}

class DialGeometryTest {
    @Test
    fun projectRelativeToHeading() {
        val ahead = DialGeometry.project(10.0, bearingDeg = 90.0, headingDeg = 90.0)
        assertEquals(0.0, ahead.x, 1e-9)
        assertEquals(10.0, ahead.y, 1e-9)

        val right = DialGeometry.project(5.0, bearingDeg = 10.0, headingDeg = 280.0)
        assertEquals(5.0, right.x, 1e-9)
        assertEquals(0.0, right.y, 1e-9)

        val behind = DialGeometry.project(3.0, bearingDeg = 180.0, headingDeg = 0.0)
        assertEquals(-3.0, behind.y, 1e-9)
    }

    @Test
    fun rotatingNorthUpPointsMatchesProjection() {
        for (heading in listOf(0.0, 45.0, 180.0, 359.9)) {
            val forward = DialGeometry.project(1.0, heading, 0.0)
            val point = DialGeometry.project(320.0, 7.0, 0.0)
            val rotated = point.rotatedTo(forward)
            val expected = DialGeometry.project(320.0, 7.0, heading)
            assertEquals(expected.x, rotated.x, 1e-9)
            assertEquals(expected.y, rotated.y, 1e-9)
        }
    }

    @Test
    fun zoomIsClamped() {
        assertEquals(7.5, DialGeometry.zoomedRange(15.0, 2f), 1e-9)
        assertEquals(DialGeometry.MIN_RANGE_KM, DialGeometry.zoomedRange(3.0, 10f), 1e-9)
        assertEquals(160.0, DialGeometry.zoomedRange(80.0, 0.5f), 1e-9)
        assertEquals(320.0, DialGeometry.zoomedRange(160.0, 0.5f), 1e-9)
        assertEquals(640.0, DialGeometry.zoomedRange(320.0, 0.5f), 1e-9)
        assertEquals(640.0, DialGeometry.zoomedRange(80.0, 0.1f), 1e-9)
        assertEquals(15.0, DialGeometry.zoomedRange(15.0, 0f), 1e-9)
    }

    @Test
    fun fetchRadiusCoversScreenCorners() {
        assertEquals(20.0, DialGeometry.fetchRadiusKm(DialGeometry.MIN_RANGE_KM), 1e-9)
        assertEquals(50.0, DialGeometry.fetchRadiusKm(DialGeometry.DEFAULT_RANGE_KM), 1e-9)
        assertEquals(120.0, DialGeometry.fetchRadiusKm(80.0), 1e-9)
        assertEquals(180.0, DialGeometry.fetchRadiusKm(120.0), 1e-9)
        assertEquals(240.0, DialGeometry.fetchRadiusKm(160.0), 1e-9)
        assertEquals(340.0, DialGeometry.fetchRadiusKm(240.0), 1e-9)
        assertEquals(450.0, DialGeometry.fetchRadiusKm(320.0), 1e-9)
        assertEquals(680.0, DialGeometry.fetchRadiusKm(480.0), 1e-9)
        assertEquals(900.0, DialGeometry.fetchRadiusKm(DialGeometry.MAX_RANGE_KM), 1e-9)
    }

    @Test
    fun panRefetchRespectsLoadedArea() {
        assertEquals(1.0, DialGeometry.panRefetchKm(40.0, 120.0))
        assertEquals(2.0, DialGeometry.panRefetchKm(320.0, 450.0))
        val radius = DialGeometry.fetchRadiusKm(320.0) + DialGeometry.panMarginKm(320.0)
        assertEquals(32.0, DialGeometry.panRefetchKm(320.0, radius))
        assertEquals(48.0, DialGeometry.panLayoutStepDp(320.0))
        assertEquals(96.0, DialGeometry.panLayoutStepDp(640.0))
        assertEquals(128.0, DialGeometry.panRefetchKm(640.0, 1028.0))
        assertEquals(1.0, DialGeometry.panRefetchKm(320.0, 240.0))
    }

    @Test
    fun ringSteps() {
        assertEquals(5.0, DialGeometry.ringStepKm(15.0), 1e-9)
        assertEquals(1.0, DialGeometry.ringStepKm(3.0), 1e-9)
        assertEquals(20.0, DialGeometry.ringStepKm(80.0), 1e-9)
        assertEquals(50.0, DialGeometry.ringStepKm(160.0), 1e-9)
        assertEquals(100.0, DialGeometry.ringStepKm(320.0), 1e-9)
        assertEquals(200.0, DialGeometry.ringStepKm(DialGeometry.MAX_RANGE_KM), 1e-9)
        assertEquals(0.5, DialGeometry.ringStepKm(0.5), 1e-9)
        assertEquals("500m", DialGeometry.ringLabel(0.5))
        assertEquals("10km", DialGeometry.ringLabel(10.0))
    }

    @Test
    fun tapeStepIsFineUpTo30Degrees() {
        assertEquals(1, DialGeometry.tapeStepDeg(15.0))
        assertEquals(5, DialGeometry.tapeStepDeg(31.0))
        assertEquals(5, DialGeometry.tapeStepDeg(60.0))
        // 画素数から割り戻した幅は、30° をわずかに超えることがある。
        assertTrue(1344.0 / (1344.0 / 30.0) > 30.0)
        for (widthPx in 300..3000) {
            assertEquals(1, DialGeometry.tapeStepDeg(widthPx / (widthPx / 30.0)))
        }
    }

    @Test
    fun tapeTicksWrapAroundNorth() {
        val ticks = DialGeometry.tapeTicks(headingDeg = 3.0, spanDeg = 20.0)
        assertEquals(listOf(355, 0, 5, 10), ticks.map { it.angleDeg })
        assertEquals(listOf(-8.0, -3.0, 2.0, 7.0), ticks.map { it.offsetDeg })
        assertEquals("N", DialGeometry.cardinalLabel(0))
        assertEquals("SW", DialGeometry.cardinalLabel(225))
        assertNull(DialGeometry.cardinalLabel(10))
    }
}

class PeakLayoutTest {
    @Test
    fun iconsCoverSeparateAreasAndKeepTheirPlaces() {
        fun select(dx: Double, limit: Int, previous: Set<String>): Set<String> {
            val grid = PeakIconSpacing.forRange(320.0, 600.0, 800.0)!!
            grid.reserve(20.0 + dx, 50.0)
            for ((i, x) in listOf(21, 50, 80, 220, 250, 480).withIndex()) {
                grid.offer(i.toString(), x + dx, 50.0)
            }
            return grid.select(limit, previous)
        }
        val first = select(0.0, 2, emptySet())
        assertEquals(setOf("3", "5"), first)
        assertEquals(first, select(12.0, 2, first))
        assertEquals(setOf("4", "5"), select(0.0, 2, setOf("4")))
        assertEquals(setOf("1", "2", "3", "4", "5"), select(0.0, 5, first))
        assertEquals(4, select(0.0, 4, first).size)
    }

    @Test
    fun iconLimitDecreasesAsRangeGrows() {
        assertEquals(Int.MAX_VALUE, PeakIconSpacing.iconLimit(40.0))
        assertEquals(225, PeakIconSpacing.iconLimit(60.0))
        assertEquals(150, PeakIconSpacing.iconLimit(80.0))
        assertEquals(115, PeakIconSpacing.iconLimit(120.0))
        assertEquals(80, PeakIconSpacing.iconLimit(160.0))
        assertEquals(60, PeakIconSpacing.iconLimit(240.0))
        assertEquals(40, PeakIconSpacing.iconLimit(320.0))
        assertEquals(40, PeakIconSpacing.iconLimit(640.0))
    }

    @Test
    fun panReusesLayoutAtTheBoundaryAndRefreshesAfterRelease() {
        val pan = PeakPan()
        val origin = PlanOffset(800.0, 1200.0)
        val moved = PlanOffset(800.0, 1128.0)
        // LAVIE では 48 dp が 72 px。指を止めている間は同じ移動量を返す。
        assertNull(pan.shift(origin, 0.0, 72.0, false))
        assertEquals(PlanOffset(0.0, -72.0), pan.shift(moved, 0.01, 72.0, true))
        assertEquals(PlanOffset(0.0, -72.0), pan.shift(moved, 0.06, 72.0, true))
        assertNull(pan.shift(moved, 0.10, 72.0, true))
        assertNull(pan.shift(PlanOffset(852.0, 1180.0), 0.12, 72.0, true))
    }

    @Test
    fun panUsesTotalShiftUntilStopOrLayoutChange() {
        val pan = PeakPan()
        fun step(x: Double, t: Double, reuse: Boolean = true) = pan.shift(PlanOffset(x, 5.0), t, 48.0, reuse)
        assertNull(step(100.0, 0.0, false))
        assertEquals(PlanOffset(10.0, 0.0), step(110.0, 0.02))
        assertEquals(PlanOffset(40.0, 0.0), step(140.0, 0.04))
        assertNull(step(150.0, 0.06))
        assertEquals(PlanOffset(-5.0, 0.0), step(145.0, 0.08))
        assertTrue(pan.moving)
        assertNull(step(145.0, 0.17))
        assertEquals(PlanOffset(0.0, 0.0), step(145.0, 0.175))
        assertFalse(pan.moving)
        assertNull(step(148.0, 0.18, false))
    }

    @Test
    fun panPreparesTheNextLabelsAndFadesOnlyNearButtons() {
        val view = Box(0f, 100f, 400f, 640f)
        val prepared = PeakLayout.panBounds(view, 96f)
        assertFalse(PeakLayout.iconIntersects(view, 510f, 400f, 15f, 25f))
        assertTrue(PeakLayout.iconIntersects(prepared, 510f, 400f, 15f, 25f))
        assertTrue(PeakLayout.iconIntersects(view, 510f - 96f, 400f, 15f, 25f))
        assertEquals(1.0, PeakLayout.bottomAlpha(122.0, 200.0, 72.0, -20.0, 40.0))
        assertEquals(0.5, PeakLayout.bottomAlpha(67.0, 200.0, 72.0, 12.0, 90.0))
        assertEquals(0.0, PeakLayout.bottomAlpha(67.0, 200.0, 72.0, -1.0, 90.0))
        assertEquals(0.0, PeakLayout.bottomAlpha(162.0, 200.0, 72.0, -50.0, 0.0))
    }

    @Test
    fun labelsStayOpaqueThroughTheLastPixelAndHiddenLabelsCannotBeTapped() {
        val view = Box(0f, 100f, 400f, 640f)
        assertEquals(Box(-40f, 60f, 440f, 640f), PeakLayout.labelBounds(view, 40f, 40f))
        for (box in listOf(Box(-79f, 101f, 1f, 140f), Box(399f, 101f, 479f, 140f), Box(100f, 61f, 180f, 101f))) {
            val alpha = PeakLayout.bottomAlpha(box.left.toDouble(), 400.0 - box.right, 72.0, 100.0, 150.0)
            assertEquals(1.0, alpha)
            assertTrue(PeakLayout.labelTarget(view, box, alpha.toFloat()))
        }
        assertFalse(PeakLayout.labelTarget(view, Box(0f, 60f, 80f, 100f), 1f))
        val bottom = Box(120f, 570f, 200f, 610f)
        assertFalse(PeakLayout.labelTarget(view, bottom, 0f))
        assertTrue(PeakLayout.labelTarget(view, bottom, 0.5f))
    }

    @Test
    fun partlyVisibleIconsRemainAtAllFourEdges() {
        val view = Box(0f, 100f, 400f, 640f)
        fun visible(x: Float, y: Float) = PeakLayout.iconIntersects(view, x, y, 15f, 25f)
        assertTrue(visible(200f, 101f))
        assertTrue(visible(-14f, 300f))
        assertTrue(visible(414f, 300f))
        assertTrue(visible(200f, 664f))
        assertFalse(visible(200f, 100f))
        assertFalse(visible(-15f, 300f))
        assertFalse(visible(415f, 300f))
        assertFalse(visible(200f, 665f))
        val grid = PeakIconSpacing.forRange(40.1, 400.0, 640.0)!!
        assertTrue(grid.place(-14.0, 664.0))
        assertTrue(grid.place(414.0, 664.0))
        assertFalse(grid.place(413.0, 664.0))
    }

    @Test
    fun iconSpacingKeepsPriorityAcrossCellEdges() {
        assertNull(PeakIconSpacing.forRange(40.0, 400.0, 640.0))
        val spacing = PeakIconSpacing.forRange(320.0, 400.0, 640.0)!!
        assertTrue(spacing.place(21.0, 15.0))
        assertFalse(spacing.place(23.0, 17.0))
        assertFalse(spacing.place(0.0, 0.0))
        assertTrue(spacing.place(43.0, 15.0))
        assertTrue(spacing.place(21.0, 31.0))
        assertTrue(spacing.place(400.0, 640.0))
        assertFalse(spacing.place(399.0, 639.0))
    }

    private fun m(name: String, ele: Double?, km: Double) =
        NearbyMountain(Mountain(name, name, 0.0, 0.0, ele), km, 0.0)

    @Test
    fun elevationAngleAccountsForEarthCurve() {
        // 1km 先の 1000m 上は、ほぼ 45° に見える。
        assertEquals(45.0, GeoMath.elevationAngleDeg(0.0, 1000.0, 1.0), 0.01)
        // 100km 先では、地球の丸みで約 683m 沈む(屈折で少し浮き上がった後の値)。
        assertEquals(0.0, GeoMath.elevationAngleDeg(0.0, 682.8, 100.0), 0.001)
        assertTrue(GeoMath.elevationAngleDeg(0.0, 600.0, 100.0) < 0.0)
        // 自分より低い山は負の角度になる。
        assertTrue(GeoMath.elevationAngleDeg(1500.0, 1400.0, 1.0) < 0.0)
    }

    @Test
    fun priorityPrefersHigherLookingPeaks() {
        // 近くの低い山は、遠くの高い山より見かけが高いので先。標高不明は最後。
        val mountains = listOf(m("富士", 3776.0, 80.0), m("不明", null, 0.5), m("裏山", 300.0, 2.0), m("遠い丘", 300.0, 30.0))
        assertEquals(listOf("裏山", "富士", "遠い丘", "不明"), PeakLayout.priorityOrder(mountains, 0.0).map { it.mountain.name })
    }

    @Test
    fun priorityUsesObserverAltitude() {
        val near = m("近い", 1400.0, 1.0)
        val far = m("遠い", 2000.0, 20.0)
        assertEquals(listOf("近い", "遠い"), PeakLayout.priorityOrder(listOf(far, near), null).map { it.mountain.name })
        // 自分が 1500m にいると、1400m の山は見下ろすので後ろに回る。
        assertEquals(listOf("遠い", "近い"), PeakLayout.priorityOrder(listOf(near, far), 1500.0).map { it.mountain.name })
    }

    @Test
    fun keptPeaksGetBonus() {
        val a = m("A", 1000.0, 10.0)
        val b = m("B", 1010.0, 10.0)
        assertEquals(listOf("B", "A"), PeakLayout.priorityOrder(listOf(a, b), 0.0).map { it.mountain.name })
        // 前回選んだ A は、わずかな差なら B より先に残る。
        val kept = setOf(a.mountain.id)
        assertEquals(listOf("A", "B"), PeakLayout.priorityOrder(listOf(a, b), 0.0, kept).map { it.mountain.name })
    }

    @Test
    fun candidatesAreLimitedByReachAndCount() {
        val near = m("近い", 1000.0, 2.0)
        val far = m("遠い", 3000.0, 30.0)
        val nearLow = m("低い", 100.0, 3.0)
        val all = listOf(far, nearLow, near)
        assertEquals(listOf("近い", "低い"), PeakLayout.candidates(all, 0.0, emptySet(), reachKm = 10.0, limit = 5).map { it.mountain.name })
        assertEquals(listOf("近い"), PeakLayout.candidates(all, 0.0, emptySet(), reachKm = 50.0, limit = 1).map { it.mountain.name })
    }

    @Test
    fun candidatesAroundScreenCenter() {
        // 現在地のそばの高い山は、画面の周りの円(現在地から北東 60km の点を中心に 5km)の外なので選ばない。
        val nearHigh = NearbyMountain(Mountain("osm:1", "手前", 0.0, 0.0, 2000.0), 5.0, 180.0)
        val target = NearbyMountain(Mountain("osm:2", "筑波山", 0.0, 0.0, 877.0), 60.0, 45.0)
        val next = NearbyMountain(Mountain("osm:3", "宝篋山", 0.0, 0.0, 461.0), 62.0, 47.0)
        val far = NearbyMountain(Mountain("osm:4", "外", 0.0, 0.0, 900.0), 60.0, 60.0)
        val all = listOf(nearHigh, target, next, far)
        assertEquals(listOf("手前"), PeakLayout.candidates(all, 0.0, emptySet(), reachKm = 70.0, limit = 1).map { it.mountain.name })
        assertEquals(listOf("筑波山", "宝篋山"),
            PeakLayout.candidates(all, 0.0, emptySet(), reachKm = 5.0, limit = 2, centerKm = 60.0, centerBearingDeg = 45.0)
                .map { it.mountain.name })
    }

    @Test
    fun candidatesKeepDrawnPeaks() {
        val high = m("高い", 3000.0, 10.0)
        val mid = m("中", 2000.0, 10.0)
        val low = m("低い", 1000.0, 10.0)
        val out = m("外", 500.0, 40.0)
        val all = listOf(high, mid, low, out)
        // 前回描いた「低い」は上限によらず残し、残りの枠を優先順に埋める。円の外の山は描いていても残さない。
        val drawn = setOf(low.mountain.id, out.mountain.id)
        assertEquals(listOf("高い", "低い"),
            PeakLayout.candidates(all, 0.0, emptySet(), reachKm = 20.0, limit = 2, drawnIds = drawn).map { it.mountain.name })
    }

    @Test
    fun forwardBonusFadesToTheEdgeOfTheFan() {
        assertEquals(1.0, PeakLayout.forwardBonus(0.0, 0.0), 1e-9)
        assertEquals(0.5, PeakLayout.forwardBonus(15.0, 0.0), 1e-9)
        assertEquals(2.0 / 3, PeakLayout.forwardBonus(350.0, 0.0), 1e-9)
        assertEquals(0.0, PeakLayout.forwardBonus(45.0, 0.0), 1e-9)
    }

    @Test
    fun headingUpPrefersPeaksAhead() {
        // 横の山のほうが少し高く見えても、ヘディングアップでは正面の山を先にする。
        val ahead = NearbyMountain(Mountain("osm:1", "正面", 0.0, 0.0, 1000.0), 10.0, 0.0)
        val side = NearbyMountain(Mountain("osm:2", "横", 0.0, 0.0, 1100.0), 10.0, 90.0)
        assertEquals(listOf("横", "正面"), PeakLayout.priorityOrder(listOf(ahead, side), 0.0).map { it.mountain.name })
        assertEquals(listOf("正面", "横"),
            PeakLayout.priorityOrder(listOf(ahead, side), 0.0, headingDeg = 0.0).map { it.mountain.name })
        assertEquals(listOf("正面"),
            PeakLayout.candidates(listOf(ahead, side), 0.0, emptySet(), reachKm = 20.0, limit = 1, headingDeg = 0.0)
                .map { it.mountain.name })
    }

    @Test
    fun heightBonusGrowsWithRange() {
        assertEquals(0.0, PeakLayout.heightBonus(2000.0, 20.0), 1e-9)
        assertEquals(2.0, PeakLayout.heightBonus(2000.0, 40.0), 1e-9)
        assertEquals(4.0, PeakLayout.heightBonus(2000.0, 60.0), 1e-9)
        assertEquals(4.0, PeakLayout.heightBonus(2000.0, 80.0), 1e-9)
        assertEquals(0.0, PeakLayout.heightBonus(null, 80.0), 1e-9)
    }

    @Test
    fun wideRangePrefersHighPeaksFarAway() {
        // 近くの低い山のほうが高く見えても、表示範囲が広いときは遠くの高い山を先にする。
        val near = NearbyMountain(Mountain("osm:1", "近くの低い山", 0.0, 0.0, 400.0), 5.0, 0.0)
        val far = NearbyMountain(Mountain("osm:2", "遠くの高い山", 0.0, 0.0, 2500.0), 70.0, 0.0)
        assertEquals(listOf("近くの低い山", "遠くの高い山"),
            PeakLayout.priorityOrder(listOf(near, far), 0.0, rangeKm = 15.0).map { it.mountain.name })
        assertEquals(listOf("遠くの高い山", "近くの低い山"),
            PeakLayout.priorityOrder(listOf(near, far), 0.0, rangeKm = 80.0).map { it.mountain.name })
    }

    @Test
    fun searchRadiusDuringZoom() {
        assertEquals(115.0, PeakLayout.searchRadius(100.0, 5.0, 0.0, 0.0))
        assertEquals(null, PeakLayout.searchRadius(110.0, 5.0, 115.0, 5.0))
        assertEquals(null, PeakLayout.searchRadius(90.0, 5.0, 115.0, 1.0))
        assertEquals(126.5, PeakLayout.searchRadius(110.0, 5.0, 115.0, 6.0))
        assertEquals(25.0, PeakLayout.searchRadius(20.0, 5.0, 115.0, 0.0))
    }

    @Test
    fun planeDistance() {
        assertEquals(5.0, PeakLayout.planeDistanceKm(3.0, 0.0, 4.0, 90.0), 1e-9)
        assertEquals(2.0, PeakLayout.planeDistanceKm(1.0, 350.0, 1.0, 170.0), 1e-9)
        assertEquals(0.0, PeakLayout.planeDistanceKm(7.0, 30.0, 7.0, 30.0), 1e-9)
    }

    @Test
    fun neighbors() {
        fun at(name: String, lat: Double) = NearbyMountain(Mountain(name, name, lat, 137.0, 1000.0), 5.0, 0.0)
        assertTrue(PeakLayout.areNeighbors(at("奥穂高岳", 36.2894), at("ジャンダルム", 36.2862)))
        assertFalse(PeakLayout.areNeighbors(at("奥穂高岳", 36.2894), at("遠い山", 36.40)))
    }

    /** 名前の 1 文字目が同じ山を同じ山塊とし、名前の数字を標高とみなす。箱は x の位置に幅 10。 */
    private fun place(
        visible: List<String>,
        xs: Map<String, Float>,
        limit: Int = 10,
        drawn: Set<String> = emptySet(),
        margin: Float = 0f,
        tags: Map<String, Int> = emptyMap(),
    ): List<Pair<String, List<String>>> =
        PeakLayout.placeVisible(
            visible, limit,
            box = { Box(xs.getValue(it), 0f, xs.getValue(it) + 10f, 10f) },
            drawnBefore = { it in drawn },
            neighbors = { a, b -> a[0] == b[0] },
            elevationM = { it.drop(1).toDoubleOrNull() },
            margin = margin,
            tagCount = { tags[it] ?: 0 },
        ).map { it.peak to it.members }

    @Test
    fun groupListKeepsOrderAndRefreshesDistancesInOnePass() {
        val all = (0 until 17000).map { i ->
            NearbyMountain(Mountain("$i", "$i", 36.0, 137.0, 1000.0), 10.0, 0.0)
        }
        val tapped = all.takeLast(500).reversed()
        val group = PeakGroupList(tapped)
        assertTrue(group.peaks === tapped)
        var reads = 0
        val latest = object : AbstractList<NearbyMountain>() {
            override val size = all.size
            override fun get(index: Int): NearbyMountain {
                reads++
                return all[index]
            }
        }
        assertEquals(tapped, group.updated(latest)?.peaks)
        assertEquals(all.size, reads)
        val moved = tapped.last().copy(distanceKm = 5.0)
        val partial = group.updated(listOf(moved, tapped.first()))
        assertEquals(listOf(tapped.first(), moved), partial?.peaks)
        assertEquals(tapped, partial?.updated(all)?.peaks)
        assertTrue(group.updated(emptyList()) == null)
    }

    @Test
    fun wideGroupsKeepMembersAcrossViewportEdgesAndReturnTrips() {
        // 3 km 以上離れた山でも、山名が重なれば画面外の山も含めてまとめる。
        val peaks = (0..3).map { i ->
            NearbyMountain(Mountain("$i", "$i", 36.0, 137.0 + i * 0.1, 3000.0 - i), 10.0, 0.0)
        }
        fun layout(input: List<NearbyMountain>) = PeakLayout.WideGroups(input, 0f) {
            val x = it.mountain.id.toInt() * 6f
            Box(x, 0f, x + 10f, 10f)
        }
        val groups = layout(peaks)
        fun screen(start: Int) = groups.visibleIds { it.toInt() in start..start + 2 }
        assertEquals(listOf("0", "2"), screen(0))
        assertEquals(listOf("2"), screen(1))
        assertEquals(listOf("0", "2"), screen(0))
        assertEquals(listOf(peaks[1]), groups.members["0"])
        assertEquals(listOf(peaks[3]), groups.members["2"])
        assertEquals(mapOf("1" to "0", "3" to "2"), groups.owners)
        assertEquals(groups.members, layout(peaks.reversed()).members)
    }

    @Test
    fun displacedNeighborDoesNotHideTheNextPeak() {
        // 0 が 1 を隠す。1 に譲っていた 2 は 0 と重ならず、低い 3 より先に置ける。
        val peaks = listOf(0.0, 4.0, 6.0, 8.0).mapIndexed { i, km ->
            NearbyMountain(Mountain("$i", "山$i", 36.0, 137.0 + km / 90, 3000.0 - i), km, 90.0)
        }
        val labels = PeakLayout.MapLabels(peaks) { Box(-25f, -5f, 25f, 5f) }
        val shape = PeakLayout.LabelShape(3f, 4f)
        val reused = PeakLayout.WideGroups(labels, 0f, 10.0, shape)
        val direct = PeakLayout.WideGroups(peaks, 0f, 10.0, true, shape) {
            val x = it.distanceKm.toFloat() * 10
            Box(x - 25, -5f, x + 25, 5f)
        }
        for (groups in listOf(reused, direct)) {
            assertEquals(setOf("0", "2"), groups.representatives.keys)
            assertEquals(mapOf("1" to "0", "3" to "2"), groups.owners)
        }
    }

    @Test
    fun mapLabelsReuseMeasurementsWithoutChangingGroups() {
        val peaks = (0 until 250).map { i ->
            val m = Mountain("$i", "山$i", 36.0 + i / 20 * 0.01, 137.0 + i % 20 * 0.01,
                3000.0 - i % 8, tags = if (i % 7 == 0) listOf("百名山") else emptyList())
            m.seenFrom(36.05, 137.1)
        }.reversed()
        var calls = 0
        val labels = PeakLayout.MapLabels(peaks) {
            calls++
            Box(-26f, -20f, 26f, 22f)
        }
        val shape = PeakLayout.LabelShape(10f, 15f)
        for (scale in listOf(320.0, 32.0, 1.0, 64.0)) {
            val reused = PeakLayout.WideGroups(labels, 4f, scale, shape)
            val direct = PeakLayout.WideGroups(peaks, 4f, scale, true, shape) {
                val o = DialGeometry.project(it.distanceKm, it.bearingDeg, 0.0)
                val x = (o.x * scale).toFloat()
                val y = (-o.y * scale).toFloat()
                Box(x - 26, y - 20, x + 26, y + 22)
            }
            assertEquals(direct.ordered, reused.ordered)
            assertEquals(direct.members, reused.members)
            assertEquals(direct.owners, reused.owners)
            assertEquals(peaks.size, reused.representatives.size + reused.owners.size)
        }
        assertEquals(peaks.size, calls)
    }

    @Test
    fun rotatePreparedPeaksUntilTheCornersLeaveTheMargin() {
        val pan = PeakPan()
        val view = Box(0f, 0f, 100f, 100f)
        val start = PlanOffset(50.0, 50.0)
        val moved = PlanOffset(52.0, 51.0)
        assertNull(pan.shift(start, 0.0, 60.0, false, 359.0, view))
        val shift = requireNotNull(pan.shift(moved, 0.01, 60.0, true, 29.0, view))
        val delta = pan.displacement(shift, 70.0, 50.0)
        assertEquals(52.0 + 10 * kotlin.math.sqrt(3.0), 70.0 + delta.x, 1e-6)
        assertEquals(41.0, 50.0 + delta.y, 1e-6)
        assertNull(pan.shift(moved, 0.02, 60.0, true, 89.0, view))
        assertTrue(pan.shift(moved, 0.03, 60.0, true, 91.0, view) != null)
        assertNull(pan.shift(moved, 0.12, 60.0, true, 91.0, view))
    }

    @Test
    fun prepareManualMapOnlyAtWideRanges() {
        assertFalse(DialGeometry.prepareManualMap(319.9))
        assertTrue(DialGeometry.prepareManualMap(320.0))
        assertTrue(DialGeometry.prepareManualMap(640.0))
    }

    @Test
    fun denseMapDrawingKeepsAllRepresentativesAndCounts() {
        val peaks = (0 until 400).map { i ->
            Mountain("$i", "山$i", 36.0 + i / 20 * 0.01, 137.0 + i % 20 * 0.01, 3000.0 - i)
                .seenFrom(36.05, 137.1)
        }
        val labels = PeakLayout.MapLabels(peaks) { Box(-26f, -20f, 26f, 22f) }
        val shape = PeakLayout.LabelShape(10f, 15f)
        val full = PeakLayout.WideGroups(labels, 4f, 3.0, shape)
        val dense = PeakLayout.WideGroups(labels, 4f, 3.0, shape, iconScale = 1.5)
        assertEquals(full.ordered, full.drawing)
        assertTrue(dense.drawing.size < peaks.size)
        assertTrue(dense.drawing.containsAll(full.representatives.values))
        assertEquals(full.members, dense.members)
        assertEquals(full.owners, dense.owners)
        assertEquals(dense.drawing.map { DialGeometry.project(it.distanceKm, it.bearingDeg, 0.0) }, dense.drawingNorth)
    }

    @Test
    fun headingLayoutKeepsMembersAndOnlyProjectsDrawnPeaks() {
        fun peak(id: String, height: Double, bearing: Double, distance: Double = 100.0) =
            NearbyMountain(Mountain(id, id, 36.0, 137.0, height), distance, bearing)
        val high = peak("high", 3000.0, 0.0)
        val low = peak("low", 1500.0, 0.0)
        val south = peak("south", 2000.0, 180.0)
        val icon = peak("icon", 500.0, 0.0, 40.0)
        val peaks = listOf(low, high, south, icon)
        val north = peaks.map { DialGeometry.project(it.distanceKm, it.bearingDeg, 0.0) }
        fun layout(heading: Double, previous: PeakLayout.HeadingLayout? = null) = PeakLayout.HeadingLayout(
            peaks, north, heading, 200.0, 600.0, 900.0, 800.0, 0.0, 1, previous, 4f,
            icon = { Box(-15f, -25f, 15f, 0f) }, label = { Box(-25f, -25f, 25f, 20f) })
        val first = layout(359.0)
        assertEquals(setOf("high"), first.representatives.keys)
        assertEquals(listOf(low), first.members["high"])
        assertEquals("high", first.owners["low"])
        assertEquals(setOf("icon"), first.icons)
        assertEquals(setOf(high, icon), first.ordered.toSet())
        assertEquals(listOf(south), layout(180.0, first).ordered)
    }

    @Test
    fun rapidZoomOutDoesNotDrawAllPreviousLabels() {
        val peaks = (0 until 1600).map { i ->
            NearbyMountain(Mountain("$i", "$i", 36.0 + i / 40 * 0.01, 137.0 + i % 40 * 0.01, 3000.0 - i), 1.0, 0.0)
        }
        val groups = PeakLayout.WideGroups(peaks, 4f, scale = 320.0, rotatable = true) {
            val i = it.mountain.id.toInt()
            val x = i % 40 * 100f
            val y = i / 40 * 100f
            Box(x - 20, y - 12, x + 20, y)
        }
        assertEquals(1600, groups.representatives.size)
        assertEquals(peaks, groups.duringZoom(peaks, 310.0))
        assertEquals(listOf(peaks.first()), groups.duringZoom(peaks, 1.0))
        assertEquals(peaks, groups.duringZoom(peaks, 320.0))
    }

    @Test
    fun rotationWithPinchNoiseKeepsLayoutScaleAndIconSpacing() {
        assertEquals(100.0, PeakLayout.groupScale(100.0, null))
        for (angle in 0..360 step 5) {
            val forward = DialGeometry.project(1.0, angle.toDouble(), 0.0)
            val scale = PeakLayout.groupScale(100.0 + 3.0 * forward.x, 100.0)
            assertEquals(100.0, scale)
            val spacing = PeakIconSpacing.forMap(160.0, 320.0, 640.0, forward)!!
            spacing.reserve(160.0, 320.0)
            // 横の 19 dp は間引き、縦の 19 dp は残す。回転しても同じ 1 山を残す。
            val east = PlanOffset(19.0, 0.0).rotatedTo(forward)
            val north = PlanOffset(0.0, 19.0).rotatedTo(forward)
            spacing.offer("east", 160 + east.x, 320 - east.y)
            spacing.offer("north", 160 + north.x, 320 - north.y)
            assertEquals(setOf("north"), spacing.select(40, emptySet()))
        }
        assertEquals(95.0, PeakLayout.groupScale(95.0, 100.0))
        assertEquals(105.0, PeakLayout.groupScale(105.0, 100.0))
    }

    @Test
    fun roundedLabelsLeaveRoomBesideIconsWhileRotating() {
        val high = NearbyMountain(Mountain("a", "槍ヶ岳", 36.34, 137.65, 3180.0), 0.0, 0.0)
        val low = NearbyMountain(Mountain("b", "大喰岳", 36.33, 137.65, 3101.0), 1.0, 0.0)
        val shape = PeakLayout.LabelShape(10f, 15f)
        fun layout(angle: Double, gap: Double) = PeakLayout.WideGroups(
            listOf(low, high), 4f, scale = gap, rotatable = true, shape = shape,
        ) {
            val p = DialGeometry.project(it.distanceKm * gap, it.bearingDeg, angle)
            val x = p.x.toFloat()
            val y = p.y.toFloat()
            Box(x - 26.5f, y - 25, x + 26.5f, y + 22)
        }
        for (angle in 0..360 step 5) {
            val groups = layout(angle.toDouble(), 65.0)
            assertEquals(listOf(high, low), groups.representatives.values.toList())
            assertEquals(listOf(high, low), groups.duringZoom(groups.ordered, 65.0))
            assertEquals(listOf(high), groups.duringZoom(groups.ordered, 60.0))
            assertEquals(listOf(low), layout(angle.toDouble(), 60.0).members["a"])
        }
    }

    @Test
    fun rotationKeepsRepresentativesMembersAndCounts() {
        val peaks = listOf(0.0, 32.0, 47.0, 48.0, 150.0, 151.0).mapIndexed { i, km ->
            NearbyMountain(Mountain("$i", "$i", 36.0, 137.0 + km / 90, 3000.0 - i), km, 90.0)
        }
        for (angle in 0..360 step 5) {
            val groups = PeakLayout.WideGroups(peaks, 0f, rotatable = true) {
                val o = DialGeometry.project(it.distanceKm, it.bearingDeg, angle.toDouble())
                val x = o.x.toFloat()
                val y = -o.y.toFloat()
                Box(x - 20, y - 12, x + 20, y)
            }
            assertEquals(listOf("0", "2", "4"), groups.visibleIds { true })
            assertEquals(mapOf("1" to "0", "3" to "2", "5" to "4"), groups.owners)
            assertEquals(listOf(1, 1, 1), groups.visibleIds { true }.map(groups::otherCount))
        }
    }

    @Test
    fun nameTakesPriorityOverCountForIconOverlap() {
        val names = listOf(Box(0f, 0f, 20f, 10f))
        val counts = listOf(Box(0f, 10f, 20f, 20f))
        fun overlap(y: Float) = PeakLayout.iconOverlap(Box(5f, y, 15f, y + 8f), names, counts)
        assertEquals(PeakLayout.IconOverlap.COUNT, overlap(11f))
        assertEquals(PeakLayout.IconOverlap.NAME, overlap(6f))
        assertEquals(PeakLayout.IconOverlap.NONE, overlap(21f))
    }

    @Test
    fun showCountsForAllGroupedPeaks() {
        val peaks = listOf(0.0, 1.0, 45.0, 46.0, 120.0).mapIndexed { i, km ->
            NearbyMountain(Mountain("$i", "$i", 36.0, 137.0 + km / 90, 3000.0 - i), km, 90.0)
        }
        val groups = PeakLayout.WideGroups(peaks, 0f, rotatable = true) {
            val x = it.distanceKm.toFloat()
            Box(x - 20, -12f, x + 20, 0f)
        }
        assertEquals(listOf(1, 1, 0), groups.visibleIds { true }.map(groups::otherCount))
        assertEquals(mapOf("1" to "0", "3" to "2"), groups.owners)
    }

    @Test
    fun countVisibilityDoesNotDependOnTheNextLabelBeingOnScreen() {
        val peaks = (0..3).map { i ->
            NearbyMountain(Mountain("$i", "$i", 36.0, 137.0 + i * 0.05, 3000.0 - i), 10.0, 0.0)
        }
        val groups = PeakLayout.WideGroups(peaks, 0f) {
            val y = if (it.mountain.id.toInt() < 2) 0f else 14f
            Box(0f, y, 10f, y + 10f)
        }
        assertEquals(listOf(1, 1), groups.visibleIds { true }.map(groups::otherCount))
        assertEquals(listOf("0"), groups.visibleIds { it == "0" })
        assertEquals(listOf("0", "2"), groups.visibleIds { true })
        assertEquals(listOf(1, 1), groups.visibleIds { true }.map(groups::otherCount))
        assertEquals(listOf(peaks[1]), groups.members["0"])
    }

    @Test
    fun manualGroupsFollowLabelOverlapAtEveryScale() {
        val peaks = listOf(0.0, 0.01, 0.5).mapIndexed { i, km ->
            NearbyMountain(Mountain("$i", "$i", 36.0, 137.0 + km / 90, 3000.0 - i), km, 90.0)
        }
        for (range in listOf(2.0, 20.0, 39.9, 40.0, 40.1, 160.0, 640.0)) {
            val groups = PeakLayout.WideGroups(peaks, 4f) {
                val x = (it.distanceKm * 640 / range).toFloat()
                Box(x - 20, 0f, x + 20, 30f)
            }
            assertEquals("0", groups.owners["1"])
            assertEquals(if (range == 2.0) listOf("0", "2") else listOf("0"), groups.visibleIds { true })
            assertEquals(emptyList(), groups.visibleIds { it == "1" })
            assertEquals(peaks.size, groups.representatives.size + groups.owners.size)
        }
    }

    @Test
    fun widePanKeepsAllRepresentativesBeyondTheSettingsLimit() {
        val peaks = (0..49).map { i ->
            NearbyMountain(Mountain("$i", "$i", 36.0, 137.0 + i * 0.05, 3000.0 - i), 10.0, 0.0)
        }
        val groups = PeakLayout.WideGroups(peaks, 0f) {
            val x = it.mountain.id.toInt() * 20f
            Box(x, 0f, x + 10f, 10f)
        }
        val before = groups.visibleIds { it.toInt() >= 10 }
        val after = groups.visibleIds { true }
        assertEquals(40, before.size)
        assertEquals(50, after.size)
        assertEquals(before, after.filter { it.toInt() >= 10 })
    }

    @Test
    fun wideGridMatchesFullScanAtNegativeCoordinatesAndMargins() {
        val peaks = (0 until 120).map { i ->
            NearbyMountain(Mountain("$i", "$i", 35.0, 130.0 + i * 0.05, 3000.0 - i), 10.0, 0.0)
        }
        fun box(m: NearbyMountain): Box {
            val i = m.mountain.id.toInt()
            val x = (i % 12 - 6) * 10f
            val y = (i / 12 - 5) * 9f
            return Box(x, y, x + 8 + i % 3, y + 7)
        }
        val expected = PeakLayout.placeVisible(peaks, peaks.size, ::box, { false }, PeakLayout::areNeighbors,
            { it.mountain.elevationM }, margin = 3f, mountain = { it.mountain })
        val groups = PeakLayout.WideGroups(peaks, 3f, box = ::box)
        assertEquals(expected.associate { it.peak.mountain.id to it.members }, groups.members)
        assertEquals(peaks.size, groups.representatives.size + groups.owners.size)
    }

    @Test
    fun wideGroupsUseVisibleOwnersOnly() {
        val peaks = listOf(2000.0, 3000.0, 1000.0).mapIndexed { i, height ->
            val m = Mountain("$i", "$i", 36.0, 137.0 + i * 0.005, height)
            NearbyMountain(m, 10.0, 0.0)
        }
        val owners = PeakLayout.nearbyOwners(peaks)
        assertEquals(mapOf("0" to "1", "2" to "1"), owners)
        fun place(input: List<NearbyMountain>, gap: Float) = PeakLayout.placeVisible(
            input, 3,
            box = {
                val x = it.mountain.id.toInt() * gap
                Box(x, 0f, x + 10f, 10f)
            },
            drawnBefore = { false },
            neighbors = { _, _ -> error("距離の再計算") },
            elevationM = { it.mountain.elevationM },
            nearbyOwners = owners,
            mountain = { it.mountain },
        )
        assertEquals(peaks[1], place(peaks, 0f).single().peak)
        assertEquals(peaks[0], place(listOf(peaks[0], peaks[2]), 0f).single().peak)
        assertEquals(3, place(peaks, 20f).size)
    }

    @Test
    fun overlappingPeakBelongsToHighestNeighbor() {
        val peaks = listOf(2000.0, 3000.0, 1000.0).mapIndexed { i, height ->
            val m = Mountain("$i", "$i", 36.0, 137.0 + i * 0.005, height)
            NearbyMountain(m, 10.0, 0.0)
        }
        val groups = PeakLayout.placeVisible(
            peaks, 2,
            box = {
                val x = listOf(0f, 12f, 6f)[it.mountain.id.toInt()]
                Box(x, 0f, x + 10f, 10f)
            },
            drawnBefore = { false },
            neighbors = PeakLayout::areNeighbors,
            elevationM = { it.mountain.elevationM },
            mountain = { it.mountain },
        )
        assertEquals(listOf(PeakGroup(peaks[0], emptyList()), PeakGroup(peaks[1], listOf(peaks[2]))), groups)
    }

    @Test
    fun nearbyCellsPreserveGroupsAndReduceDistanceChecks() {
        val peaks = (0 until 400).map { i ->
            val m = Mountain("$i", "$i", 36.0 + i / 20 * 0.02, 137.0 + i % 20 * 0.02, 1000.0 + i)
            NearbyMountain(m, 10.0, 0.0)
        }
        var checks = 0
        fun place(indexed: Boolean) = PeakLayout.placeVisible(
            peaks, 15,
            box = { Box(0f, 0f, 10f, 10f) },
            drawnBefore = { false },
            neighbors = { a, b -> checks++; PeakLayout.areNeighbors(a, b) },
            elevationM = { it.mountain.elevationM },
            mountain = if (indexed) { m -> m.mountain } else null,
        )
        val expected = place(false)
        val allChecks = checks
        checks = 0
        assertEquals(expected, place(true))
        assertTrue(checks < allChecks / 4)
    }

    @Test
    fun placeVisibleGroupsOverlapsAtCurrentHeading() {
        val xs = mapOf("A1" to 0f, "B1" to 5f, "C1" to 20f)
        // B1 は A1 と重なるので山名を省き、A1 にまとめる。
        assertEquals(listOf("A1" to listOf("B1"), "C1" to emptyList()), place(listOf("A1", "B1", "C1"), xs))
        // 上限で省いた C1 は、どの山とも重ならないのでまとめない。
        assertEquals(listOf("A1" to listOf("B1")), place(listOf("A1", "B1", "C1"), xs, limit = 1))
    }

    @Test
    fun placeVisibleKeepsDrawnPeaks() {
        val xs = mapOf("A1" to 0f, "B1" to 5f, "C1" to 40f)
        // 前回描いた B1 は、優先度の高い A1 が入ってきても残る。順は優先順のまま。
        assertEquals(listOf("B1" to listOf("A1"), "C1" to emptyList()), place(listOf("A1", "B1", "C1"), xs, drawn = setOf("B1", "C1")))
        // 上限に達しているときも、前回描いた山を先に残す。
        assertEquals(listOf("C1" to emptyList<String>()), place(listOf("A1", "C1"), xs, limit = 1, drawn = setOf("C1")))
    }

    @Test
    fun placeVisibleNeedsMarginForNewPeaks() {
        val xs = mapOf("A1" to 0f, "B1" to 12f)
        // 2px しか離れていない B1 は、新しく出すときは余白 4px に足りないので山名を出さないが、描いているなら残す。
        assertEquals(listOf("A1" to listOf("B1")), place(listOf("A1", "B1"), xs, drawn = setOf("A1"), margin = 4f))
        assertEquals(listOf("A1" to emptyList(), "B1" to emptyList()), place(listOf("A1", "B1"), xs, drawn = setOf("A1", "B1"), margin = 4f))
    }

    @Test
    fun placeVisiblePrefersHigherNeighbor() {
        val xs = mapOf("A2900" to 0f, "A3190" to 5f)
        // 仰角で先に来る A2900 が描いてあっても、そばの高い A3190 と重なるなら A3190 を出す。
        assertEquals(listOf("A3190" to listOf("A2900")), place(listOf("A2900", "A3190"), xs, drawn = setOf("A2900")))
    }

    @Test
    fun placeVisibleResolvesChainOfNeighborsByHeight() {
        // A1 < A2 < A3 が鎖のように並び、A1 と A2、A2 と A3 は重なるが、A1 と A3 は重ならない。
        // 並ぶ順によらず、A3 を残して A2 を省き、A2 が省かれたので A1 は残す。
        val xs = mapOf("A1" to 0f, "A2" to 8f, "A3" to 16f)
        val expected = listOf("A1" to emptyList(), "A3" to listOf("A2"))
        assertEquals(expected, place(listOf("A1", "A2", "A3"), xs))
        assertEquals(listOf("A3" to listOf("A2"), "A1" to emptyList()), place(listOf("A3", "A2", "A1"), xs))
    }

    @Test
    fun placeVisibleDoesNotLetOtherMassifsDominate() {
        // 別の山塊の高い山は、重なっても優先しない(優先順で先に置いた山が残る)。
        val xs = mapOf("A1000" to 0f, "B3000" to 5f)
        assertEquals(listOf("A1000" to listOf("B3000")), place(listOf("A1000", "B3000"), xs))
    }

    @Test
    fun tagCountCountsDistinctTags() {
        fun count(vararg tags: String) = Mountain("osm:1", "山", 0.0, 0.0, 1000.0, tags = tags.toList()).tagCount
        assertEquals(0, count())
        assertEquals(1, count("日本百名山"))
        assertEquals(1, count("日本百名山", "日本百名山", ""))
        assertEquals(2, count("日本百名山", "花の百名山"))
    }

    @Test
    fun priorityOrderAddsBonusPerTag() {
        fun at(name: String, ele: Double, km: Double, vararg tags: String) =
            NearbyMountain(Mountain(name, name, 0.0, 0.0, ele, tags = tags.toList()), km, 0.0)
        val near = at("裏山", 600.0, 2.0)
        val plain = at("遠い山", 1500.0, 40.0)
        val one = at("百名山", 1500.0, 40.0, "日本百名山")
        val two = at("二つ", 1200.0, 50.0, "日本百名山", "花の百名山")
        val high = at("高い山", 2500.0, 40.0)
        // タグ 1 つにつき仰角に 3° を上乗せする。すぐ近くの大きく見える山(約 17°)は、タグの付いた遠くの山より先のまま。
        assertEquals(listOf("裏山", "二つ", "百名山", "高い山", "遠い山"),
            PeakLayout.priorityOrder(listOf(plain, high, one, two, near), 0.0).map { it.mountain.name })
        // 候補の枠が足りないときも、同じ見かけの高さならタグの付いた山を先に選ぶ。
        assertEquals(listOf("百名山"),
            PeakLayout.candidates(listOf(plain, one), 0.0, emptySet(), reachKm = 100.0, limit = 1).map { it.mountain.name })
        // タグの無い山データでは、今までと同じ順。
        assertEquals(listOf("裏山", "高い山", "遠い山"),
            PeakLayout.priorityOrder(listOf(plain, high, near), 0.0).map { it.mountain.name })
    }

    @Test
    fun placeVisiblePrefersTaggedNeighbor() {
        val xs = mapOf("A2900" to 0f, "A3190" to 5f)
        // そばの高い A3190 より、タグの付いた A2900 を代表にする。
        assertEquals(listOf("A2900" to listOf("A3190")), place(listOf("A3190", "A2900"), xs, tags = mapOf("A2900" to 1)))
        // タグの数が多いほうを代表にする。
        assertEquals(listOf("A2900" to listOf("A3190")),
            place(listOf("A3190", "A2900"), xs, tags = mapOf("A2900" to 2, "A3190" to 1)))
        // タグの数が同じなら、今までどおり高い山を代表にする。
        assertEquals(listOf("A3190" to listOf("A2900")),
            place(listOf("A2900", "A3190"), xs, tags = mapOf("A2900" to 1, "A3190" to 1)))
    }

    @Test
    fun placeVisiblePrefersTaggedPeakOverDrawnPeak() {
        val xs = mapOf("A1000" to 0f, "B800" to 5f, "C1" to 40f)
        // 別の山塊でも、重なるならタグの付いた B800 の山名を出す。前回描いた A1000 より先にする。
        assertEquals(listOf("B800" to listOf("A1000"), "C1" to emptyList()),
            place(listOf("B800", "A1000", "C1"), xs, drawn = setOf("A1000", "C1"), tags = mapOf("B800" to 1)))
        // 上限に達しているときも、タグの付いた山を先に残す。
        assertEquals(listOf("B800" to listOf("A1000")),
            place(listOf("B800", "A1000", "C1"), xs, limit = 1, drawn = setOf("A1000", "C1"), tags = mapOf("B800" to 1)))
    }

    @Test
    fun iconAlpha() {
        assertEquals(0.32f, PeakLayout.iconAlpha(-1.0))
        assertEquals(0.52f, PeakLayout.iconAlpha(1.5))
        assertEquals(0.72f, PeakLayout.iconAlpha(4.0))
        assertEquals(0.15f, PeakLayout.iconAlpha(4.0, PeakLayout.IconOverlap.NAME))
        assertEquals(0.32f, PeakLayout.iconAlpha(0.0))
        assertEquals(0.72f, PeakLayout.iconAlpha(3.0, PeakLayout.IconOverlap.COUNT))
    }

    @Test
    fun elevationClass() {
        fun cls(ele: Double?) = Mountain("osm:1", "山", 0.0, 0.0, ele).elevationClass()
        assertEquals(ElevationClass.LOW, cls(null))
        assertEquals(ElevationClass.LOW, cls(999.9))
        assertEquals(ElevationClass.MIDDLE, cls(1000.0))
        assertEquals(ElevationClass.MIDDLE, cls(1999.9))
        assertEquals(ElevationClass.HIGH, cls(2000.0))
        assertEquals(ElevationClass.HIGH, cls(3776.0))
    }

    @Test
    fun followsGroupsWhileZoomingOutPastTheLimit() {
        val previous = listOf(PeakGroup("a1", listOf("b1", "c1")), PeakGroup("d1", emptyList()))
        // 並び順が変わっても代表と仲間はそのまま。画面を出た山は外し、新しく入った山は追加しない。
        val current = mapOf("b" to "b2", "a" to "a2", "e" to "e2")
        val groups = PeakLayout.followGroups(previous, current) { it.take(1) }
        assertEquals(listOf(PeakGroup("a2", listOf("b2"))), groups)
    }
}

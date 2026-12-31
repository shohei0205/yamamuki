// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** iOS の FlingTests と同じ確認。 */
class FlingTest {
    @Test
    fun zoomPullAtBothLimits() {
        for (panorama in listOf(false, true)) {
            val near = if (panorama) 15.0 else 2.0
            val far = if (panorama) 120.0 else DialGeometry.MAX_RANGE_KM
            for ((edge, factor) in listOf(near to 2.0, far to 0.5)) {
                val (step, pull) = EdgePull().zoom(factor * factor, edge * factor, panorama)
                assertEquals(factor, step, 1e-9)
                assertTrue(if (factor > 1) pull.scale in 1.17..1.18 else pull.scale in 0.85..0.86)
                val (reverse, rest) = pull.zoom(1 / (factor * factor), edge, panorama)
                assertEquals(1 / factor, reverse, 1e-9)
                assertEquals(1.0, rest.scale)
                assertEquals(1.0, pull.returning(0.45, 0.0).scale)
            }
        }
    }

    @Test
    fun mapKeepsFirstMidpointWhileStretchedAndReturning() {
        val anchor = PlanOffset(80.0, -260.0)
        for ((span, factor) in listOf(2.0 to 1.2, DialGeometry.MAX_RANGE_KM to 0.8)) {
            val (_, first) = EdgePull().zoom(factor, span, false, anchor)
            val (step, more) = first.zoom(factor, span, false, PlanOffset(90.0, -280.0))
            assertEquals(1.0, step)
            for (pull in listOf(first, more, more.returning(0.08, 0.0))) {
                val shift = pull.mapShift()
                assertEquals(anchor.x, anchor.x * pull.scale + shift.x, 1e-9)
                assertEquals(anchor.y, anchor.y * pull.scale + shift.y, 1e-9)
            }
            assertEquals(EdgePull(), more.returning(0.5, 0.0))
            assertEquals(EdgePull(), more.zoom(1 / (factor * factor * factor), span, false).second)
        }
    }

    @Test
    fun rotationContinuesThroughZoomLimitAndReturn() {
        for ((range, factor) in listOf(DialGeometry.MAX_RANGE_KM * 0.9 to 0.8, 2.2 to 1.2)) {
            val rotation = MapRotation()
            val center = PlanOffset(20.0, -150.0)
            repeat(4) { assertEquals(1.0, rotation.step(1.0, EdgePull())) }
            val (zoom, pull) = EdgePull().zoom(factor, range, false, center)
            assertEquals(if (range > 10) DialGeometry.MAX_RANGE_KM else 2.0, range / zoom, 1e-9)
            assertEquals(0.5, rotation.step(0.5, pull))
            val (stopped, more) = pull.zoom(factor, range / zoom, false, PlanOffset(32.0, -130.0))
            assertEquals(1.0, stopped, 1e-9)
            assertEquals(center, more.anchor)
            assertEquals(-5.0, rotation.step(-5.0, more))
            val returning = more.returning(0.08, 0.0)
            assertEquals(center, returning.anchor)
            assertEquals(-0.5, rotation.step(-0.5, returning))
        }
    }

    @Test
    fun ignoresSmallTwistsUntilRotationStartsAtLimit() {
        val rotation = MapRotation()
        val pull = EdgePull(0.1)
        repeat(5) {
            assertEquals(0.0, rotation.step(0.5, pull))
            assertEquals(0.0, rotation.step(-0.5, pull))
        }
        assertEquals(-3.0, rotation.step(-3.0, pull))
        assertEquals(0.25, rotation.step(0.25, pull))
    }

    @Test
    fun springCarriesMomentumThenSettles() {
        val pull = EdgePull(-3.0)
        assertTrue(pull.returning(0.04, -800.0).distance < -3.0)
        assertTrue(pull.returning(0.3, -800.0).distance in -1.0..0.0)
        assertEquals(0.0, pull.returning(0.45, -800.0).distance)
        assertTrue(pull.returning(0.1, 0.0).distance in -3.0..0.0)
    }

    @Test
    fun velocityUsesOnlyTheLastMoments() {
        val v = SwipeVelocity()
        // 初めの 0.2 秒はゆっくり、最後の 0.1 秒は 1 秒あたり横 1,000・縦 -500 で動かす。
        for (i in 0..20) v.add(i * 0.01, i * 0.1, 0.0)
        for (i in 1..11) v.add(0.2 + i * 0.01, 2 + i * 10.0, i * -5.0)
        val at = v.at(0.315)
        assertEquals(1000.0, at.x, 1.0)
        assertEquals(-500.0, at.y, 1.0)
    }

    @Test
    fun acceleratingReleaseKeepsMostOfTheSpeed() {
        val v = SwipeVelocity()
        // 0.1 秒かけて、止まった状態から 1 秒あたり 2,000 まで加速しながら離す。
        for (i in 0..10) v.add(i * 0.01, 10_000 * (i * 0.01) * (i * 0.01), 0.0)
        val at = v.at(0.105)
        assertTrue(at.x in 1400.0..2000.0, "at=$at")
    }

    @Test
    fun sparseMovesStillGiveVelocity() {
        // 指の位置が 0.06 秒おきにしか届かなくても、最後の 2 点から速さを求める。
        val v = SwipeVelocity()
        for (i in 0..3) v.add(i * 0.06, i * 60.0, i * -30.0)
        val at = v.at(0.19)
        assertEquals(1000.0, at.x, 1e-6)
        assertEquals(-500.0, at.y, 1e-6)
        // 止めてから離したら 0 のまま。
        assertEquals(PlanOffset(0.0, 0.0), v.at(0.24))

        val pinch = PinchVelocity()
        for (i in 0..3) pinch.add(i * 0.06, exp(2 * 0.06), 100 * 0.06)
        pinch.fingersChanged(2, 1, 0.19)
        val fling = pinch.flingAt(0.2)!!
        assertEquals(exp(Fling.DECAY_S * (2 - PinchFling.STOP_ZOOM_SPEED)), fling.zoomAt(10.0), 1e-6)
        assertEquals(PinchFling.ROTATION_DECAY_S * (100 - PinchFling.STOP_ROTATION_SPEED), fling.rotationAt(10.0), 1e-6)
    }

    @Test
    fun stoppingBeforeReleaseLeavesNoVelocity() {
        val v = SwipeVelocity()
        assertEquals(PlanOffset(0.0, 0.0), v.at(0.0))
        v.add(0.0, 0.0, 0.0)
        assertEquals(PlanOffset(0.0, 0.0), v.at(0.0))
        v.add(0.02, 20.0, 0.0)
        assertEquals(PlanOffset(0.0, 0.0), v.at(0.2))
    }

    @Test
    fun slowReleaseDoesNotFling() {
        assertNull(Fling.of(PlanOffset(0.0, 0.0)))
        assertNull(Fling.of(PlanOffset(Fling.MIN_SPEED - 1, 0.0)))
        assertNull(Fling.of(PlanOffset(Double.NaN, 0.0)))
        assertNotNull(Fling.of(PlanOffset(0.0, -Fling.MIN_SPEED)))
    }

    @Test
    fun flingSlowsDownAndStops() {
        val fling = Fling.of(PlanOffset(600.0, -800.0))!!
        assertEquals(0.0, fling.offsetAt(0.0).x, 1e-9)
        assertEquals(0.0, fling.offsetAt(0.0).y, 1e-9)
        val moved = (0..4).map { fling.offsetAt(it * 0.1).x }
        val steps = moved.zipWithNext { a, b -> b - a }
        assertTrue(steps.all { it > 0 } && steps.zipWithNext().all { (a, b) -> b < a }, "steps=$steps")
        // 動く量は (速さ - 止まる速さ) × 減る時間。止まったあとは動かない。
        val end = fling.offsetAt(fling.durationS)
        assertEquals(600 * Fling.DECAY_S * (1 - Fling.STOP_SPEED / 1000), end.x, 1e-6)
        assertEquals(-800 * Fling.DECAY_S * (1 - Fling.STOP_SPEED / 1000), end.y, 1e-6)
        assertEquals(end, fling.offsetAt(100.0))
    }

    @Test
    fun strongFlickIsLimited() {
        val limited = Fling.of(PlanOffset(Fling.MAX_SPEED * 5, 0.0))!!
        assertEquals(Fling.of(PlanOffset(Fling.MAX_SPEED, 0.0))!!.offsetAt(10.0).x, limited.offsetAt(10.0).x, 1e-6)
    }

    @Test
    fun fastestFlingsStopSoon() {
        val fling = Fling.of(PlanOffset(Fling.MAX_SPEED, 0.0))!!
        assertEquals(0.9, fling.durationS, 0.05)
        assertEquals(900.0, fling.offsetAt(10.0).x, 10.0)
        val pinch = PinchFling.of(PinchFling.MAX_ZOOM_SPEED, PinchFling.MAX_ROTATION_SPEED)!!
        assertEquals(0.72, pinch.durationS, 0.05)
        assertEquals(2.44, pinch.zoomAt(10.0), 0.05)
        assertEquals(54.0, pinch.rotationAt(10.0), 1.0)
    }

    /** 0.1 秒かけて、1 秒あたりの倍率の自然対数が [zoomSpeed]、角度が [rotationSpeed] になるよう動かす。 */
    private fun pinch(zoomSpeed: Double, rotationSpeed: Double) = PinchVelocity().apply {
        for (i in 0..10) add(i * 0.01, exp(zoomSpeed * 0.01), rotationSpeed * 0.01)
    }

    @Test
    fun pinchUsesTheVelocityAtTheFirstLift() {
        val v = pinch(2.0, -100.0)
        v.fingersChanged(2, 1, 0.11)
        val fling = v.flingAt(0.2)!!
        assertEquals(exp(Fling.DECAY_S * (2 - PinchFling.STOP_ZOOM_SPEED)), fling.zoomAt(10.0), 1e-6)
        assertEquals(-PinchFling.ROTATION_DECAY_S * (100 - PinchFling.STOP_ROTATION_SPEED), fling.rotationAt(10.0), 1e-6)
        assertEquals(1.0, fling.zoomAt(0.0), 1e-9)
        assertEquals(fling.zoomAt(fling.durationS), fling.zoomAt(10.0), 1e-9)
    }

    @Test
    fun pinchDoesNotFlingAfterAPause() {
        // 指が 2 本とも付いたまま。
        assertNull(pinch(2.0, 0.0).flingAt(0.11))
        // 止めてから離した。
        assertNull(pinch(2.0, 0.0).apply { fingersChanged(2, 1, 0.3) }.flingAt(0.31))
        // 1 本を残して止めた。
        assertNull(pinch(2.0, 0.0).apply { fingersChanged(2, 1, 0.11) }.flingAt(0.5))
        // 指を置き直した。
        assertNull(pinch(2.0, 0.0).apply { fingersChanged(2, 1, 0.11); fingersChanged(1, 2, 0.115); fingersChanged(2, 1, 0.12) }.flingAt(0.13))
        assertNull(PinchVelocity().apply { add(0.0, 0.0, 0.0); add(0.01, Double.NaN, 0.0); fingersChanged(2, 1, 0.02) }.flingAt(0.02))
    }

    @Test
    fun pinchFlingsOnlyTheFastPart() {
        assertNull(PinchFling.of(PinchFling.MIN_ZOOM_SPEED * 0.9, PinchFling.MIN_ROTATION_SPEED * 0.9))
        assertNull(PinchFling.of(Double.NaN, Double.NaN))
        val zoomOnly = PinchFling.of(-1.0, PinchFling.MIN_ROTATION_SPEED * 0.9)!!
        assertTrue(zoomOnly.zoomAt(1.0) < 1)
        assertEquals(0.0, zoomOnly.rotationAt(1.0), 1e-9)
        val rotationOnly = PinchFling.of(0.0, 90.0)!!
        assertEquals(1.0, rotationOnly.zoomAt(1.0), 1e-9)
        assertTrue(rotationOnly.rotationAt(1.0) > 0)
    }

    @Test
    fun strongPinchIsLimited() {
        val limited = PinchFling.of(PinchFling.MAX_ZOOM_SPEED * 5, -PinchFling.MAX_ROTATION_SPEED * 5)!!
        val fastest = PinchFling.of(PinchFling.MAX_ZOOM_SPEED, -PinchFling.MAX_ROTATION_SPEED)!!
        assertEquals(fastest.zoomAt(10.0), limited.zoomAt(10.0), 1e-9)
        assertEquals(fastest.rotationAt(10.0), limited.rotationAt(10.0), 1e-9)
    }
}

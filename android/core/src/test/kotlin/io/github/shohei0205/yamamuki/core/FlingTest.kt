// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** iOS の FlingTests と同じ確認。 */
class FlingTest {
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
}

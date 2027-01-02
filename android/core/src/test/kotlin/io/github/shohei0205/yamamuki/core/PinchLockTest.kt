// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals

class PinchLockTest {
    private val none = PinchStep(1.0, 0.0)

    @Test
    fun zoomKeepsTheHeading() {
        val lock = PinchLock()
        // 200 の間隔で 5 % 広げると 10 動く。角度は 1°(約 3.5)だけ。
        assertEquals(none, lock.filter(1.05, 1.0, 200.0))
        assertEquals(PinchStep(1.1, 0.0), lock.filter(1.1, 2.0, 210.0))
        // 決めたあとは、大きく回しても回転に変わらない。
        assertEquals(PinchStep(1.0, 0.0), lock.filter(1.0, -40.0, 210.0))
    }

    @Test
    fun rotationAlsoZooms() {
        val lock = PinchLock()
        assertEquals(none, lock.filter(1.01, -5.0, 200.0))
        assertEquals(PinchStep(1.02, -3.0), lock.filter(1.02, -3.0, 200.0))
        assertEquals(PinchStep(0.5, 0.5), lock.filter(0.5, 0.5, 200.0))
    }

    @Test
    fun smallMovesAddUpBeforeDeciding() {
        val lock = PinchLock()
        // 1 回に 1 % (間隔 200 で約 2)ずつ縮める。合わせて 8 を超えるまでは動かさない。
        repeat(4) { assertEquals(none, lock.filter(0.99, 0.0, 200.0)) }
        assertEquals(none, lock.filter(1.0, 0.0, 200.0))
        assertEquals(PinchStep(0.99, 0.0), lock.filter(0.99, 0.0, 200.0))
    }

    @Test
    fun decidesAgainOnlyAfterFingersArePlacedAgain() {
        val lock = PinchLock()
        lock.fingersChanged(1, 2)
        lock.filter(1.1, 0.0, 200.0)
        // 3 本目が触れて離れても、決めた方のまま。
        lock.fingersChanged(2, 3)
        lock.fingersChanged(3, 2)
        assertEquals(PinchStep(1.1, 0.0), lock.filter(1.1, 10.0, 200.0))
        lock.fingersChanged(2, 1)
        lock.fingersChanged(1, 2)
        assertEquals(none, lock.filter(1.0, 10.0, 200.0))
        assertEquals(PinchStep(1.1, 10.0), lock.filter(1.1, 10.0, 200.0))
    }

    @Test
    fun rotationNearEitherLimitIgnoresChangesInFingerSpacing() {
        for (separate in listOf(false, true)) {
            for (range in listOf(2.0, 2.01, DialGeometry.MAX_RANGE_KM - 0.1, DialGeometry.MAX_RANGE_KM)) {
                val lock = PinchLock()
                val drift = if (range < 3) 1.01 else 0.99
                assertEquals(none, lock.filter(drift, 0.5, 200.0, range, separate))
                repeat(8) {
                    assertEquals(PinchStep(1.0, 3.0), lock.filter(drift, 3.0, 200.0, range, separate))
                }
                val zoom = if (range < 3) 0.9 else 1.1
                assertEquals(PinchStep(zoom, 1.0), lock.filter(zoom, 1.0, 200.0, range, separate))
            }
        }
    }

    @Test
    fun deliberateZoomAndOrdinaryCombinedGesturesStillWork() {
        val lock = PinchLock()
        assertEquals(PinchStep(1.1, 0.0), lock.filter(1.1, 0.0, 200.0, 2.0, false))
        lock.fingersChanged(1, 2)
        assertEquals(PinchStep(1.01, -1.0), lock.filter(1.01, -1.0, 200.0, 20.0, false))
    }

    @Test
    fun brokenMovesAreIgnored() {
        val lock = PinchLock()
        assertEquals(none, lock.filter(0.0, 0.0, 200.0))
        assertEquals(none, lock.filter(Double.NaN, 0.0, 200.0))
        assertEquals(none, lock.filter(1.0, Double.NaN, 200.0))
        assertEquals(none, lock.filter(1.0, 5.0, 200.0))
        assertEquals(PinchStep(1.0, 5.0), lock.filter(1.0, 5.0, 200.0))
    }
}

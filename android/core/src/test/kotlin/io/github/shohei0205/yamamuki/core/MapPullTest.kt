// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.*

class MapPullTest {
    @Test fun stopsAtOuterEdgesAndSlidesAlongExcludedTiles() {
        val from = MapCenter(35.0, 140.0)
        assertEquals(MapCenter(20.0, 154.0), sampleCoverage.bounded(from, MapCenter(19.0, 156.0)))
        assertEquals(MapCenter(46.0, 141.0), sampleCoverage.bounded(from, MapCenter(48.0, 141.0)))
        assertEquals(MapCenter(25.0, 122.0), sampleCoverage.bounded(MapCenter(25.0, 124.0), MapCenter(25.0, 121.0)))
        assertEquals(MapCenter(36.0, 131.0), sampleCoverage.bounded(MapCenter(37.5, 132.0), MapCenter(36.0, 130.0)))
        val north = sampleCoverage.bounded(from, MapCenter(46.0, 143.0))
        assertEquals(45.4, north.latitude)
        assertTrue(sampleCoverage.contains(north))
        assertEquals(from, sampleCoverage.bounded(MapCenter(50.0, 140.0), from))
    }

    @Test fun rotatedPullResistsAndReverses() {
        val edge = MapCenter(46.0, 141.0)
        val target = PanGeometry.pan(edge, edge, 100.0, 0.0, 2.0, 90.0)
        val (center, pull) = MapPull().constrain(edge, edge, target, 2.0, 90.0, sampleCoverage)
        assertEquals(46.0, center.latitude)
        assertEquals(100.0, pull.x, 1e-6)
        val shift = pull.shift(PlanOffset(0.0, 0.0), 80.0)
        assertTrue(shift.x > 0 && shift.x < 80)
        assertTrue(pull.returning(0.1).x in 0.0..<pull.x)
        assertEquals(MapPull(), pull.returning(EdgePull.RETURN_S))
        val back = PanGeometry.pan(edge, center, -120.0, 0.0, 2.0, 90.0)
        val (inside, released) = pull.constrain(edge, center, back, 2.0, 90.0, sampleCoverage)
        assertTrue(inside.latitude < 46.0)
        assertEquals(MapPull(), released)
    }
}

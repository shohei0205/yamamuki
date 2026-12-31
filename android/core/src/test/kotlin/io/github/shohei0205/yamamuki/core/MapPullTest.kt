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

    @Test fun diagonalPullUsesOneFifthOfShortSideInEitherOrientation() {
        val origin = PlanOffset(0.0, 0.0)
        val pull = MapPull(3e9, 4e9)
        val portrait = pull.shift(origin, 900.0, 1400.0)
        assertEquals(portrait, pull.shift(origin, 1400.0, 900.0))
        assertEquals(108.0, portrait.x, 0.001)
        assertEquals(144.0, portrait.y, 0.001)
        assertEquals(origin, pull.shift(origin, 0.0, 900.0))
    }

    @Test fun rotatedPullResistsAndReverses() {
        val edge = sampleCoverage.bounded(MapCenter(35.0, 141.0), MapCenter(49.0, 141.0), scroll = true)
        assertTrue(edge.latitude > 46.0)
        val target = PanGeometry.pan(edge, edge, 100.0, 0.0, 2.0, 90.0)
        val (center, pull) = MapPull().constrain(edge, edge, target, 2.0, 90.0, sampleCoverage)
        assertEquals(edge.latitude, center.latitude, 1e-8)
        assertEquals(100.0, pull.x, 1e-6)
        val shift = pull.shift(PlanOffset(0.0, 0.0), 400.0, 800.0)
        assertTrue(shift.x > 0 && shift.x < 80)
        assertTrue(pull.returning(0.1).x in 0.0..<pull.x)
        assertEquals(MapPull(), pull.returning(EdgePull.RETURN_S))
        val back = PanGeometry.pan(edge, center, -120.0, 0.0, 2.0, 90.0)
        val (inside, released) = pull.constrain(edge, center, back, 2.0, 90.0, sampleCoverage)
        assertTrue(inside.latitude < edge.latitude)
        assertEquals(MapPull(), released)
    }
}

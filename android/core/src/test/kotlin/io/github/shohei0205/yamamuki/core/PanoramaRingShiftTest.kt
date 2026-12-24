// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PanoramaRingShiftTest {
    private val ring = PanoramaRing(48.0, 97) // 1 km おき

    /** 東へ [east]・北へ [north] km の地点の、平らに傾いた地形の標高。 */
    private fun plane(east: Double, north: Double) = 1000 + 20 * east - 30 * north

    /** 視点が東へ [cx]・北へ [cy] km の所にあるときの、段の点の標高。 */
    private fun heights(cx: Double, cy: Double) = FloatArray(ring.samples * ring.samples) {
        val a = it % ring.samples
        val b = it / ring.samples
        plane(cx + a * ring.stepKm - ring.halfKm, cy + ring.halfKm - b * ring.stepKm).toFloat()
    }

    @Test
    fun shiftsValuesToTheNewViewpoint() {
        // 東へ 1.5 km・南へ 0.5 km 動く。
        val (lat, lon) = GeoMath.destination(35.0, 138.0, kotlin.math.hypot(1.5, 0.5), Math.toDegrees(kotlin.math.atan2(1.5, -0.5)))
        val shift = assertNotNull(PanoramaRingShift.of(ring, 35.0, 138.0, lat, lon))
        val moved = shift.heights(heights(0.0, 0.0))
        val expected = heights(1.5, -0.5)
        val missing = shift.missing.toHashSet()
        for (i in moved.indices) {
            if (i in missing) {
                assertTrue(moved[i].isNaN())
            } else {
                assertEquals(expected[i], moved[i], 1f, "点 $i")
            }
        }
        // 東の 2 列(1.5 点ずれる)と、南の 1 行(0.5 点ずれる)が前の格子の外になる。
        val n = ring.samples
        assertEquals(2 * n + n - 2, shift.missing.size)
        assertTrue(n - 1 in missing && n - 2 in missing && n - 3 !in missing)
        assertTrue((n - 1) * n in missing && (n - 2) * n !in missing)
    }

    @Test
    fun shiftsCoverAndKeepsNearestValueNextToMissingData() {
        val shift = assertNotNull(PanoramaRingShift.of(ring, 35.0, 138.0, 35.0, 138.0))
        assertEquals(0, shift.missing.size)
        val bytes = ByteArray(ring.samples * ring.samples) { (it % 256).toByte() }
        assertTrue(bytes.contentEquals(shift.bytes(bytes)))
        val old = heights(0.0, 0.0).also { it[5] = Float.NaN }
        val same = shift.heights(old)
        assertTrue(same[5].isNaN())
        assertEquals(old[6], same[6])
    }

    @Test
    fun recalculatesFineRingsAndLongMoves() {
        // 細かい段(25 m おき)は使い回さない。
        assertNull(PanoramaRingShift.of(PanoramaRing(4.0, 321), 35.0, 138.0, 35.0, 138.0))
        // 半径の 1 割(4.8 km)を超えて動いたら使い回さない。
        val (lat, lon) = GeoMath.destination(35.0, 138.0, 5.0, 90.0)
        assertNull(PanoramaRingShift.of(ring, 35.0, 138.0, lat, lon))
        val (nearLat, nearLon) = GeoMath.destination(35.0, 138.0, 4.0, 90.0)
        assertNotNull(PanoramaRingShift.of(ring, 35.0, 138.0, nearLat, nearLon))
    }
}

// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** iOS の PanoramaFootTests と同じ確認。 */
class PanoramaFootTest {
    private fun grid(height: (Double, Double) -> Double): PanoramaGrid {
        val ring = PanoramaRing(1.0, 81)
        return PanoramaGrid(listOf(ring), listOf(FloatArray(81 * 81) { i ->
            height(i % 81 * ring.stepKm - ring.halfKm, ring.halfKm - i / 81 * ring.stepKm).toFloat()
        }))
    }

    @Test
    fun targetIsTheMedianWithinTheDepth() {
        // 視点 1,000 m、周りの中央値が 996 m ならそのまま、980 m なら 10 m 下まで、視点より高ければ 2 m 下まで。
        assertEquals(996.0, PanoramaFoot.of(grid { _, _ -> 996.0 }, 1000.0).targetM!!, 1e-3)
        assertEquals(990.0, PanoramaFoot.of(grid { _, _ -> 980.0 }, 1000.0).targetM!!, 1e-3)
        assertEquals(998.0, PanoramaFoot.of(grid { _, _ -> 1050.0 }, 1000.0).targetM!!, 1e-3)
        // 北だけにある深い谷には引っ張られない。
        assertEquals(996.0, PanoramaFoot.of(grid { _, n -> if (n > 0.09) 500.0 else 996.0 }, 1000.0).targetM!!, 1e-3)
    }

    @Test
    fun lowersOnlyHighGroundNearTheEye() {
        val foot = PanoramaFoot(1000.0, 990.0)
        assertEquals(990.0, foot.lower(1000.0, 0.0), 1e-9)
        assertEquals(990.0, foot.lower(1000.0, 0.1), 1e-9)
        assertEquals(995.0, foot.lower(1000.0, 0.15), 1e-9)
        assertEquals(1000.0, foot.lower(1000.0, 0.2), 1e-9)
        assertEquals(1000.0, foot.lower(1000.0, 5.0), 1e-9)
        assertEquals(950.0, foot.lower(950.0, 0.05), 1e-9)
        assertTrue(foot.lower(Double.NaN, 0.05).isNaN())
    }

    @Test
    fun fewKnownDirectionsUseEachPoint() {
        // 東側の 3 方向だけ標高が分かる。
        val foot = PanoramaFoot.of(grid { e, _ -> if (e > 0.02) 995.0 else Double.NaN }, 1000.0)
        assertNull(foot.targetM)
        // 半径の 2 割(20 m)を引いた高さを、視点の 10〜2 m 下に収める。
        assertEquals(990.0, foot.lower(995.0, 0.05), 1e-9)
        // 視点より 15 m 高い所は、下げる量(995 m までの 20 m)を 84.375 % に減らす。
        assertEquals(998.125, foot.lower(1015.0, 0.05), 1e-9)
    }

    @Test
    fun keepsGroundWellAboveTheEye() {
        val foot = PanoramaFoot(1000.0, 990.0)
        assertEquals(990.0, foot.lower(1010.0, 0.05), 1e-9)
        assertEquals(1005.0, foot.lower(1020.0, 0.05), 1e-9)
        assertEquals(1030.0, foot.lower(1030.0, 0.05), 1e-9)
        // もとの地形が高いほど、下げたあとも高い(途中で上下が入れ替わらない)。
        val lowered = (0..40).map { foot.lower(1000.0 + it, 0.05) }
        assertTrue(lowered.zipWithNext().all { (a, b) -> b >= a }, "lowered=$lowered")
    }

    @Test
    fun rockPeakInFrontKeepsItsHeight() {
        // 視点の北 100 m に、高さ 100 m・底の半径 100 m の円すいの岩峰がある(槍ヶ岳の穂先を近くから見上げるとき)。
        val original = grid { e, n -> 1000 + 100 * maxOf(0.0, 1 - hypot(e, n - 0.1) / 0.1) }
        val eye = TerrainPanorama.eyeAltitude(1000.0)
        val lowered = PanoramaFoot.lowered(original, eye)
        assertEquals(1100.0, lowered.heightAt(0.0, 0.1), 1e-3)
        val peak = NearbyMountain(Mountain("rock", "rock", 0.0, 0.0, 1100.0), 0.1, 0.0)
        assertEquals(GeoMath.elevationAngleDeg(eye, 1100.0, 0.1),
            TerrainPanorama.visiblePeaks(lowered, eye, listOf(peak)).single().angleDeg, 1e-9)
    }

    @Test
    fun coastalLandDoesNotBecomeSea() {
        val foot = PanoramaFoot.of(grid { _, _ -> 0.0 }, 5.6)
        assertEquals(0.1, foot.lower(2.0, 0.03), 1e-9)
        assertEquals(-1.0, foot.lower(-1.0, 0.03), 1e-9)
    }

    @Test
    fun ridgeInFrontNoLongerHidesTheView() {
        // 視点の北 50〜100 m に、目の高さより高い尾根がある。
        val original = grid { _, n -> if (n in 0.04..0.11) 1008.0 else 1000 - 200 * maxOf(0.0, n) }
        val eye = TerrainPanorama.eyeAltitude(1000.0)
        assertFalse(TerrainPanorama.isVisible(original, eye, 0.9, 0.0, 990.0))
        val before = original.heightAt(0.0, 0.075)
        val lowered = PanoramaFoot.lowered(original, eye)
        assertTrue(TerrainPanorama.isVisible(lowered, eye, 0.9, 0.0, 990.0))
        assertEquals(before, original.heightAt(0.0, 0.075), "もとの格子は変えない")
        for (km in listOf(0.2, 0.5)) assertEquals(original.heightAt(km, km), lowered.heightAt(km, km))
        assertSame(original.rings, lowered.rings)
    }

    @Test
    fun nearbyPeakLabelFollowsTheLoweredGround() {
        // 視点から 100 m の所にある山頂。札は下げた地面の高さに付ける。
        val eye = TerrainPanorama.eyeAltitude(1000.0)
        val lowered = PanoramaFoot.lowered(grid { e, n -> 1000 - 100 * hypot(e, n) }, eye)
        val peak = NearbyMountain(Mountain("near", "near", 0.0, 0.0, 1002.0), 0.1, 90.0)
        val angle = TerrainPanorama.visiblePeaks(lowered, eye, listOf(peak)).single().angleDeg
        assertEquals(GeoMath.elevationAngleDeg(eye, lowered.foot!!.targetM!!, 0.1), angle, 1e-9)
    }

    @Test
    fun labelDoesNotFloatWhenTheDataIsLowerThanTheSummit() {
        // 視点の北 100 m に、公表の標高より地形データが低い山頂がある。札と地面の差は、下げる前より広がらない。
        val eye = TerrainPanorama.eyeAltitude(1000.0)
        for (ground in listOf(1008.0, 1015.0, 1025.0, 1040.0)) {
            val original = grid { e, n -> 1000 + (ground - 1000) * maxOf(0.0, 1 - hypot(e, n - 0.1) / 0.1) }
            val lowered = PanoramaFoot.lowered(original, eye)
            for (gap in listOf(0.0, 10.0, 20.0)) {
                val summit = lowered.loweredSummitM(ground + gap, 0.1, 0.0)
                val floating = summit - lowered.heightAt(0.0, 0.1)
                assertTrue(floating in -1e-3..gap + 1e-3, "ground=$ground gap=$gap floating=$floating")
                val peak = NearbyMountain(Mountain("near", "near", 0.0, 0.0, ground + gap), 0.1, 0.0)
                assertEquals(GeoMath.elevationAngleDeg(eye, summit, 0.1),
                    TerrainPanorama.visiblePeaks(lowered, eye, listOf(peak)).single().angleDeg, 1e-9)
            }
            // 下げる範囲の外の山と、下げていない格子では変えない。
            assertEquals(1030.0, lowered.loweredSummitM(1030.0, 0.5, 0.0), 1e-9)
            assertEquals(1030.0, original.loweredSummitM(1030.0, 0.1, 0.0), 1e-9)
        }
    }
}

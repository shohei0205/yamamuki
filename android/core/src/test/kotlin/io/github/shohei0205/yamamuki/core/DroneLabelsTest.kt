// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DroneLabelsTest {
    /** 中心に高さ 2,000 m の円すいの山。[slope] は斜面の傾き。 */
    private fun cone(slope: Double = 1.0): DroneTerrain {
        val heights = FloatArray(201 * 201) { i -> max(500.0, 2000 - slope * hypot((i % 201 - 100) * 100.0, (100 - i / 201) * 100.0)).toFloat() }
        return DroneTerrain(listOf(PanoramaRing(10.0, 201)), listOf(heights))
    }

    @Test
    fun `手前の山に隠れた地点は見えない`() {
        val terrain = cone(slope = 0.15)
        val behind = DroneTerrain.Spot(0.0, 8000.0, terrain.groundM(0.0, 8000.0))
        val top = DroneTerrain.Spot(0.0, 0.0, 2000.0)
        fun camera(altitude: Double) = DroneCamera(0.0, -4000.0, altitude, headingDeg = 0.0, pitchDeg = 0.0, fovDeg = 60.0)
        assertFalse(terrain.isVisible(behind, camera(1700.0)))
        assertTrue(terrain.isVisible(behind, camera(6000.0)))
        assertTrue(terrain.isVisible(top, camera(1700.0)))
        assertEquals(2000.0, terrain.summit(50.0, -40.0).altitudeM, 5.0)
        assertTrue(terrain.reliefM(top) > 200)
    }

    @Test
    fun `隠れた山には札を出さず近い候補だけを調べる`() {
        fun mountain(id: String, north: Double): Mountain {
            val (lat, lon) = GeoMath.destination(36.0, 138.0, abs(north) / 1000, if (north < 0) 180.0 else 0.0)
            return Mountain(id, id, lat, lon, 1000.0)
        }
        val peaks = DronePeaks(listOf(mountain("中心", 0.0), mountain("裏", 6000.0), mountain("範囲の外", 30000.0)), cone(), 36.0, 138.0)
        assertEquals(setOf("中心", "裏"), peaks.peaks.map { it.mountain.id }.toSet())
        fun seen(altitude: Double): Map<String, Boolean> {
            val camera = DroneCamera(0.0, -6000.0, altitude, headingDeg = 0.0, pitchDeg = 0.0, fovDeg = 60.0)
            return peaks.spots(camera, 400.0, 800.0, altitude, DroneLabels(DroneLabels.Timing.LIVE))
                .associate { peaks.peaks[it.peak].mountain.id to it.visible }
        }
        assertEquals(mapOf("中心" to true, "裏" to false), seen(1700.0))
        assertEquals(mapOf("中心" to true, "裏" to true), seen(5000.0))
    }

    private fun c(id: String, x: Double, y: Double, priority: Double, visible: Boolean = true) =
        DroneLabels.Candidate(id, x, y, 60.0, 18.0, priority, visible)

    private fun DroneLabels.show(
        time: Double, vararg candidates: DroneLabels.Candidate, maxCount: Int = 3, avoid: List<PanoramaLabels.Area> = emptyList(),
    ): Map<String, DroneLabels.Shown> =
        update(time, candidates.toList(), 700.0, 400.0, maxCount, avoid).associateBy { candidates[it.index].id }

    @Test
    fun `札は山頂の真上に重ならずに出し点滅させない`() {
        val labels = DroneLabels()
        val corner = listOf(PanoramaLabels.Area(0.0, 340.0, 200.0, 400.0))
        // 上端に近い山(d)と、左下の札に隠れる山(e)は出さない。隣の山は 1 段上げる。
        val first = labels.show(0.0, c("a", 300.0, 200.0, 3.0), c("b", 330.0, 200.0, 2.0), c("d", 500.0, 15.0, 9.0), c("e", 100.0, 370.0, 9.0), avoid = corner)
        assertEquals(setOf("a", "b"), first.keys)
        assertEquals(DroneLabels.Shown(0, 190.0, 1.0), first["a"])
        assertTrue(first.getValue("b").bottom <= 200 - 10 - 18 - 5 + 1)
        // 順が少し入れ替わっても、札の位置は変えない。
        val second = labels.show(0.1, c("a", 300.0, 200.0, 3.0), c("b", 330.0, 200.0, 3.5), avoid = corner)
        assertEquals(190.0, second.getValue("a").bottom)
        assertEquals(first.getValue("b").bottom, second.getValue("b").bottom)
        // 山頂が画面の上端に寄って置けなくなった札は、薄くなって消え、戻ったらすぐに出し直す。
        var third = labels.show(0.2, c("a", 300.0, 20.0, 3.0), avoid = corner)
        assertEquals(0.75, third.getValue("a").alpha, 0.01)
        for (i in 3..8) third = labels.show(i / 10.0, c("a", 300.0, 20.0, 3.0), avoid = corner)
        assertTrue(third.isEmpty())
        labels.show(1.0, c("a", 300.0, 200.0, 3.0), avoid = corner)
        assertEquals(1, labels.show(1.1, c("a", 300.0, 200.0, 3.0), avoid = corner).size)
    }

    @Test
    fun `出したばかりの札は後から来た山に枠を譲らない`() {
        val labels = DroneLabels()
        fun shown(time: Double, vararg ids: Pair<String, Double>): Set<String> =
            labels.show(time, *ids.mapIndexed { i, (id, priority) -> c(id, 100.0 + 100 * i, 200.0, priority) }.toTypedArray(), maxCount = 2).keys
        assertEquals(setOf("a", "b"), shown(0.0, "a" to 3.0, "b" to 2.0))
        shown(0.5, "a" to 3.0, "b" to 2.0, "c" to 9.0)
        assertEquals(setOf("a", "b"), shown(3.0, "a" to 3.0, "b" to 2.0, "c" to 9.0))
        // 4 秒たったら、優先の低い札から譲る。
        shown(4.1, "a" to 3.0, "b" to 2.0, "c" to 9.0)
        assertEquals(setOf("a", "c"), shown(4.6, "a" to 3.0, "b" to 2.0, "c" to 9.0))
        // 譲った札は、枠が空いても、しばらく出し直さない。
        assertEquals(setOf("a"), shown(5.0, "a" to 3.0, "b" to 2.0))
        assertEquals(setOf("a", "b"), shown(9.0, "a" to 3.0, "b" to 2.0))
    }

    @Test
    fun `場所を譲る札が消えきってから新しい札を出す`() {
        val labels = DroneLabels()
        assertEquals(setOf("a"), labels.show(0.0, c("a", 300.0, 40.0, 1.0)).keys)
        for (i in 1..30) assertTrue(labels.show(i / 10.0, c("a", 300.0, 40.0, 1.0), c("b", 320.0, 40.0, 20.0)).size <= 1, "${i / 10.0} 秒")
        assertEquals(setOf("b"), labels.show(3.1, c("a", 300.0, 40.0, 1.0), c("b", 320.0, 40.0, 20.0)).keys)
    }

    @Test
    fun `まもなく画面から出る山の札は新しく出さない`() {
        val labels = DroneLabels()
        labels.show(0.0)
        // 左へ毎秒 200 で動くと、1 秒ほどで左端にかかる。
        for (i in 1..12) assertTrue(labels.show(i / 10.0, c("a", 440.0 - 20 * i, 200.0, 1.0)).isEmpty())
        // 止まれば出す。
        assertEquals(1, labels.show(1.3, c("a", 200.0, 200.0, 1.0)).size)
    }

    @Test
    fun `見え隠れする山の札は点滅しない`() {
        val labels = DroneLabels()
        fun shown(time: Double, visible: Boolean) = labels.show(time, c("a", 300.0, 200.0, 1.0, visible)).isNotEmpty()
        assertFalse(shown(0.0, false))
        // 続けて見えるまでは出さない。
        assertFalse(shown(0.1, true))
        assertFalse(shown(0.5, false))
        assertFalse(shown(0.6, true))
        assertFalse(shown(1.5, true))
        assertTrue(shown(1.7, true))
        // 少し隠れても残し、長く隠れたら消す。
        assertTrue(shown(3.0, false))
        assertTrue(shown(3.1, true))
        assertTrue(shown(4.5, false))
        assertTrue(labels.isShown("a"))
        for (i in 47..56) shown(i / 10.0, false)
        assertFalse(labels.isShown("a"))
        assertFalse(shown(5.7, false))
    }
}

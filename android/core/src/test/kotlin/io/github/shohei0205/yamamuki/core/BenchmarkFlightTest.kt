// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BenchmarkFlightTest {
    private val portrait = 0.46

    @Test
    fun `始まりは見ていた方位を向き終わりが始まりにつながる`() {
        val f = BenchmarkFlight(30.0) { _, _ -> 1000.0 }
        val start = f.camera(0.0, portrait)
        val end = f.camera(BenchmarkFlight.SECONDS - 1e-6, portrait)
        assertEquals(30.0, start.headingDeg, 0.01)
        assertEquals(BenchmarkFlight.FAR_M, hypot(start.east, start.north), 0.01)
        assertEquals(1000 + BenchmarkFlight.FAR_ABOVE_M, start.altitudeM, 0.01)
        assertEquals(start.east, end.east, 0.1)
        assertEquals(start.north, end.north, 0.1)
        assertEquals(0.0, Heading.delta(end.headingDeg, start.headingDeg), 0.01)
        assertEquals(f.camera(15.0, portrait).east, f.camera(75.0, portrait).east, 0.01)
        val near = f.camera(BenchmarkFlight.SECONDS / 2, portrait)
        assertEquals(BenchmarkFlight.NEAR_M, hypot(near.east, near.north), 0.01)
    }

    @Test
    fun `縦長でも横長でも中心と地平線を写す`() {
        val f = BenchmarkFlight(0.0) { _, _ -> 500.0 }
        for ((width, height) in listOf(400.0 to 870.0, 870.0 to 400.0)) {
            for (i in 0 until 120) {
                val c = f.camera(i / 2.0, width / height)
                val (x, y) = assertNotNull(c.project(0.0, 0.0, 500.0, width, height))
                assertEquals(width / 2, x, 0.5)
                assertTrue(y > height / 2 && y < height, "${i / 2.0} 秒")
                val halfHeight = Math.toDegrees(atan(tan(Math.toRadians(c.fovDeg / 2)) * height / width))
                assertTrue(-c.pitchDeg < halfHeight, "${i / 2.0} 秒")
            }
        }
    }

    @Test
    fun `まわりの山より高く飛び中心が隠れない`() {
        // 谷底の地点を、2 km 先から高さ 2,000 m の壁が囲む。
        fun ground(e: Double, n: Double) = if (hypot(e, n) < 2000) 1500.0 else 3500.0
        val f = BenchmarkFlight(0.0, ::ground)
        assertTrue(f.liftM > 0)
        for (i in 0 until 360) {
            val c = f.camera(i / 6.0, portrait)
            assertTrue(c.altitudeM - ground(c.east, c.north) >= BenchmarkFlight.CLEARANCE_M - 1)
            for (k in 4..10) {
                val s = k / 10.0
                assertTrue(1500 + (c.altitudeM - 1500) * s > ground(c.east * s, c.north * s))
            }
        }
        assertEquals(0.0, BenchmarkFlight(0.0) { _, _ -> 0.0 }.liftM)
    }

    @Test
    fun `どの向きへ回しても距離と高さを保ち山にぶつからない`() {
        // 北東だけに高い山がある。
        fun ground(e: Double, n: Double) = if (e > 1000 && n > 1000) 4000.0 else 1000.0
        val f = BenchmarkFlight(0.0, ::ground)
        for (time in listOf(0.0, 12.0, 30.0)) {
            val base = f.camera(time, portrait)
            for (turn in 0 until 360 step 5) {
                val c = f.camera(time, portrait, turn.toDouble())
                assertEquals(hypot(base.east, base.north), hypot(c.east, c.north), 0.01)
                assertEquals(base.altitudeM, c.altitudeM, 0.01)
                assertEquals(0.0, Heading.delta(Heading.normalize(base.headingDeg + turn), c.headingDeg), 0.01)
                assertTrue(c.altitudeM - ground(c.east, c.north) >= BenchmarkFlight.CLEARANCE_M - 1)
            }
        }
    }

    @Test
    fun `スワイプで飛行を止めて回り離すと滑って止まりタップで続ける`() {
        val p = BenchmarkPilot()
        p.advance(2.0)
        assertEquals(2.0, p.time)
        // 右へ幅の半分動かすと、画面に入る角度の半分だけ左を向く。
        p.drag(0.5, portrait)
        assertEquals(-BenchmarkFlight.fovDeg(portrait) / 2, p.turnDeg, 1e-9)
        val released = p.turnDeg
        p.release(-1.0, portrait)
        repeat(600) { p.advance(1 / 120.0) }
        assertEquals(2.0, p.time)
        assertEquals(released + BenchmarkFlight.fovDeg(portrait) * BenchmarkPilot.GLIDE_SECONDS, p.turnDeg, 0.2)
        val stopped = p.turnDeg
        p.advance(1.0)
        assertEquals(stopped, p.turnDeg)
        p.toggle()
        p.advance(1.0)
        assertEquals(3.0, p.time)
        assertEquals(stopped, p.turnDeg)
        p.toggle()
        p.advance(1.0)
        assertEquals(3.0, p.time)
    }

    @Test
    fun `段の境目が外側の点に載らなくてもすき間なく覆う`() {
        val rings = listOf(PanoramaRing(1.0, 21), PanoramaRing(3.0, 21))
        val t = DroneTerrain(rings, rings.map { r -> FloatArray(r.samples * r.samples) { 100f } })
        assertEquals(20 * 20 * 6, t.triangles(0).size)
        // 300 m おきの四角形のうち、半径 1 km に全体が入る 6 × 6 だけを除く。
        assertEquals((20 * 20 - 6 * 6) * 6, t.triangles(1).size)
    }

    @Test
    fun `段の端の高さを外側の段にそろえ標高の無い所は0mにする`() {
        val rings = listOf(PanoramaRing(2.0, 41), PanoramaRing(4.0, 41))
        val inner = FloatArray(41 * 41) { 500f }
        inner[20 * 41 + 20] = Float.NaN
        val t = DroneTerrain(rings, listOf(inner, FloatArray(41 * 41) { 100f }))
        val h = t.heights(0)
        assertEquals(100f, h[0])
        assertEquals(100f, h[20 * 41])
        assertEquals(300f, h[20 * 41 + 8], 0.01f)
        assertEquals(500f, h[20 * 41 + 17])
        assertEquals(0f, h[20 * 41 + 20])
        // 眺望で使う、もとの配列は変えない。
        assertEquals(500f, inner[0])
    }

    @Test
    fun `傾きは東と北へ上がる向きを正にする`() {
        val n = 11
        // 100 m おきに、東へ 20 m、北へ 10 m ずつ上がる面。
        val h = FloatArray(n * n) { 20f * (it % n) + 10f * (n - 1 - it / n) }
        val slopes = DroneTerrain(listOf(PanoramaRing(0.5, n)), listOf(h)).slopes(0)
        for (i in 0 until n * n) {
            assertTrue(abs(slopes[i * 2] - 0.2f) < 1e-4f)
            assertTrue(abs(slopes[i * 2 + 1] - 0.1f) < 1e-4f)
        }
    }

    @Test
    fun `計測の平均と下位1パーセントを出し始めの1秒と中断は数えない`() {
        val m = FrameMeter()
        assertNull(m.take())
        repeat(10) { m.add(0.1, 4.0) }
        m.addGpu(20.0)
        var s = assertNotNull(m.take())
        assertEquals(10.0, s.fps, 0.01)
        assertEquals(4.0, s.cpuMs, 0.01)
        assertEquals(20.0, assertNotNull(s.gpuPercent), 0.01)
        m.add(30.0, 1.0)
        repeat(200) { m.add(if (it % 50 == 0) 0.05 else 0.01, 2.0) }
        s = assertNotNull(m.take())
        assertEquals(200 / (196 * 0.01 + 4 * 0.05), s.averageFps, 0.5)
        assertEquals(20.0, s.lowFps, 0.1)
        assertEquals(50.0, s.worstMs, 0.01)
        assertNull(s.gpuMs)
        assertNull(s.gpuPercent)
        assertNull(m.take())
    }
}

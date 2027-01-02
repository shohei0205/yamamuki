// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

/**
 * 飛行ベンチマークのカメラの動き。眺望の地点(格子の中心)のまわりを、遠景が見える高い所から回り込みながら降りて近づき、
 * また高い所へ戻る。[SECONDS] 秒で 1 周し、終わりが始まりにつながるので、止めるまで繰り返せる。
 * [headingDeg] は、始まりにカメラが向く方位(°)。[groundM] は、中心から東・北へ何 m かの地点の標高(m)を返す。
 * iOS の BenchmarkFlight と同じ。
 */
class BenchmarkFlight(headingDeg: Double, groundM: (east: Double, north: Double) -> Double) {
    private val startDeg = headingDeg + 180

    /** 中心の地面の標高(m)。 */
    val centerM: Double = groundM(0.0, 0.0)

    /** まわりの山にぶつからず、中心が隠れないように、全体を持ち上げた高さ(m)。 */
    val liftM: Double

    init {
        var lift = 0.0
        // スワイプでどの向きへも回れるので、近さごとに全方位を調べる。
        for (step in 0..NEAR_STEPS) {
            for (bearing in 0 until 360) {
                val p = point(step / NEAR_STEPS.toDouble(), bearing.toDouble())
                for (k in 4..10) {
                    // カメラ(1)から中心(0)までの見通しのうち、中心寄りの 4 割は、地点そのものの山なので調べない。
                    val f = k / 10.0
                    val need = groundM(p.east * f, p.north * f) + CLEARANCE_M * f - (centerM + p.above * f)
                    lift = max(lift, need / f)
                }
            }
        }
        liftM = lift
    }

    private class Point(val east: Double, val north: Double, val above: Double)

    /** 近さ [near](0 が始まり、1 がいちばん近づいたとき)と、中心から見た方位 [bearingDeg](°)での、中心から東・北への距離と高さ(m)。 */
    private fun point(near: Double, bearingDeg: Double): Point {
        val radius = FAR_M + (NEAR_M - FAR_M) * near
        val bearing = Math.toRadians(bearingDeg)
        return Point(radius * sin(bearing), radius * cos(bearing), FAR_ABOVE_M + (NEAR_ABOVE_M - FAR_ABOVE_M) * near)
    }

    /** 始めてから [time] 秒のカメラ。[aspect] は画面の幅÷高さ、[turnDeg] は飛行の道筋から時計回りに回した角度(°)。 */
    fun camera(time: Double, aspect: Double, turnDeg: Double = 0.0): DroneCamera {
        val lap = time / SECONDS
        val t = lap - floor(lap)
        val p = point((1 - cos(2 * PI * t)) / 2, startDeg + 360 * t + turnDeg)
        val altitude = centerM + p.above + liftM
        val flat = hypot(p.east, p.north)
        val toCenter = Math.toDegrees(atan2(centerM - altitude - GeoMath.dropM(flat), flat))
        return DroneCamera(
            p.east, p.north, altitude,
            headingDeg = Heading.normalize(Math.toDegrees(atan2(-p.east, -p.north))),
            pitchDeg = max(toCenter + TILT_DEG, LOWEST_PITCH_DEG),
            fovDeg = fovDeg(aspect),
        )
    }

    companion object {
        /** 1 周の長さ(秒)。 */
        const val SECONDS = 60.0

        /** 近さを何段に分けて、山にぶつからないかを調べるか。 */
        private const val NEAR_STEPS = 20

        /** 中心からの水平の距離(m)と、中心の地面からの高さ(m)。始まりと、いちばん近づいたとき。 */
        internal const val FAR_M = 6000.0
        internal const val FAR_ABOVE_M = 3500.0
        internal const val NEAR_M = 1800.0
        internal const val NEAR_ABOVE_M = 600.0

        /** 地面とのあいだに必ずあける高さ(m)。 */
        internal const val CLEARANCE_M = 200.0

        /** 中心を画面の中央より下に写し、遠景を入れるために、中心より上を向く角度(°)。 */
        private const val TILT_DEG = 12.0

        /** 下を向く角度の上限(°)。高く飛ぶときも、地平線を画面に残す。 */
        private const val LOWEST_PITCH_DEG = -20.0

        /** 画面の短い辺に入る角度(°)。 */
        private const val SHORT_SIDE_FOV_DEG = 42.0

        /** 画面の幅に入る角度(°)。[aspect] は画面の幅÷高さ。 */
        fun fovDeg(aspect: Double): Double = 2 * Math.toDegrees(atan(tan(Math.toRadians(SHORT_SIDE_FOV_DEG / 2)) * max(1.0, aspect)))
    }
}

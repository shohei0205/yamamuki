// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * 飛行ベンチマーク([BenchmarkFlight])のカメラ。位置は、地形の中心から東・北へ何 m かと標高(m)。
 * [headingDeg] は真北から時計回りの方位、[pitchDeg] は水平から上向きの角度、[fovDeg] は画面の幅に入る角度(°)。
 * iOS の DroneCamera と同じ。
 */
data class DroneCamera(
    val east: Double,
    val north: Double,
    val altitudeM: Double,
    val headingDeg: Double,
    val pitchDeg: Double,
    val fovDeg: Double,
) {
    /** カメラの前・右・上の向き(東、北、上)。 */
    class Axes(val forward: DoubleArray, val right: DoubleArray, val up: DoubleArray)

    val axes: Axes
        get() {
            val h = Math.toRadians(headingDeg)
            val p = Math.toRadians(pitchDeg)
            return Axes(
                doubleArrayOf(sin(h) * cos(p), cos(h) * cos(p), sin(p)),
                doubleArrayOf(cos(h), -sin(h), 0.0),
                doubleArrayOf(-sin(h) * sin(p), -cos(h) * sin(p), cos(p)),
            )
        }

    /** 地点が写る画面の位置(左上が原点。単位は [width]・[height] と同じ)。カメラの後ろなら null。 */
    fun project(east: Double, north: Double, altitudeM: Double, width: Double, height: Double): Pair<Double, Double>? {
        val x = east - this.east
        val y = north - this.north
        val v = doubleArrayOf(x, y, altitudeM - this.altitudeM - (x * x + y * y) * DROP_PER_M2)
        fun along(axis: DoubleArray) = v[0] * axis[0] + v[1] * axis[1] + v[2] * axis[2]
        val a = axes
        val depth = along(a.forward)
        if (depth <= 1) return null
        val scale = width / 2 / tan(Math.toRadians(fovDeg / 2)) / depth
        return width / 2 + along(a.right) * scale to height / 2 - along(a.up) * scale
    }

    companion object {
        /** 距離(m)の 2 乗に掛けると、地球の丸みと光の屈折で下がって見える高さ(m)になる。眺望と同じ([GeoMath.dropM])。 */
        val DROP_PER_M2 = GeoMath.dropM(1.0)
    }
}

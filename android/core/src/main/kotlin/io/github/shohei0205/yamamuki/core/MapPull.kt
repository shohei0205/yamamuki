// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.hypot

/** 配信範囲を越えて引いた分。位置には反映せず、描画だけをずらす。単位は px。 */
data class MapPull(val x: Double = 0.0, val y: Double = 0.0) {
    fun shift(origin: PlanOffset, width: Double, height: Double): PlanOffset {
        val limit = minOf(width, height) * 0.2
        val length = hypot(x, y)
        if (length == 0.0) return origin
        val ratio = EdgePull(length).offset(limit) / length
        return PlanOffset(origin.x + x * ratio, origin.y + y * ratio)
    }

    fun returning(seconds: Double) = MapPull(
        EdgePull(x).returning(seconds, 0.0).distance,
        EdgePull(y).returning(seconds, 0.0).distance,
    )

    fun constrain(observer: MapCenter, from: MapCenter, target: MapCenter, scale: Double, heading: Double,
        coverage: PointCoverage?): Pair<MapCenter, MapPull> {
        if (coverage == null) return target to MapPull()
        // 逆向きに動かした分は、前回の伸びから先に差し引く。
        val point = PanGeometry.pan(observer, target, x, y, scale, heading)
        val center = coverage.bounded(from, point, scroll = true)
        if (center == point) return center to MapPull()
        val wanted = PanGeometry.observerOffset(observer, point, heading)
        val actual = PanGeometry.observerOffset(observer, center, heading)
        return center to MapPull((wanted.x - actual.x) * scale, (actual.y - wanted.y) * scale)
    }
}

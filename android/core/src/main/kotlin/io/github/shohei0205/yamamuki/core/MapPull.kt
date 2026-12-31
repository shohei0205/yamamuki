// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.hypot

/** 配信範囲を越えて引いた分。位置には反映せず、描画だけをずらす。単位は px。 */
data class MapPull(val x: Double = 0.0, val y: Double = 0.0) {
    fun shift(origin: PlanOffset, limit: Double): PlanOffset {
        val length = hypot(x, y)
        if (length == 0.0) return origin
        val ratio = EdgePull(length).offset(limit) / length
        return PlanOffset(origin.x + x * ratio, origin.y + y * ratio)
    }

    fun returning(seconds: Double) = MapPull(
        EdgePull(x).returning(seconds, 0.0).distance,
        EdgePull(y).returning(seconds, 0.0).distance,
    )

    fun constrain(observer: MapCenter, from: MapCenter, target: MapCenter, scale: Double, heading: Double): Pair<MapCenter, MapPull> {
        // 逆向きに動かした分は、前回の伸びから先に差し引く。
        val point = PanGeometry.pan(observer, target, x, y, scale, heading)
        val center = bounded(from, point)
        if (center == point) return center to MapPull()
        val wanted = PanGeometry.observerOffset(observer, point, heading)
        val actual = PanGeometry.observerOffset(observer, center, heading)
        return center to MapPull((wanted.x - actual.x) * scale, (actual.y - wanted.y) * scale)
    }

    companion object {
        // 経度、緯度の順に移動できる区間を求め、境界に沿う動きは残す。
        internal fun bounded(from: MapCenter, point: MapCenter): MapCenter {
            val area = PeakData.COVERAGE
            // 圏外の現在地から操作し始めたときは、配信範囲に入るまで位置を飛ばさない。
            if (!area.contains(from.latitude, from.longitude) ||
                PeakData.outsideCoverage(Tile.of(from.latitude, from.longitude))) return point
            var lon = point.longitude.coerceIn(area.west, area.east)
            var lat = point.latitude.coerceIn(area.south, area.north)
            // 除外タイルは西端と南端を含むので、その手前で止める。
            for (box in PeakData.FOREIGN_AREAS) {
                if (from.latitude < box.south || from.latitude >= box.north) continue
                lon = if (from.longitude < box.west) minOf(lon, box.west - 1e-9) else maxOf(lon, box.east)
            }
            for (box in PeakData.FOREIGN_AREAS) {
                if (lon < box.west || lon >= box.east) continue
                lat = if (from.latitude < box.south) minOf(lat, box.south - 1e-9) else maxOf(lat, box.north)
            }
            return MapCenter(lat, lon)
        }
    }
}

// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 日本周辺の配信対象外の陸地。Natural Earth の海岸線から作った緯度ごとの経度区間。 */
object PeakCoverage {
    private const val UNITS = 50.0
    private val rows by lazy {
        val stream = PeakCoverage::class.java.getResourceAsStream("/peak-land.txt") ?: return@lazy emptyMap()
        stream.bufferedReader().useLines { lines ->
            lines.map { line -> line.split(' ').map(String::toInt).toIntArray() }.associateBy { it[0] }
        }
    }

    /** 地図の四辺を緯度経度に戻し、各緯度で画面と陸地の経度区間が重なるか調べる。 */
    fun showsUnservedLand(
        observer: MapCenter, viewport: MapCenter, heading: Double, rangeKm: Double,
        width: Double, height: Double, originBottom: Double,
    ): Boolean {
        val scale = (height - DialGeometry.chartInsetFor(originBottom)) / rangeKm
        if (width <= 0 || scale <= 0 || !scale.isFinite() || !heading.isFinite()) return false
        val offset = PanGeometry.observerOffset(observer, viewport, heading)
        val half = width / (2 * scale)
        val top = (height - originBottom - DialGeometry.HEADER_HEIGHT_DP - DialGeometry.TAPE_HEIGHT_DP) / scale
        val bottom = -originBottom / scale
        // 広域での地図の曲がりに合わせ、辺を約 60 km ごとに分ける。
        val steps = ceil(max(2 * half, top - bottom) / 60).toInt().coerceIn(1, 48)
        val points = ArrayList<MapCenter>(4 * steps)
        fun point(x: Double, y: Double) {
            points.add(PanGeometry.drag(observer, offset.x - x, y - offset.y, 1.0, heading))
        }
        for (i in 0 until steps) point(-half + 2 * half * i / steps, top)
        for (i in 0 until steps) point(half, top - (top - bottom) * i / steps)
        for (i in 0 until steps) point(half - 2 * half * i / steps, bottom)
        for (i in 0 until steps) point(-half, bottom + (top - bottom) * i / steps)

        val first = floor(points.minOf { it.latitude } * UNITS).toInt()
        val last = floor(points.maxOf { it.latitude } * UNITS).toInt()
        val west = DoubleArray(last - first + 1) { Double.POSITIVE_INFINITY }
        val east = DoubleArray(west.size) { Double.NEGATIVE_INFINITY }
        var a = points.last()
        for (b in points) {
            val y0 = a.latitude * UNITS
            val y1 = b.latitude * UNITS
            val x0 = a.longitude * UNITS
            val x1 = b.longitude * UNITS
            if (kotlin.math.abs(x1 - x0) > 180 * UNITS) return false
            val slope = if (y0 == y1) 0.0 else (x1 - x0) / (y1 - y0)
            val low = min(y0, y1)
            val high = max(y0, y1)
            for (row in floor(low).toInt()..floor(high).toInt()) {
                val x = x0 + (max(low, row.toDouble()) - y0) * slope
                val z = if (low == high) x1 else x0 + (min(high, row + 1.0) - y0) * slope
                val i = row - first
                west[i] = min(west[i], min(x, z))
                east[i] = max(east[i], max(x, z))
            }
            a = b
        }
        for (i in west.indices) {
            val spans = rows[first + i] ?: continue
            for (j in 1 until spans.size step 2) {
                if (spans[j] < east[i] && spans[j + 1] > west[i]) return true
            }
        }
        return false
    }
}

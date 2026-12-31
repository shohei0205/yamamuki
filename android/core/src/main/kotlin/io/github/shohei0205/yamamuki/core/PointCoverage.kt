// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor

/** 地点データ本体の提供範囲。重ならない多角形と穴を、辺を横切る回数の偶奇で扱う。 */
class PointCoverage private constructor(private val polygons: List<List<List<MapCenter>>>) {
    private val rings = polygons.flatten()

    private val scrollRings by lazy { listOf(roundedHull(rings.flatten())) }

    companion object {
        /** 地点 JSON に図形がないときだけ、地理院版の 2026 年 12 月 11 日の提供範囲を使う。 */
        val fallback: PointCoverage by lazy {
            val stream = checkNotNull(PointCoverage::class.java.getResourceAsStream("/gsi-coverage.geojson"))
            stream.bufferedReader().use { decode(it.readText()) }
        }

        // 全領域の凸包を作り、元の領域を削らずに角を丸めるため、外側に約 20 km の円を沿わせる。
        private fun roundedHull(points: List<MapCenter>): List<MapCenter> {
            val sorted = points.distinct().sortedWith(compareBy({ it.longitude }, { it.latitude }))
            fun half(order: List<MapCenter>): List<MapCenter> {
                val chain = mutableListOf<MapCenter>()
                for (p in order) {
                    while (chain.size >= 2) {
                        val a = chain[chain.lastIndex - 1]
                        val b = chain.last()
                        if ((b.longitude - a.longitude) * (p.latitude - a.latitude) >
                            (b.latitude - a.latitude) * (p.longitude - a.longitude)) break
                        chain.removeAt(chain.lastIndex)
                    }
                    chain.add(p)
                }
                return chain.dropLast(1)
            }
            val hull = half(sorted) + half(sorted.asReversed())
            val mid = (hull.minOf { it.latitude } + hull.maxOf { it.latitude }) / 2
            val scale = cos(Math.toRadians(mid)).coerceAtLeast(0.01)
            val radius = 20.0 / 111.2
            fun normal(a: MapCenter, b: MapCenter) =
                atan2((a.longitude - b.longitude) * scale, b.latitude - a.latitude)
            val ring = mutableListOf<MapCenter>()
            for (i in hull.indices) {
                val p = hull[i]
                val start = normal(hull[(i + hull.size - 1) % hull.size], p)
                val end = normal(p, hull[(i + 1) % hull.size])
                val turn = (end - start + 2 * PI) % (2 * PI)
                val steps = ceil(Math.toDegrees(turn)).toInt().coerceAtLeast(1)
                for (j in 0..steps) {
                    val angle = start + turn * j / steps
                    val vertex = MapCenter(p.latitude + radius * sin(angle), p.longitude + radius * cos(angle) / scale)
                    if (ring.lastOrNull() != vertex) ring.add(vertex)
                }
            }
            ring.add(ring.first())
            return ring
        }

        private fun invalid(): Nothing = throw PeakDataException("地点データの提供範囲が不正です")

        internal fun read(root: Any?): PointCoverage? {
            val metadata = (root as? Map<*, *>)?.get("metadata") as? Map<*, *> ?: return null
            val coverage = metadata["coverage"] as? Map<*, *> ?: return null
            if ("geometry" !in coverage) return null
            return parse(coverage["geometry"])
        }

        fun decode(json: String): PointCoverage = parse(SimpleJson.parse(json))

        private fun parse(value: Any?): PointCoverage {
            val geometry = value as? Map<*, *> ?: invalid()
            fun array(v: Any?) = (v as? List<*>)?.takeIf { it.isNotEmpty() } ?: invalid()
            val coordinates = array(geometry["coordinates"])
            val polygons = when (geometry["type"]) {
                "Polygon" -> listOf(coordinates)
                "MultiPolygon" -> coordinates.map { array(it) }
                else -> invalid()
            }
            fun ringPoints(ring: Any?): List<MapCenter> {
                val points = array(ring).map {
                    val pair = array(it)
                    if (pair.size != 2) invalid()
                    val x = (pair[0] as? Number)?.toDouble() ?: invalid()
                    val y = (pair[1] as? Number)?.toDouble() ?: invalid()
                    if (x !in -180.0..180.0 || y !in -90.0..90.0) invalid()
                    MapCenter(y, x)
                }
                if (points.size < 4 || points.first() != points.last()) invalid()
                var area = 0.0
                for (j in 1..points.lastIndex) {
                    val a = points[j - 1]
                    val b = points[j]
                    if (abs(a.longitude - b.longitude) > 180 || a == b) invalid()
                    area += (a.longitude - b.longitude) * (a.latitude + b.latitude)
                }
                if (area == 0.0) invalid()
                return points
            }
            return PointCoverage(polygons.map { it.map(::ringPoints) })
        }
    }

    // 保存時は多角形が 1 つのときも同じ形式にそろえる。
    fun encode(): String = polygons.joinToString(prefix = """{"type":"MultiPolygon","coordinates":[""", postfix = "]}") { polygon ->
        polygon.joinToString(prefix = "[", postfix = "]") { ring ->
            ring.joinToString(prefix = "[", postfix = "]") { "[${it.longitude},${it.latitude}]" }
        }
    }

    private inline fun edges(paths: List<List<MapCenter>> = rings, visit: (MapCenter, MapCenter) -> Unit) {
        for (ring in paths) for (i in 1..ring.lastIndex) visit(ring[i - 1], ring[i])
    }

    fun contains(point: MapCenter, scroll: Boolean = false): Boolean {
        var inside = false
        val x = point.longitude
        val y = point.latitude
        edges(if (scroll) scrollRings else rings) { a, b ->
            if (y < minOf(a.latitude, b.latitude) - 1e-10 || y > maxOf(a.latitude, b.latitude) + 1e-10) return@edges
            val dx = b.longitude - a.longitude
            val dy = b.latitude - a.latitude
            val cross = dx * (y - a.latitude) - dy * (x - a.longitude)
            if (abs(cross) <= 1e-10 * (abs(dx) + abs(dy)) &&
                x >= minOf(a.longitude, b.longitude) - 1e-10 && x <= maxOf(a.longitude, b.longitude) + 1e-10) return true
            if ((a.latitude > y) != (b.latitude > y) && (cross > 0) == (dy > 0)) inside = !inside
        }
        return inside
    }

    /** 境界に沿って動けるように、緯度による東西の距離の違いを補正して最寄りの辺に下ろす。 */
    fun bounded(from: MapCenter, point: MapCenter, scroll: Boolean = false): MapCenter {
        if (contains(point, scroll) || !contains(from, scroll)) return point
        val scale = cos(Math.toRadians(point.latitude))
        var best = Double.POSITIVE_INFINITY
        var result = from
        edges(if (scroll) scrollRings else rings) { a, b ->
            val dx = (b.longitude - a.longitude) * scale
            val dy = b.latitude - a.latitude
            val x = (point.longitude - a.longitude) * scale
            val y = point.latitude - a.latitude
            val t = ((x * dx + y * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            val distance = (x - t * dx) * (x - t * dx) + (y - t * dy) * (y - t * dy)
            if (distance < best) {
                best = distance
                result = MapCenter(a.latitude + t * dy, a.longitude + t * (b.longitude - a.longitude))
            }
        }
        return result
    }

    /** 各行で辺が通る区画を拾い、行の中央で外周と穴を横切る順に内側を埋める。 */
    val tiles: Set<Tile> by lazy {
        val result = mutableSetOf<Tile>()
        val crossings = mutableMapOf<Int, MutableList<Double>>()
        fun index(v: Double) = floor(v / Tile.SIZE_DEG).toInt()
        fun span(row: Int, x: Double, z: Double) {
            for (col in index(minOf(x, z))..index(maxOf(x, z))) result.add(Tile(row, col))
        }
        edges { a, b ->
            val low = if (a.latitude <= b.latitude) a else b
            val high = if (low === a) b else a
            if (low.latitude == high.latitude) {
                span(index(low.latitude), low.longitude, high.longitude)
            } else {
                val slope = (high.longitude - low.longitude) / (high.latitude - low.latitude)
                fun x(y: Double) = low.longitude + (y - low.latitude) * slope
                for (row in index(low.latitude)..index(high.latitude)) {
                    val south = row * Tile.SIZE_DEG
                    val mid = south + Tile.SIZE_DEG / 2
                    span(row, x(maxOf(south, low.latitude)), x(minOf(south + Tile.SIZE_DEG, high.latitude)))
                    if (mid >= low.latitude && mid < high.latitude) crossings.getOrPut(row) { mutableListOf() }.add(x(mid))
                }
            }
        }
        for ((row, xs) in crossings) {
            xs.sort()
            for (j in 1 until xs.size step 2) span(row, xs[j - 1], xs[j])
        }
        result
    }

    fun ignoresMissing(latitude: Double, longitude: Double): (Tile) -> Boolean =
        if (contains(MapCenter(latitude, longitude))) ({ it !in tiles }) else ({ false })
}

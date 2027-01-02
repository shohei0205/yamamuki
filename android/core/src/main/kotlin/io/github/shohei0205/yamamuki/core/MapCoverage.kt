// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.cos
import kotlin.math.sin

/** 先読みの範囲を除き、画面内で地図と下地のどちらが見えるかを判定する。 */
class MapCoverage(tiles: Map<SurfaceTile, SurfaceRaster.TileMesh>) {
    enum class Sources { NONE, MAP, SURFACE, BOTH }

    enum class Visible {
        NONE, PARTIAL, FULL;

        // 地表が隠れた直後も、出典を残す間は地図と同じ行にまとめる。
        fun sources(includeSurface: Boolean): Sources = when {
            this == NONE -> if (includeSurface) Sources.SURFACE else Sources.NONE
            includeSurface -> Sources.BOTH
            else -> Sources.MAP
        }
    }

    // タイルが届いたときだけ外周と穴の縁を拾う。隣り合うタイルの共通辺は数えない。
    private class Edge(val x: Double, val y: Double, val u: Double, val v: Double)
    private val edges = buildList {
        for ((tile, mesh) in tiles) {
            val n = mesh.divisions
            val p = mesh.vertices
            fun side(dx: Int, dy: Int, first: Int, step: Int) {
                if (SurfaceTile(tile.z, tile.x + dx, tile.y + dy) in tiles) return
                for (j in 0 until n) {
                    val a = 2 * (first + j * step)
                    val b = a + 2 * step
                    add(Edge(p[a].toDouble(), p[a + 1].toDouble(), p[b].toDouble(), p[b + 1].toDouble()))
                }
            }
            side(0, -1, 0, 1)
            side(0, 1, n * (n + 1), 1)
            side(-1, 0, 0, n + 1)
            side(1, 0, n, n + 1)
        }
    }

    fun visible(
        frame: SurfaceFrame, observer: MapCenter, center: MapCenter, heading: Double,
        width: Double, height: Double, originX: Double, originY: Double, pixelsPerKm: Double,
    ): Visible {
        if (width <= 0 || height <= 0 || pixelsPerKm <= 0) return Visible.NONE
        val angle = PanGeometry.imageHeading(observer, center, frame.projectionCenter, heading)
        val offset = DialGeometry.project(
            GeoMath.distanceKm(frame.projectionCenter.latitude, frame.projectionCenter.longitude, center.latitude, center.longitude),
            GeoMath.bearingDeg(frame.projectionCenter.latitude, frame.projectionCenter.longitude, center.latitude, center.longitude), angle,
        )
        val ox = originX - offset.x * pixelsPerKm
        val oy = originY + offset.y * pixelsPerKm
        val c = cos(Math.toRadians(angle)) * pixelsPerKm
        val s = sin(Math.toRadians(angle)) * pixelsPerKm
        var inside = false
        for (e in edges) {
            val x = ox + e.x * c + e.y * s
            val y = oy + e.y * c - e.x * s
            val u = ox + e.u * c + e.v * s
            val v = oy + e.v * c - e.u * s
            if (maxOf(y, v) <= 0 || minOf(y, v) >= height) continue
            // 辺を画面の上下で切り、左右の間に入れば地図と下地が両方見える。
            fun at(h: Double) = x + (u - x) * ((h - y) / (v - y)).coerceIn(0.0, 1.0)
            val left = if (y == v) x else at(0.0)
            val right = if (y == v) u else at(height)
            if (maxOf(left, right) > 0 && minOf(left, right) < width) return Visible.PARTIAL
            // 画面に縁がなければ、中心から右向きに縁を奇数回横切るときだけ全面が地図。
            if ((y > height / 2) != (v > height / 2) && at(height / 2) > width / 2) inside = !inside
        }
        return if (inside) Visible.FULL else Visible.NONE
    }
}

// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 平面の点の Delaunay 三角形分割。地形の補間([TerrainSurface])の準備に使う。
 *
 * Delaunator(https://github.com/mapbox/delaunator)の掃引法を移した。元のライセンスは次のとおり。
 *
 * ISC License
 *
 * Copyright (c) 2021, Mapbox
 *
 * Permission to use, copy, modify, and/or distribute this software for any purpose
 * with or without fee is hereby granted, provided that the above copyright notice
 * and this permission notice appear in all copies.
 *
 * THE SOFTWARE IS PROVIDED "AS IS" AND ISC DISCLAIMS ALL WARRANTIES WITH REGARD TO
 * THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS.
 * IN NO EVENT SHALL ISC BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL
 * DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS,
 * WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
 * OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
 *
 * [triangles] は三角形ごとの 3 点の番号、[halfedges] は各辺(三角形 t の k 番目の辺は t*3+k、点 k から点 k+1 へ)の
 * 反対向きの辺の番号(凸包の辺は -1)。すべての点が一直線なら三角形は 0 個。
 * ほぼ同じ位置の点(差が 2^-52 以下)は 2 つ目以降を使わない。
 */
internal class TerrainDelaunay(private val xs: DoubleArray, private val ys: DoubleArray) {
    val triangles: IntArray
    val halfedges: IntArray

    private val n = xs.size
    private val hashSize = max(ceil(sqrt(n.toDouble())).toInt(), 1)
    private val hullPrev = IntArray(n)
    private val hullNext = IntArray(n)
    private val hullTri = IntArray(n)
    private val hullHash = IntArray(hashSize) { -1 }
    private var hullStart = 0
    private var cx = 0.0
    private var cy = 0.0
    private val trianglesBuffer = IntArray(max(2 * n - 5, 0) * 3)
    private val halfedgesBuffer = IntArray(max(2 * n - 5, 0) * 3)
    private var trianglesLen = 0
    private var edgeStack = IntArray(512)

    init {
        build()
        triangles = trianglesBuffer.copyOf(trianglesLen)
        halfedges = halfedgesBuffer.copyOf(trianglesLen)
    }

    private fun build() {
        if (n < 3) return
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        val ids = IntArray(n) { it }
        for (i in 0 until n) {
            minX = min(minX, xs[i])
            minY = min(minY, ys[i])
            maxX = max(maxX, xs[i])
            maxY = max(maxY, ys[i])
        }
        val centerX = (minX + maxX) / 2
        val centerY = (minY + maxY) / 2

        // 中心に最も近い点、その点に最も近い点、外接円が最も小さくなる 3 点目で最初の三角形を作る。
        var i0 = 0
        var minDist = Double.POSITIVE_INFINITY
        for (i in 0 until n) {
            val d = dist(centerX, centerY, xs[i], ys[i])
            if (d < minDist) {
                i0 = i
                minDist = d
            }
        }
        var i1 = 0
        minDist = Double.POSITIVE_INFINITY
        for (i in 0 until n) {
            if (i == i0) continue
            val d = dist(xs[i0], ys[i0], xs[i], ys[i])
            if (d < minDist && d > 0) {
                i1 = i
                minDist = d
            }
        }
        var i2 = 0
        var minRadius = Double.POSITIVE_INFINITY
        for (i in 0 until n) {
            if (i == i0 || i == i1) continue
            val r = circumradius(xs[i0], ys[i0], xs[i1], ys[i1], xs[i], ys[i])
            if (r < minRadius) {
                i2 = i
                minRadius = r
            }
        }
        if (minRadius == Double.POSITIVE_INFINITY) return // 一直線
        if (orient(xs[i0], ys[i0], xs[i1], ys[i1], xs[i2], ys[i2])) {
            val t = i1
            i1 = i2
            i2 = t
        }
        circumcenter(xs[i0], ys[i0], xs[i1], ys[i1], xs[i2], ys[i2]).let { (x, y) ->
            cx = x
            cy = y
        }
        val dists = DoubleArray(n) { dist(xs[it], ys[it], cx, cy) }
        quicksort(ids, dists, 0, n - 1)

        hullStart = i0
        hullNext[i0] = i1
        hullPrev[i2] = i1
        hullNext[i1] = i2
        hullPrev[i0] = i2
        hullNext[i2] = i0
        hullPrev[i1] = i0
        hullTri[i0] = 0
        hullTri[i1] = 1
        hullTri[i2] = 2
        hullHash[hashKey(xs[i0], ys[i0])] = i0
        hullHash[hashKey(xs[i1], ys[i1])] = i1
        hullHash[hashKey(xs[i2], ys[i2])] = i2
        addTriangle(i0, i1, i2, -1, -1, -1)

        var xp = 0.0
        var yp = 0.0
        for (k in 0 until n) {
            val i = ids[k]
            val x = xs[i]
            val y = ys[i]
            if (k > 0 && abs(x - xp) <= EPSILON && abs(y - yp) <= EPSILON) continue
            xp = x
            yp = y
            if (i == i0 || i == i1 || i == i2) continue

            // 凸包のうち、この点から見える辺を探す。
            var start = 0
            val key = hashKey(x, y)
            for (j in 0 until hashSize) {
                start = hullHash[(key + j) % hashSize]
                if (start != -1 && start != hullNext[start]) break
            }
            start = hullPrev[start]
            var e = start
            var q = hullNext[e]
            while (!orient(x, y, xs[e], ys[e], xs[q], ys[q])) {
                e = q
                if (e == start) {
                    e = -1
                    break
                }
                q = hullNext[e]
            }
            if (e == -1) continue // ほぼ同じ位置の点

            var t = addTriangle(e, i, hullNext[e], -1, -1, hullTri[e])
            hullTri[i] = legalize(t + 2)
            hullTri[e] = t

            // 前向きに見える辺を三角形で埋める。
            var nn = hullNext[e]
            q = hullNext[nn]
            while (orient(x, y, xs[nn], ys[nn], xs[q], ys[q])) {
                t = addTriangle(nn, i, q, hullTri[i], -1, hullTri[nn])
                hullTri[i] = legalize(t + 2)
                hullNext[nn] = nn // 凸包から外した印
                nn = q
                q = hullNext[nn]
            }
            // 後ろ向きにも埋める。
            if (e == start) {
                q = hullPrev[e]
                while (orient(x, y, xs[q], ys[q], xs[e], ys[e])) {
                    t = addTriangle(q, i, e, -1, hullTri[e], hullTri[q])
                    legalize(t + 2)
                    hullTri[q] = t
                    hullNext[e] = e
                    e = q
                    q = hullPrev[e]
                }
            }
            hullStart = e
            hullPrev[i] = e
            hullNext[e] = i
            hullPrev[nn] = i
            hullNext[i] = nn
            hullHash[hashKey(x, y)] = i
            hullHash[hashKey(xs[e], ys[e])] = e
        }
    }

    // 中心と同じ位置の点は角度が NaN になり、toInt() で 0 番になる。
    private fun hashKey(x: Double, y: Double): Int =
        floor(pseudoAngle(x - cx, y - cy) * hashSize).toInt() % hashSize

    /** 辺 [start] から、空円の条件を満たさない辺を入れ替えていく。最後に入れ替えた三角形の辺を返す。 */
    private fun legalize(start: Int): Int {
        var a = start
        var i = 0
        var ar: Int
        while (true) {
            val b = halfedgesBuffer[a]
            val a0 = a - a % 3
            ar = a0 + (a + 2) % 3
            if (b == -1) {
                if (i == 0) break
                a = edgeStack[--i]
                continue
            }
            val b0 = b - b % 3
            val al = a0 + (a + 1) % 3
            val bl = b0 + (b + 2) % 3
            val p0 = trianglesBuffer[ar]
            val pr = trianglesBuffer[a]
            val pl = trianglesBuffer[al]
            val p1 = trianglesBuffer[bl]
            if (inCircle(xs[p0], ys[p0], xs[pr], ys[pr], xs[pl], ys[pl], xs[p1], ys[p1])) {
                trianglesBuffer[a] = p1
                trianglesBuffer[b] = p0
                val hbl = halfedgesBuffer[bl]
                if (hbl == -1) {
                    // 凸包の反対側の辺を入れ替えたときは、凸包から三角形への参照を直す。
                    var e = hullStart
                    do {
                        if (hullTri[e] == bl) {
                            hullTri[e] = a
                            break
                        }
                        e = hullPrev[e]
                    } while (e != hullStart)
                }
                link(a, hbl)
                link(b, halfedgesBuffer[ar])
                link(ar, bl)
                val br = b0 + (b + 1) % 3
                if (i == edgeStack.size) edgeStack = edgeStack.copyOf(edgeStack.size * 2)
                edgeStack[i++] = br
            } else {
                if (i == 0) break
                a = edgeStack[--i]
            }
        }
        return ar
    }

    private fun link(a: Int, b: Int) {
        halfedgesBuffer[a] = b
        if (b != -1) halfedgesBuffer[b] = a
    }

    private fun addTriangle(i0: Int, i1: Int, i2: Int, a: Int, b: Int, c: Int): Int {
        val t = trianglesLen
        trianglesBuffer[t] = i0
        trianglesBuffer[t + 1] = i1
        trianglesBuffer[t + 2] = i2
        link(t, a)
        link(t + 1, b)
        link(t + 2, c)
        trianglesLen += 3
        return t
    }

    private companion object {
        val EPSILON = Math.ulp(1.0)

        fun dist(ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = ax - bx
            val dy = ay - by
            return dx * dx + dy * dy
        }

        /** 辺の向きで並べるための、角度と同じ順になる値(0〜1)。 */
        fun pseudoAngle(dx: Double, dy: Double): Double {
            val p = dx / (abs(dx) + abs(dy))
            return (if (dy > 0) 3 - p else 1 + p) / 4
        }

        fun orient(px: Double, py: Double, qx: Double, qy: Double, rx: Double, ry: Double) =
            (qy - py) * (rx - qx) - (qx - px) * (ry - qy) < 0

        fun inCircle(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, px: Double, py: Double): Boolean {
            val dx = ax - px
            val dy = ay - py
            val ex = bx - px
            val ey = by - py
            val fx = cx - px
            val fy = cy - py
            val ap = dx * dx + dy * dy
            val bp = ex * ex + ey * ey
            val cp = fx * fx + fy * fy
            return dx * (ey * cp - bp * fy) - dy * (ex * cp - bp * fx) + ap * (ex * fy - ey * fx) < 0
        }

        fun circumradius(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double {
            val dx = bx - ax
            val dy = by - ay
            val ex = cx - ax
            val ey = cy - ay
            val bl = dx * dx + dy * dy
            val cl = ex * ex + ey * ey
            val d = 0.5 / (dx * ey - dy * ex)
            val x = (ey * bl - dy * cl) * d
            val y = (dx * cl - ex * bl) * d
            val r = x * x + y * y
            return if (r.isNaN()) Double.POSITIVE_INFINITY else r
        }

        fun circumcenter(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Pair<Double, Double> {
            val dx = bx - ax
            val dy = by - ay
            val ex = cx - ax
            val ey = cy - ay
            val bl = dx * dx + dy * dy
            val cl = ex * ex + ey * ey
            val d = 0.5 / (dx * ey - dy * ex)
            return (ax + (ey * bl - dy * cl) * d) to (ay + (dx * cl - ex * bl) * d)
        }

        /** [dists] の小さい順に [ids] を並べる。 */
        fun quicksort(ids: IntArray, dists: DoubleArray, left: Int, right: Int) {
            if (right - left <= 20) {
                for (i in left + 1..right) {
                    val temp = ids[i]
                    val tempDist = dists[temp]
                    var j = i - 1
                    while (j >= left && dists[ids[j]] > tempDist) {
                        ids[j + 1] = ids[j]
                        j--
                    }
                    ids[j + 1] = temp
                }
                return
            }
            val median = (left + right) shr 1
            var i = left + 1
            var j = right
            swap(ids, median, i)
            if (dists[ids[left]] > dists[ids[right]]) swap(ids, left, right)
            if (dists[ids[i]] > dists[ids[right]]) swap(ids, i, right)
            if (dists[ids[left]] > dists[ids[i]]) swap(ids, left, i)
            val temp = ids[i]
            val tempDist = dists[temp]
            while (true) {
                do i++ while (dists[ids[i]] < tempDist)
                do j-- while (dists[ids[j]] > tempDist)
                if (j < i) break
                swap(ids, i, j)
            }
            ids[left + 1] = ids[j]
            ids[j] = temp
            if (right - i + 1 >= j - left) {
                quicksort(ids, dists, i, right)
                quicksort(ids, dists, left, j - 1)
            } else {
                quicksort(ids, dists, left, j - 1)
                quicksort(ids, dists, i, right)
            }
        }

        fun swap(a: IntArray, i: Int, j: Int) {
            val t = a[i]
            a[i] = a[j]
            a[j] = t
        }
    }
}

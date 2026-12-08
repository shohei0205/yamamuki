// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 平面の点の Delaunay 三角形分割。地形の補間(`TerrainSurface`)の準備に使う。
///
/// Delaunator(https://github.com/mapbox/delaunator)の掃引法を移した。元のライセンスは次のとおり。
///
/// ISC License
///
/// Copyright (c) 2021, Mapbox
///
/// Permission to use, copy, modify, and/or distribute this software for any purpose
/// with or without fee is hereby granted, provided that the above copyright notice
/// and this permission notice appear in all copies.
///
/// THE SOFTWARE IS PROVIDED "AS IS" AND ISC DISCLAIMS ALL WARRANTIES WITH REGARD TO
/// THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS.
/// IN NO EVENT SHALL ISC BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL
/// DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS,
/// WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
/// OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
///
/// `triangles` は三角形ごとの 3 点の番号、`halfedges` は各辺(三角形 t の k 番目の辺は t*3+k、点 k から点 k+1 へ)の
/// 反対向きの辺の番号(凸包の辺は -1)。すべての点が一直線なら三角形は 0 個。
/// ほぼ同じ位置の点(差が 2^-52 以下)は 2 つ目以降を使わない。
/// Android 版の core の TerrainDelaunay と同じ処理。
struct TerrainDelaunay {
    let triangles: [Int]
    let halfedges: [Int]

    init(xs: [Double], ys: [Double]) {
        var builder = Builder(xs: xs, ys: ys)
        builder.build()
        triangles = Array(builder.triangles[0..<builder.trianglesLen])
        halfedges = Array(builder.halfedges[0..<builder.trianglesLen])
    }

    private struct Builder {
        let xs: [Double]
        let ys: [Double]
        let n: Int
        let hashSize: Int
        var hullPrev: [Int]
        var hullNext: [Int]
        var hullTri: [Int]
        var hullHash: [Int]
        var hullStart = 0
        var cx = 0.0
        var cy = 0.0
        var triangles: [Int]
        var halfedges: [Int]
        var trianglesLen = 0
        var edgeStack = [Int](repeating: 0, count: 512)

        init(xs: [Double], ys: [Double]) {
            self.xs = xs
            self.ys = ys
            n = xs.count
            hashSize = max(Int(Double(n).squareRoot().rounded(.up)), 1)
            hullPrev = [Int](repeating: 0, count: n)
            hullNext = [Int](repeating: 0, count: n)
            hullTri = [Int](repeating: 0, count: n)
            hullHash = [Int](repeating: -1, count: hashSize)
            let maxTriangles = max(2 * n - 5, 0)
            triangles = [Int](repeating: 0, count: maxTriangles * 3)
            halfedges = [Int](repeating: 0, count: maxTriangles * 3)
        }

        mutating func build() {
            guard n >= 3 else { return }
            var minX = Double.infinity
            var minY = Double.infinity
            var maxX = -Double.infinity
            var maxY = -Double.infinity
            var ids = [Int](0..<n)
            for i in 0..<n {
                minX = min(minX, xs[i])
                minY = min(minY, ys[i])
                maxX = max(maxX, xs[i])
                maxY = max(maxY, ys[i])
            }
            let centerX = (minX + maxX) / 2
            let centerY = (minY + maxY) / 2

            // 中心に最も近い点、その点に最も近い点、外接円が最も小さくなる 3 点目で最初の三角形を作る。
            var i0 = 0
            var minDist = Double.infinity
            for i in 0..<n {
                let d = Self.dist(centerX, centerY, xs[i], ys[i])
                if d < minDist {
                    i0 = i
                    minDist = d
                }
            }
            var i1 = 0
            minDist = Double.infinity
            for i in 0..<n where i != i0 {
                let d = Self.dist(xs[i0], ys[i0], xs[i], ys[i])
                if d < minDist && d > 0 {
                    i1 = i
                    minDist = d
                }
            }
            var i2 = 0
            var minRadius = Double.infinity
            for i in 0..<n where i != i0 && i != i1 {
                let r = Self.circumradius(xs[i0], ys[i0], xs[i1], ys[i1], xs[i], ys[i])
                if r < minRadius {
                    i2 = i
                    minRadius = r
                }
            }
            if minRadius == .infinity { return } // 一直線
            if Self.orient(xs[i0], ys[i0], xs[i1], ys[i1], xs[i2], ys[i2]) {
                swap(&i1, &i2)
            }
            (cx, cy) = Self.circumcenter(xs[i0], ys[i0], xs[i1], ys[i1], xs[i2], ys[i2])
            var dists = [Double](repeating: 0, count: n)
            for i in 0..<n { dists[i] = Self.dist(xs[i], ys[i], cx, cy) }
            Self.quicksort(&ids, dists, 0, n - 1)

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
            _ = addTriangle(i0, i1, i2, -1, -1, -1)

            var xp = 0.0
            var yp = 0.0
            for k in 0..<n {
                let i = ids[k]
                let x = xs[i]
                let y = ys[i]
                if k > 0 && abs(x - xp) <= Self.epsilon && abs(y - yp) <= Self.epsilon { continue }
                xp = x
                yp = y
                if i == i0 || i == i1 || i == i2 { continue }

                // 凸包のうち、この点から見える辺を探す。
                var start = 0
                let key = hashKey(x, y)
                for j in 0..<hashSize {
                    start = hullHash[(key + j) % hashSize]
                    if start != -1 && start != hullNext[start] { break }
                }
                start = hullPrev[start]
                var e = start
                var q = hullNext[e]
                while !Self.orient(x, y, xs[e], ys[e], xs[q], ys[q]) {
                    e = q
                    if e == start {
                        e = -1
                        break
                    }
                    q = hullNext[e]
                }
                if e == -1 { continue } // ほぼ同じ位置の点

                var t = addTriangle(e, i, hullNext[e], -1, -1, hullTri[e])
                hullTri[i] = legalize(t + 2)
                hullTri[e] = t

                // 前向きに見える辺を三角形で埋める。
                var nn = hullNext[e]
                q = hullNext[nn]
                while Self.orient(x, y, xs[nn], ys[nn], xs[q], ys[q]) {
                    t = addTriangle(nn, i, q, hullTri[i], -1, hullTri[nn])
                    hullTri[i] = legalize(t + 2)
                    hullNext[nn] = nn // 凸包から外した印
                    nn = q
                    q = hullNext[nn]
                }
                // 後ろ向きにも埋める。
                if e == start {
                    q = hullPrev[e]
                    while Self.orient(x, y, xs[q], ys[q], xs[e], ys[e]) {
                        t = addTriangle(q, i, e, -1, hullTri[e], hullTri[q])
                        _ = legalize(t + 2)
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

        func hashKey(_ x: Double, _ y: Double) -> Int {
            // 中心と同じ位置の点は角度が NaN になるので 0 番にする(Android 版の toInt() と同じ)。
            let angle = (Self.pseudoAngle(x - cx, y - cy) * Double(hashSize)).rounded(.down)
            return angle.isNaN ? 0 : Int(angle) % hashSize
        }

        /// 辺 `start` から、空円の条件を満たさない辺を入れ替えていく。最後に入れ替えた三角形の辺を返す。
        mutating func legalize(_ start: Int) -> Int {
            var a = start
            var i = 0
            var ar = 0
            while true {
                let b = halfedges[a]
                let a0 = a - a % 3
                ar = a0 + (a + 2) % 3
                if b == -1 {
                    if i == 0 { break }
                    i -= 1
                    a = edgeStack[i]
                    continue
                }
                let b0 = b - b % 3
                let al = a0 + (a + 1) % 3
                let bl = b0 + (b + 2) % 3
                let p0 = triangles[ar]
                let pr = triangles[a]
                let pl = triangles[al]
                let p1 = triangles[bl]
                if Self.inCircle(xs[p0], ys[p0], xs[pr], ys[pr], xs[pl], ys[pl], xs[p1], ys[p1]) {
                    triangles[a] = p1
                    triangles[b] = p0
                    let hbl = halfedges[bl]
                    if hbl == -1 {
                        // 凸包の反対側の辺を入れ替えたときは、凸包から三角形への参照を直す。
                        var e = hullStart
                        repeat {
                            if hullTri[e] == bl {
                                hullTri[e] = a
                                break
                            }
                            e = hullPrev[e]
                        } while e != hullStart
                    }
                    link(a, hbl)
                    link(b, halfedges[ar])
                    link(ar, bl)
                    let br = b0 + (b + 1) % 3
                    if i == edgeStack.count { edgeStack.append(contentsOf: [Int](repeating: 0, count: edgeStack.count)) }
                    edgeStack[i] = br
                    i += 1
                } else {
                    if i == 0 { break }
                    i -= 1
                    a = edgeStack[i]
                }
            }
            return ar
        }

        mutating func link(_ a: Int, _ b: Int) {
            halfedges[a] = b
            if b != -1 { halfedges[b] = a }
        }

        mutating func addTriangle(_ i0: Int, _ i1: Int, _ i2: Int, _ a: Int, _ b: Int, _ c: Int) -> Int {
            let t = trianglesLen
            triangles[t] = i0
            triangles[t + 1] = i1
            triangles[t + 2] = i2
            link(t, a)
            link(t + 1, b)
            link(t + 2, c)
            trianglesLen += 3
            return t
        }

        static let epsilon = Double.ulpOfOne

        static func dist(_ ax: Double, _ ay: Double, _ bx: Double, _ by: Double) -> Double {
            let dx = ax - bx
            let dy = ay - by
            return dx * dx + dy * dy
        }

        /// 辺の向きで並べるための、角度と同じ順になる値(0〜1)。
        static func pseudoAngle(_ dx: Double, _ dy: Double) -> Double {
            let p = dx / (abs(dx) + abs(dy))
            return (dy > 0 ? 3 - p : 1 + p) / 4
        }

        static func orient(_ px: Double, _ py: Double, _ qx: Double, _ qy: Double, _ rx: Double, _ ry: Double) -> Bool {
            (qy - py) * (rx - qx) - (qx - px) * (ry - qy) < 0
        }

        static func inCircle(
            _ ax: Double, _ ay: Double, _ bx: Double, _ by: Double,
            _ cx: Double, _ cy: Double, _ px: Double, _ py: Double
        ) -> Bool {
            let dx = ax - px
            let dy = ay - py
            let ex = bx - px
            let ey = by - py
            let fx = cx - px
            let fy = cy - py
            let ap = dx * dx + dy * dy
            let bp = ex * ex + ey * ey
            let cp = fx * fx + fy * fy
            return dx * (ey * cp - bp * fy) - dy * (ex * cp - bp * fx) + ap * (ex * fy - ey * fx) < 0
        }

        static func circumradius(_ ax: Double, _ ay: Double, _ bx: Double, _ by: Double, _ cx: Double, _ cy: Double) -> Double {
            let dx = bx - ax
            let dy = by - ay
            let ex = cx - ax
            let ey = cy - ay
            let bl = dx * dx + dy * dy
            let cl = ex * ex + ey * ey
            let d = 0.5 / (dx * ey - dy * ex)
            let x = (ey * bl - dy * cl) * d
            let y = (dx * cl - ex * bl) * d
            let r = x * x + y * y
            return r.isNaN ? .infinity : r
        }

        static func circumcenter(
            _ ax: Double, _ ay: Double, _ bx: Double, _ by: Double, _ cx: Double, _ cy: Double
        ) -> (Double, Double) {
            let dx = bx - ax
            let dy = by - ay
            let ex = cx - ax
            let ey = cy - ay
            let bl = dx * dx + dy * dy
            let cl = ex * ex + ey * ey
            let d = 0.5 / (dx * ey - dy * ex)
            return (ax + (ey * bl - dy * cl) * d, ay + (dx * cl - ex * bl) * d)
        }

        /// `dists` の小さい順に `ids` を並べる。
        static func quicksort(_ ids: inout [Int], _ dists: [Double], _ left: Int, _ right: Int) {
            if right - left <= 20 {
                if left + 1 > right { return }
                for i in (left + 1)...right {
                    let temp = ids[i]
                    let tempDist = dists[temp]
                    var j = i - 1
                    while j >= left && dists[ids[j]] > tempDist {
                        ids[j + 1] = ids[j]
                        j -= 1
                    }
                    ids[j + 1] = temp
                }
                return
            }
            let median = (left + right) >> 1
            var i = left + 1
            var j = right
            ids.swapAt(median, i)
            if dists[ids[left]] > dists[ids[right]] { ids.swapAt(left, right) }
            if dists[ids[i]] > dists[ids[right]] { ids.swapAt(i, right) }
            if dists[ids[left]] > dists[ids[i]] { ids.swapAt(left, i) }
            let temp = ids[i]
            let tempDist = dists[temp]
            while true {
                repeat { i += 1 } while dists[ids[i]] < tempDist
                repeat { j -= 1 } while dists[ids[j]] > tempDist
                if j < i { break }
                ids.swapAt(i, j)
            }
            ids[left + 1] = ids[j]
            ids[j] = temp
            if right - i + 1 >= j - left {
                quicksort(&ids, dists, i, right)
                quicksort(&ids, dists, left, j - 1)
            } else {
                quicksort(&ids, dists, left, j - 1)
                quicksort(&ids, dists, i, right)
            }
        }
    }
}

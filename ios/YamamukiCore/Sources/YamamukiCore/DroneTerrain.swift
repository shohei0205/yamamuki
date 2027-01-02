// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 空撮の動画(`DroneExport`)と飛行ベンチマーク(`BenchmarkFlight`)で描く地形。中心のまわりを、眺望(`PanoramaGrid`)と同じく近いほど細かい格子で持つ。
/// 眺望と違って視点が動くので、格子は飛ぶ範囲の全体が細かい段に収まる広さにし、GPU で立体として描けるように、
/// 段の境目の高さをそろえておく。飛行ベンチマークでは、眺望の格子をそのまま使う。
public final class DroneTerrain: @unchecked Sendable {
    public let grid: PanoramaGrid

    /// `heights` は `rings` の点の標高(m)。求められない点は NaN。
    public init(rings: [PanoramaRing], heights: [[Float]]) {
        var heights = heights.map { $0.map { Float(TerrainPanorama.surfaceM(Double($0))) } }
        for k in stride(from: rings.count - 2, through: 0, by: -1) { Self.join(&heights[k], rings[k], heights[k + 1], rings[k + 1]) }
        grid = PanoramaGrid(rings: rings, heights: heights, limitKm: rings[rings.count - 1].halfKm)
    }

    public func heights(_ level: Int) -> [Float] { grid.heights[level] }

    /// 眺望の格子 `grid` から作る。
    public convenience init(_ grid: PanoramaGrid) { self.init(rings: grid.rings, heights: grid.heights) }

    /// 段の端の高さを外側の段にそろえ、端から `joinCells` 点のあいだで、もとの高さへ少しずつ戻す。
    private static let joinCells = 16

    private static func join(_ inner: inout [Float], _ ring: PanoramaRing, _ outer: [Float], _ outerRing: PanoramaRing) {
        let n = ring.samples, m = outerRing.samples
        func outside(_ a: Int, _ b: Int) -> Float {
            let gx = (Double(a) * ring.stepKm - ring.halfKm + outerRing.halfKm) / outerRing.stepKm
            let gy = (Double(b) * ring.stepKm - ring.halfKm + outerRing.halfKm) / outerRing.stepKm
            let i = min(Int(gx + 1e-6), m - 2), j = min(Int(gy + 1e-6), m - 2)
            let fx = Float(max(0, gx - Double(i))), fy = Float(max(0, gy - Double(j)))
            let top = outer[j * m + i] * (1 - fx) + outer[j * m + i + 1] * fx
            let bottom = outer[(j + 1) * m + i] * (1 - fx) + outer[(j + 1) * m + i + 1] * fx
            return top * (1 - fy) + bottom * fy
        }
        for b in 0..<n {
            for a in 0..<n {
                let edge = min(a, b, n - 1 - a, n - 1 - b)
                if edge >= joinCells { continue }
                let own = Float(edge) / Float(joinCells)
                inner[b * n + a] = inner[b * n + a] * own + outside(a, b) * (1 - own)
            }
        }
    }

    /// 段 `level` の三角形の頂点の番号。内側の段が四角形の全体を覆う所は除く(内側の段の端が外側の段の点の上に無いときも、
    /// 境目にすき間を作らない)。稜線がのこぎりの歯のように見えないよう、四角形ごとに、高さの近い方の角を結ぶ対角線で分ける。
    public func triangles(_ level: Int) -> [UInt32] {
        let ring = grid.rings[level], n = ring.samples
        let h = grid.heights[level]
        let hole = level == 0 ? -1 : grid.rings[level - 1].halfKm - ring.stepKm / 2 + 1e-6
        var out: [UInt32] = []
        out.reserveCapacity((n - 1) * (n - 1) * 6)
        for b in 0..<(n - 1) {
            let y = abs((Double(b) + 0.5) * ring.stepKm - ring.halfKm)
            for a in 0..<(n - 1) {
                if y <= hole, abs((Double(a) + 0.5) * ring.stepKm - ring.halfKm) <= hole { continue }
                let i = b * n + a
                let p = UInt32(i), q = UInt32(i + 1), r = UInt32(i + n), s = UInt32(i + n + 1)
                if abs(h[i] - h[i + n + 1]) < abs(h[i + 1] - h[i + n]) {
                    out += [p, r, s, p, s, q]
                } else {
                    out += [p, r, q, q, r, s]
                }
            }
        }
        return out
    }

    /// 段 `level` の点の森林・水域・データの無い所の濃さ(0〜255)を、下位のバイトから順に詰めたもの。
    public static func covers(_ cover: PanoramaCover, _ level: Int) -> [UInt32] {
        let f = cover.forest[level], w = cover.water[level], g = cover.gaps[level]
        return f.indices.map { UInt32(f[$0]) | UInt32(w[$0]) << 8 | UInt32(g[$0]) << 16 }
    }

    /// 地面の標高(m)。
    public func groundM(east: Double, north: Double) -> Double { TerrainPanorama.surfaceM(grid.heightAt(east / 1000, north / 1000)) }

    /// 山の札を付ける地点。山データの位置と標高は、地形の山頂と少しずれるので、まわりのいちばん高い所にする。
    public func summit(east: Double, north: Double) -> SIMD3<Double> {
        var best = SIMD3(east, north, groundM(east: east, north: north))
        let step = grid.stepAt(east / 1000, north / 1000) * 1000
        // 遠くの粗い段では、隣の山まで移らないよう 1 点の間隔まで。
        let reach = max(80, min(step, 250))
        for i in -4...4 {
            for j in -4...4 {
                let e = east + Double(i) / 4 * reach, n = north + Double(j) / 4 * reach
                let z = groundM(east: e, north: n)
                if z > best.z { best = SIMD3(e, n, z) }
            }
        }
        return best
    }

    /// 山頂 `summit` が、まわり 1.5km の地面の平均より何 m 高いか。山名を出す順に使う。
    public func reliefM(_ summit: SIMD3<Double>) -> Double {
        var sum = 0.0
        for i in 0..<16 {
            let angle = Double(i) * .pi / 8
            sum += groundM(east: summit.x + 1500 * sin(angle), north: summit.y + 1500 * cos(angle))
        }
        return max(0, summit.z - sum / 16)
    }

    /// カメラから `target` が、手前の地形に隠れずに見えるか。
    /// `slack` は、隠れても見えていることにする角度(ラジアン)。
    public func isVisible(_ target: SIMD3<Double>, from camera: DroneCamera, slack: Double = 0.0015) -> Bool {
        let dx = target.x - camera.east, dy = target.y - camera.north
        let flat = hypot(dx, dy)
        if flat < 1 { return true }
        let slope = (target.z - camera.altitudeM - flat * flat * DroneCamera.dropPerM2) / flat
        // 山頂のまわりの格子の粗さで隠れたことにならないよう、手前で調べるのをやめる。
        let end = flat - max(60, grid.stepAt(target.x / 1000, target.y / 1000) * 1500)
        var d = 20.0
        while d < end {
            let ground = groundM(east: camera.east + dx * d / flat, north: camera.north + dy * d / flat)
            if (ground - camera.altitudeM - d * d * DroneCamera.dropPerM2) / d > slope + slack { return false }
            d += max(20, d * 0.01)
        }
        return true
    }

    /// 描くのに使う色と光。眺望(`TerrainPanorama.render`)と同じ見た目にするため、同じ値から作る。
    public struct Look: Sendable {
        /// 標高 `lutStepM` ごとの地面の色(0xAARRGGBB)。地表データが無いとき・森林でない所・森林の順に `lutSize` 個ずつ。
        public let colors: [UInt32]
        public let sea, sky, haze, gap: UInt32
        public let light: SIMD3<Double>
        public let shadeStrength: Double
        public let ridgeShade: Double
        public let hazeKm: Double

        public static let lutSize = 512
        public static let lutStepM = 8.0

        public static let view: Look = {
            let p = PanoramaPalette.view
            let kinds: [Double] = [.nan, 0, 1]
            let light = TerrainPanorama.lightVector()
            return Look(
                colors: kinds.flatMap { forest in
                    (0..<lutSize).map { p.ground(Double($0) * lutStepM, sea: false, shade: 1, haze: 0, forest: forest) }
                },
                sea: p.sea, sky: p.skyHorizon, haze: p.hazeColor, gap: PanoramaCover.dialGroundRGB,
                light: SIMD3(light.0, light.1, light.2), shadeStrength: p.shadeStrength, ridgeShade: p.ridgeShade,
                hazeKm: TerrainPanorama.hazeKm)
        }()
    }
}

#if PROMO_EXPORT
/// 空撮の動画の書き出しだけで使うもの。
extension DroneTerrain {
    /// 描く最も遠い距離(km)。
    public static let reachKm = TerrainPanorama.maxDistanceKm

    /// 飛ぶ範囲(中心から端まで `halfKm` km)に合わせた格子の段。
    /// 内側の段の端は、必ず外側の段の点の上に来るようにする(境目にすき間を作らないため)。
    public static func rings(halfKm: Double) -> [PanoramaRing] {
        func ring(_ half: Double, stepM: Double, alignKm: Double) -> PanoramaRing {
            let km = (half / alignKm - 1e-9).rounded(.up) * alignKm
            return PanoramaRing(halfKm: km, samples: Int((km * 2000 / stepM).rounded()) + 1)
        }
        // いちばん細かい段は、点が 2,000 × 2,000 ほどに収まる細かさにする。
        let near = halfKm + 6
        return [ring(near, stepM: near <= 20 ? 20 : near <= 50 ? 50 : 100, alignKm: 0.5), ring(halfKm + 18, stepM: 100, alignKm: 0.5),
                ring(halfKm + 50, stepM: 250, alignKm: 1), ring(halfKm + reachKm, stepM: 1000, alignKm: 1)]
            .reduce(into: []) { rings, next in
                // 飛ぶ範囲が広いと 1 段目と 2 段目が同じ細かさになるので、広い方だけにする。
                if let last = rings.last, last.stepKm >= next.stepKm - 1e-9 { rings.removeLast() }
                rings.append(next)
            }
    }
}
#endif

// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望の格子の点の地表(森林と水域の濃さ、0〜255)。`PanoramaGrid` と同じ段(`rings`)・同じ並びで持つ。
/// 地形の色を、標高だけでなく森林・水域で塗り分けるのに使う(`TerrainPanorama.render`)。Android の PanoramaCover と同じ。
public final class PanoramaCover: @unchecked Sendable {
    public let rings: [PanoramaRing]
    let forest: [[UInt8]]
    let water: [[UInt8]]

    /// 岸の薄い水色が広がらないよう、水面色に切り替える濃さの幅を絞る。
    public static let waterLow = 0.27
    public static let waterHigh = 0.33

    public init(rings: [PanoramaRing], forest: [[UInt8]], water: [[UInt8]]) {
        precondition(!rings.isEmpty && rings.count == forest.count && rings.count == water.count, "格子の段と地表の数が合わない")
        for k in rings.indices {
            let count = rings[k].samples * rings[k].samples
            precondition(forest[k].count == count && water[k].count == count, "\(k) 段目の地表の数が合わない")
        }
        self.rings = rings
        self.forest = forest
        self.water = water
    }

    /// 視点から東へ `eastKm`・北へ `northKm` の地点の森林の割合(0〜1)。格子の外は NaN。
    public func forestAt(_ eastKm: Double, _ northKm: Double) -> Double { valuesAt(eastKm, northKm).forest }

    /// 視点から東へ `eastKm`・北へ `northKm` の地点を水面として塗る割合(0〜1)。格子の外は 0。
    /// データの水域の濃さは、川のように細いものほど薄いので、`waterLow` から `waterHigh` の間で 0 から 1 に立ち上げる。
    public func waterAt(_ eastKm: Double, _ northKm: Double) -> Double {
        valuesAt(eastKm, northKm).water
    }

    private func waterRatio(_ v: Double) -> Double {
        if v.isNaN { return 0 }
        let t = min(max((v - Self.waterLow) / (Self.waterHigh - Self.waterLow), 0), 1)
        return t * t * (3 - 2 * t)
    }

    /// その地点を含む最も細かい段の、周りの 4 点から直線で求めた濃さ(0〜1)。格子の外は NaN。
    func valuesAt(_ eastKm: Double, _ northKm: Double) -> (forest: Double, water: Double) {
        let r = max(abs(eastKm), abs(northKm))
        guard let k = rings.firstIndex(where: { r <= $0.halfKm }) else { return (.nan, 0) }
        let ring = rings[k]
        let n = ring.samples
        let gx = (eastKm + ring.halfKm) / ring.stepKm
        let gy = (ring.halfKm - northKm) / ring.stepKm
        let a = min(max(Int(gx.rounded(.down)), 0), n - 2)
        let b = min(max(Int(gy.rounded(.down)), 0), n - 2)
        let fx = min(max(gx - Double(a), 0), 1)
        let fy = min(max(gy - Double(b), 0), 1)
        let i = b * n + a
        // 森林と水域は同じ 4 点の重みを使う。
        return (valueAt(forest[k], i, n, fx, fy), waterRatio(valueAt(water[k], i, n, fx, fy)))
    }

    private func valueAt(_ layer: [UInt8], _ i: Int, _ n: Int, _ fx: Double, _ fy: Double) -> Double {
        return layer.withUnsafeBufferPointer { v in
            func at(_ index: Int) -> Double { Double(v[index]) / 255 }
            return (at(i) * (1 - fx) + at(i + 1) * fx) * (1 - fy) + (at(i + n) * (1 - fx) + at(i + n + 1) * fx) * fy
        }
    }

    /// 段 `ring` の地表を読むズームの段。画素の間隔が段の点の間隔以下の段のうち最も粗い段(どの段も粗いときは最も細かい段)。
    /// 段が無ければ nil。
    public static func level(_ levels: [SurfaceLevel], ring: PanoramaRing, lat: Double) -> SurfaceLevel? {
        let coarseFirst = levels.sorted { SurfaceTiles.metersPerPixel($0, lat: lat) > SurfaceTiles.metersPerPixel($1, lat: lat) }
        return coarseFirst.first { SurfaceTiles.metersPerPixel($0, lat: lat) <= ring.stepKm * 1000 } ?? coarseFirst.last
    }

    /// `points`(`TerrainPanorama.ringPoints` の緯度経度の並び)の森林と水域の濃さ(0〜255)を、`level` のタイルの周りの
    /// 4 画素から直線で求める。データの無いタイルの画素は 0 とみなす。`tile` は 1 枚のタイルにつき 1 回だけ呼ぶ。
    public static func sample(
        _ points: [Double], level: SurfaceLevel, tile: (SurfaceTile) -> SurfaceRaster.TileLayers?
    ) -> (forest: [UInt8], water: [UInt8]) {
        let count = points.count / 2
        var forest = [UInt8](repeating: 0, count: count)
        var water = [UInt8](repeating: 0, count: count)
        let tilePixels = level.tilePixels
        let worldPixels = (1 << level.z) * tilePixels
        var loaded: [SurfaceTile: SurfaceRaster.TileLayers?] = [:]
        var f = [Int](repeating: 0, count: 4)
        var w = [Int](repeating: 0, count: 4)
        // 隣り合う格子点では同じタイルを使うことが多い。欠損したタイルも覚える。
        var left = -1
        var top = -1
        var current: SurfaceRaster.TileLayers?
        func read(_ k: Int, _ gx: Int, _ gy: Int) {
            f[k] = 0
            w[k] = 0
            if gy < 0 || gy >= worldPixels { return }
            // 経度 180° をまたぐときは反対側から読む。
            let x = (0..<worldPixels).contains(gx) ? gx : ((gx % worldPixels) + worldPixels) % worldPixels
            if left < 0 || !(0..<tilePixels).contains(x - left) || !(0..<tilePixels).contains(gy - top) {
                let key = SurfaceTile(z: level.z, x: x / tilePixels, y: gy / tilePixels)
                if let cached = loaded[key] {
                    current = cached
                } else {
                    current = tile(key)
                    loaded[key] = .some(current)
                }
                left = key.x * tilePixels
                top = key.y * tilePixels
            }
            guard let layers = current else { return }
            let index = (gy - top) * tilePixels + x - left
            if let v = layers.forest, v.count == tilePixels * tilePixels { f[k] = Int(v[index]) }
            if let v = layers.water, v.count == tilePixels * tilePixels { w[k] = Int(v[index]) }
        }
        for i in 0..<count {
            let gx = SurfaceTiles.worldU(points[i * 2 + 1]) * Double(worldPixels) - 0.5
            let gy = SurfaceTiles.worldV(points[i * 2]) * Double(worldPixels) - 0.5
            let x0 = Int(gx.rounded(.down))
            let y0 = Int(gy.rounded(.down))
            let fx = gx - Double(x0)
            let fy = gy - Double(y0)
            read(0, x0, y0)
            read(1, x0 + 1, y0)
            read(2, x0, y0 + 1)
            read(3, x0 + 1, y0 + 1)
            func mix(_ v: [Int]) -> UInt8 {
                let m = (Double(v[0]) * (1 - fx) + Double(v[1]) * fx) * (1 - fy) + (Double(v[2]) * (1 - fx) + Double(v[3]) * fx) * fy
                return UInt8(min(max(m.rounded(), 0), 255))
            }
            forest[i] = mix(f)
            water[i] = mix(w)
        }
        return (forest, water)
    }
}

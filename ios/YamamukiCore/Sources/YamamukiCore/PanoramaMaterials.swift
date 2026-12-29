// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 視点の補正後の格子から作る陰影と地表色。水面の境界と反射は画素ごとに求める。
struct PanoramaMaterials: Sendable {
    private struct Level: Sendable {
        let ring: PanoramaRing
        let perKm: Double
        let innerKm: Double
        let shade: [Float]
        let land: [UInt32]?
    }

    private let levels: [Level]
    private let cover: PanoramaCover?

    init(_ grid: PanoramaGrid, _ cover: PanoramaCover?, prepareLand: Bool = true) {
        precondition(cover == nil || cover?.rings == grid.rings)
        self.cover = cover
        var result = [Level?](repeating: nil, count: grid.rings.count)
        result.withUnsafeMutableBufferPointer { buffer in
            let parts = buffer
            DispatchQueue.concurrentPerform(iterations: grid.rings.count) { k in
                parts[k] = Self.make(grid, cover, k, prepareLand: prepareLand)
            }
        }
        levels = result.compactMap { $0 }
    }

    private static func make(_ grid: PanoramaGrid, _ cover: PanoramaCover?, _ k: Int, prepareLand: Bool) -> Level {
        let ring = grid.rings[k]
        let n = ring.samples
        let h = grid.heights[k]
        var shade = [Float](repeating: .nan, count: h.count)
        var land = prepareLand ? [UInt32](repeating: 0, count: h.count) : nil
        let scale = 2000 * ring.stepKm
        let light = TerrainPanorama.lightVector()
        let forest = cover?.forest[k]
        let water = cover?.water[k]
        let gaps = cover?.gaps[k]
        for y in 1..<(n - 1) {
            for x in 1..<(n - 1) {
                let i = y * n + x
                let dx = (Double(h[i + 1]) - Double(h[i - 1])) / scale
                let dy = (Double(h[i - n]) - Double(h[i + n])) / scale
                if h[i].isNaN || dx.isNaN || dy.isNaN { continue }
                let value = grid.lighting(dx, dy, light)
                shade[i] = Float(value)
                if !prepareLand { continue }
                let trees = forest.map { Double($0[i]) / 255 } ?? .nan
                let rgb = PanoramaPalette.view.surface(TerrainPanorama.surfaceM(Double(h[i])), sea: false,
                                                       shade: value, forest: trees, water: 0, reflection: 0)
                // 上位に水域と欠損の有無を記録し、欠損の周りだけ画素ごとに地色を混ぜる。
                let wet: UInt32 = (water?[i] ?? 0) == 0 ? 0 : 1
                let gap: UInt32 = (gaps?[i] ?? 0) == 0 ? 0 : 2
                land?[i] = (rgb & 0xffffff) | ((wet | gap) << 24)
            }
        }
        return Level(ring: ring, perKm: 1 / ring.stepKm, innerKm: k == 0 ? -1 : grid.rings[k - 1].halfKm, shade: shade, land: land)
    }

    /// 段の境界や欠測点の周りでは、画素の位置で計算し直す。
    func color(_ east: Double, _ north: Double, _ angle: Double, _ map: UInt32, _ texture: PanoramaTexture?, first: Int = 0) -> UInt32 {
        let r = max(abs(east), abs(north))
        for index in first..<levels.count {
            let level = levels[index]
            let ring = level.ring
            if r > ring.halfKm { continue }
            let s = ring.stepKm
            if r + s >= ring.halfKm || (level.innerKm >= 0 && r - s <= level.innerKm) { return 0 }
            let n = ring.samples
            let x = (east + ring.halfKm) * level.perKm
            let y = (ring.halfKm - north) * level.perKm
            let i = Int(y) * n + Int(x)
            let fx = x - Double(Int(x))
            let fy = y - Double(Int(y))
            let w0 = (1 - fx) * (1 - fy)
            let w1 = fx * (1 - fy)
            let w2 = (1 - fx) * fy
            let w3 = fx * fy
            let h = level.shade
            let shade = Double(h[i]) * w0 + Double(h[i + 1]) * w1 + Double(h[i + n]) * w2 + Double(h[i + n + 1]) * w3
            if shade.isNaN { return 0 }
            let palette = PanoramaPalette.view
            if let texture, map >> 24 == 255 {
                return palette.draped(0, map: map, sea: false, shade: shade, strength: texture.shadeStrength)
            }
            // 地図の抜けや半透明部分だけ、描画時に地表の色を求める。
            guard let land = level.land else { return 0 }
            let a = land[i]
            let b = land[i + 1]
            let c = land[i + n]
            let d = land[i + n + 1]
            let flags = (a | b | c | d) >> 24
            if flags & 2 != 0 { return 0 }
            func channel(_ shift: Int) -> UInt32 {
                let top = Double((a >> shift) & 255) * w0 + Double((b >> shift) & 255) * w1
                let bottom = Double((c >> shift) & 255) * w2 + Double((d >> shift) & 255) * w3
                return UInt32((top + bottom).rounded())
            }
            var base: UInt32 = 0xff000000 | (channel(16) << 16) | (channel(8) << 8) | channel(0)
            if flags != 0, let cover {
                let water = cover.waterAt(east, north)
                if water > 0 {
                    let reflected = PanoramaPalette.blend(palette.sea, palette.skyHorizon, TerrainPanorama.reflection(angle))
                    base = PanoramaPalette.blend(base, reflected, water)
                }
            }
            if let texture {
                return palette.draped(base, map: map, sea: false, shade: shade, strength: texture.shadeStrength)
            }
            return base
        }
        return 0
    }
}

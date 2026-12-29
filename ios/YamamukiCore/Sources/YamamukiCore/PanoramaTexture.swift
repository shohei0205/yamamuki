// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望の地面に貼る地図(地理院タイル)の画像。視点を中心にした北が上の正方形の画像(`SurfaceRaster.renderImage`)を、
/// 狭い範囲から順に重ねて持つ。近くほど細かく見えるので、狭い範囲ほど 1 画素を細かくする。
/// 画像の中の位置は視点からの距離と方位で決まり、`PanoramaGrid` の格子と同じなので、地形とずれない。
/// Android 版の PanoramaTexture と同じ。
public struct PanoramaTexture: Sendable {
    /// 中心から東西南北へ `halfKm` の正方形の画像。一辺 `size` 画素で、左上から行ごとに 0xAARRGGBB(透明度を掛けていない色)。
    public struct Layer: Sendable {
        public let halfKm: Double
        public let size: Int
        public let pixels: [UInt32]
        let perKm: Double

        public init(halfKm: Double, size: Int, pixels: [UInt32]) {
            precondition(size >= 2 && pixels.count == size * size, "画像の大きさが合わない")
            self.halfKm = halfKm
            self.size = size
            self.perKm = Double(size) / (2 * halfKm)
            self.pixels = pixels
        }
    }

    /// 同じ地図を参照している間だけ、生成した地表色を使う。
    public let id = UUID()
    public let layers: [Layer]
    /// 地図に掛ける地形の陰影の強さ(0 で陰影なし)。もとから陰影のある地図では弱くする。
    public let shadeStrength: Double
    /// 稜線の線の濃さ(色に掛ける倍率。1 で線なし)。地図を貼ると地図の色で山の形が分かるので、線を薄くする。
    public let ridgeShade: Double

    public init(layers: [Layer], shadeStrength: Double, ridgeShade: Double = PanoramaPalette.view.ridgeShade) {
        precondition(!layers.isEmpty && zip(layers, layers.dropFirst()).allSatisfy { $0.halfKm < $1.halfKm }, "画像は狭い範囲から順に並べる")
        self.layers = layers
        self.shadeStrength = shadeStrength
        self.ridgeShade = ridgeShade
    }

    /// 視点から東へ `eastKm`・北へ `northKm` の地点の色(0xAARRGGBB)。その地点を含む最も狭い画像の、周りの 4 画素から求める。
    /// 取れなかったタイルなどで透明なら、次に広い画像で求め直す。どの画像でも透明なら 0。
    public func colorAt(_ eastKm: Double, _ northKm: Double) -> UInt32 {
        colorAt(eastKm, northKm, first: 0)
    }

    func colorAt(_ eastKm: Double, _ northKm: Double, first: Int) -> UInt32 {
        let r = max(abs(eastKm), abs(northKm))
        for index in first..<layers.count {
            let halfKm = layers[index].halfKm
            if r > halfKm { continue }
            let n = layers[index].size
            let perKm = layers[index].perKm
            let gx = (eastKm + halfKm) * perKm - 0.5
            let gy = (halfKm - northKm) * perKm - 0.5
            let a = min(max(Int(gx.rounded(.down)), 0), n - 2)
            let b = min(max(Int(gy.rounded(.down)), 0), n - 2)
            let fx = min(max(gx - Double(a), 0), 1)
            let fy = min(max(gy - Double(b), 0), 1)
            let i = b * n + a
            let pixels = layers[index].pixels
            let p0 = pixels[i]
            let p1 = pixels[i + 1]
            let p2 = pixels[i + n]
            let p3 = pixels[i + n + 1]
            // 4 点とも不透明なら透明度による重み付けと除算を省ける。
            if (p0 & p1 & p2 & p3) >> 24 == 255 {
                if p0 == p1 && p0 == p2 && p0 == p3 { return p0 }
                let w0 = (1 - fx) * (1 - fy)
                let w1 = fx * (1 - fy)
                let w2 = (1 - fx) * fy
                let w3 = fx * fy
                func channel(_ shift: Int) -> UInt32 {
                    var sum = Double((p0 >> shift) & 255) * w0 + Double((p1 >> shift) & 255) * w1
                    sum += Double((p2 >> shift) & 255) * w2
                    sum += Double((p3 >> shift) & 255) * w3
                    return UInt32(sum + 0.5)
                }
                return 0xff000000 | (channel(16) << 16) | (channel(8) << 8) | channel(0)
            }
            var alpha = 0.0
            var red = 0.0
            var green = 0.0
            var blue = 0.0
            for k in 0..<4 {
                let p = layers[index].pixels[(b + k >> 1) * n + a + (k & 1)]
                // 透明な画素の色が混ざらないよう、透明度を掛けて足す。
                let w = (k & 1 == 0 ? 1 - fx : fx) * (k >> 1 == 0 ? 1 - fy : fy) * Double(p >> 24)
                alpha += w
                red += w * Double(p >> 16 & 0xFF)
                green += w * Double(p >> 8 & 0xFF)
                blue += w * Double(p & 0xFF)
            }
            let outAlpha = UInt32(alpha + 0.5)
            if outAlpha == 0 { continue }
            func c(_ sum: Double) -> UInt32 { UInt32(min(sum / alpha + 0.5, 255)) }
            return outAlpha << 24 | c(red) << 16 | c(green) << 8 | c(blue)
        }
        return 0
    }

    /// 1 枚の画像の一辺の画素数。
    public static let size = 1024

    /// 画像の半径(km)。1 画素は 2 m・8 m・31 m・125 m ほど。いちばん外側は、眺望を描く最も遠い距離に合わせる。
    private static let halfKmSteps = [1.0, 4.0, 16.0, 64.0]

    /// 地図の 1 画素が、画像の 1 画素よりこの倍まで粗くてもよい。タイルの枚数を、細かい段の 1/4 に抑える。
    private static let coarser = 1.25

    /// `reachKm` km 先まで描く眺望に要る画像の半径(狭い順)。
    public static func halfKms(reachKm: Double) -> [Double] { halfKmSteps.filter { $0 < reachKm } + [reachKm] }

    /// `frame` の画像を作るのに読むズーム。画像の 1 画素と同じくらいの細かさの段のうち、最も粗い段。段が無ければ nil。
    public static func level(_ levels: [SurfaceLevel], frame: SurfaceFrame) -> SurfaceLevel? {
        let target = SurfaceRaster.metersPerPixel(frame, size: size) * coarser
        let coarseFirst = levels.sorted {
            SurfaceTiles.metersPerPixel($0, lat: frame.centerLat) > SurfaceTiles.metersPerPixel($1, lat: frame.centerLat)
        }
        return coarseFirst.first { SurfaceTiles.metersPerPixel($0, lat: frame.centerLat) <= target } ?? coarseFirst.last
    }

    /// 地図 `surface` に掛ける地形の陰影の強さ。陰影起伏図・色別標高図はもとから陰影があるので掛けず、写真には弱く掛ける。
    public static func shadeStrength(_ surface: OnlineSurface) -> Double {
        switch surface {
        case .gsiPale, .gsiStd: 0.55
        case .gsiPhoto: 0.25
        case .gsiHillshade, .gsiRelief: 0
        }
    }

    /// 地図 `surface` を貼ったときの稜線の線の濃さ。写真では、実際の風景に近づくよう特に薄くする。
    public static func ridgeShade(_ surface: OnlineSurface) -> Double { surface == .gsiPhoto ? 0.8 : 0.7 }
}

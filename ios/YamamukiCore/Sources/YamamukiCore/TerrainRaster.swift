// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 地形データ(gsi-terrain)の標高から、方位盤の背景に貼る画像を作る(試作)。範囲と向きは地表データの画像
/// (`SurfaceRaster`)と同じで、表示している場所を中心にした北が上の正方形。
///
/// 標高を画素ごとに補間すると重いので、画像に格子の点を置いて、その点だけ標高を求める(`samplePoints`)。
/// 格子の細かさは、使える最も細かい段の制御点の間隔に合わせ、`samples`〜`maxSamples` 点にする(`plan`)。画素の標高と陰影は、周りの 4 点から直線で求める。色は標高の段彩(低いほど緑、高いほど茶)で、
/// 北西から光を当てた陰影で明るさを変える。標高が 0 m 以下か、求められない場所(海・データの外)は透明にする。
/// Android の TerrainRaster と同じ。
public enum TerrainRaster {
    /// 標高を求める格子の、一辺の点の数の最小。
    public static let samples = 129

    /// 標高を求める格子の、一辺の点の数の最大。計算の時間は点の数(この 2 乗)に比例する。
    public static let maxSamples = 513

    /// 1 枚のタイルの幅を、制御点のおおよその間隔で割った値。ズームを選ぶときの目安。
    private static let pointsPerTileSide = 64.0

    private static let earthCircumferenceM = 40_075_016.686

    /// 陰影の、光の向き(北から時計回り、度)と高さ(度)。
    private static let lightAzimuth = 315.0
    private static let lightAltitude = 45.0

    /// 陰影を付けるときの高さの強調。格子の間隔が広く、そのままでは斜面がなだらかに見えるため。
    private static let exaggeration = 2.0

    /// 陰影で明るさを変える強さと、明るさの範囲。
    private static let shadeStrength = 0.6
    private static let minBrightness = 0.55
    private static let maxBrightness = 1.2

    /// `frame` の格子の点の間隔(m)。
    public static func metersPerSample(_ frame: SurfaceFrame, samples: Int = TerrainRaster.samples) -> Double {
        frame.radiusKm * 2000 / Double(samples - 1)
    }

    /// `frame` の画像を作るのに使うレベル。制御点の間隔が格子の間隔より細かい段のうち、最も粗い段を選ぶ(読むタイルを
    /// 増やさずに、格子より粗くしない)。どの段も粗いときは最も細かい段。段が無ければ nil。
    public static func chooseLevel(_ levels: [TerrainLevel], frame: SurfaceFrame, samples: Int = TerrainRaster.samples) -> TerrainLevel? {
        let target = metersPerSample(frame, samples: samples)
        let coarseFirst = levels.sorted { $0.z < $1.z }
        return coarseFirst.first { pointSpacing(z: $0.z, lat: frame.centerLat) <= target } ?? coarseFirst.last
    }

    /// `frame` の画像を作る格子の一辺の点の数と、使うレベル。格子の間隔を、`levels` のうち最も細かい段の制御点の間隔
    /// 以上でなるべく近くし(`samples`〜`maxSamples` 点)、その格子に合う段を `chooseLevel` で選ぶ。段が無ければ nil。
    /// 粗い段しか無いデータで点を増やしても細かくならないので、そのときは `samples` 点のまま。
    public static func plan(_ levels: [TerrainLevel], frame: SurfaceFrame) -> TerrainRasterPlan? {
        guard let finest = levels.max(by: { $0.z < $1.z }) else { return nil }
        let intervals = (frame.radiusKm * 2000 / pointSpacing(z: finest.z, lat: frame.centerLat)).rounded(.down)
        let count = intervals.isFinite ? Int(min(max(intervals + 1, Double(samples)), Double(maxSamples))) : samples
        guard let level = chooseLevel(levels, frame: frame, samples: count) else { return nil }
        return TerrainRasterPlan(level: level, samples: count)
    }

    /// ズーム `z` のタイルの、緯度 `lat` でのおおよその制御点の間隔(m)。
    private static func pointSpacing(z: Int, lat: Double) -> Double {
        earthCircumferenceM * cos(lat * .pi / 180) / pow(2.0, Double(z)) / pointsPerTileSide
    }

    /// 標高を求める格子の点の緯度経度。北西の角から行ごとに並べ、点ごとに緯度・経度の順に入れる(長さは `samples` の 2 乗の 2 倍)。
    /// 点の位置は、山と同じく中心からの距離と方位で決める。
    public static func samplePoints(_ frame: SurfaceFrame, samples: Int = TerrainRaster.samples) -> [Double] {
        precondition(samples >= 2, "格子の点の数 \(samples) が 2 より少ない")
        var out = [Double](repeating: 0, count: samples * samples * 2)
        let step = frame.radiusKm * 2 / Double(samples - 1)
        for b in 0..<samples {
            for a in 0..<samples {
                let east = Double(a) * step - frame.radiusKm
                let north = frame.radiusKm - Double(b) * step
                let p = GeoMath.destination(
                    frame.centerLat, frame.centerLon, distanceKm: hypot(east, north), bearingDeg: atan2(east, north) * 180 / .pi
                )
                let n = (b * samples + a) * 2
                out[n] = p.lat
                out[n + 1] = p.lon
            }
        }
        return out
    }

    /// 格子の点の標高 `elevations`(m、`samplePoints` と同じ並び。求められない点は NaN)から、一辺 `size` の画像を作る。
    /// 左上から行ごとに並べた 0xAARRGGBB の画素。`hillshade` が false なら陰影を付けず、段彩だけにする。
    public static func render(
        _ frame: SurfaceFrame,
        elevations: [Double],
        palette: TerrainPalette,
        hillshade: Bool,
        samples: Int = TerrainRaster.samples,
        size: Int = SurfaceRaster.size
    ) -> [UInt32] {
        precondition(size > 0, "画像の一辺 \(size) が正の数ではありません")
        precondition(elevations.count == samples * samples, "標高の数 \(elevations.count) が \(samples * samples) ではありません")
        let brightness = hillshade ? self.brightness(elevations, samples: samples, spacing: metersPerSample(frame, samples: samples)) : nil
        var out = [UInt32](repeating: 0, count: size * size)
        let scale = Double(samples - 1) / Double(size)
        for j in 0..<size {
            let gy = min((Double(j) + 0.5) * scale, Double(samples - 1))
            let b = min(Int(gy.rounded(.down)), samples - 2)
            let fy = gy - Double(b)
            for i in 0..<size {
                let gx = min((Double(i) + 0.5) * scale, Double(samples - 1))
                let a = min(Int(gx.rounded(.down)), samples - 2)
                let fx = gx - Double(a)
                let n = b * samples + a
                // 求められない点は除いて、残りの点の重みで補間する。
                var weightSum = 0.0
                var elevation = 0.0
                var light = 0.0
                for corner in 0..<4 {
                    let k = n + (corner & 1) + (corner >> 1) * samples
                    let w = (corner & 1 == 0 ? 1 - fx : fx) * (corner >> 1 == 0 ? 1 - fy : fy)
                    let e = elevations[k]
                    if e.isNaN || w <= 0 { continue }
                    weightSum += w
                    elevation += e * w
                    light += (brightness?[k] ?? 1) * w
                }
                if weightSum < 0.5 { continue }
                elevation /= weightSum
                if elevation <= 0 { continue }
                out[j * size + i] = palette.paint(elevation, brightness: light / weightSum)
            }
        }
        return out
    }

    /// 格子の点ごとの、陰影による明るさの倍率(平らな場所は 1)。斜面の向きは隣の点との差から求め、隣が無い・
    /// 求められない側は片側の差にする。
    private static func brightness(_ elevations: [Double], samples: Int, spacing: Double) -> [Double] {
        let azimuth = lightAzimuth * .pi / 180
        let altitude = lightAltitude * .pi / 180
        let lightEast = cos(altitude) * sin(azimuth)
        let lightNorth = cos(altitude) * cos(azimuth)
        let lightUp = sin(altitude)
        func at(_ a: Int, _ b: Int) -> Double {
            a < 0 || b < 0 || a >= samples || b >= samples ? .nan : elevations[b * samples + a]
        }
        func slope(_ center: Double, _ before: Double, _ after: Double) -> Double {
            if !before.isNaN && !after.isNaN { return (after - before) / (2 * spacing) }
            if !after.isNaN { return (after - center) / spacing }
            if !before.isNaN { return (center - before) / spacing }
            return 0
        }
        return (0..<(samples * samples)).map { (n: Int) -> Double in
            let a = n % samples
            let b = n / samples
            let e = elevations[n]
            if e.isNaN { return 1 }
            let east = slope(e, at(a - 1, b), at(a + 1, b)) * exaggeration
            // 行は南へ進むので、北向きの傾きは前の行との差。
            let north = slope(e, at(a, b + 1), at(a, b - 1)) * exaggeration
            let shade = max(0, (-east * lightEast - north * lightNorth + lightUp) / (east * east + north * north + 1).squareRoot())
            return min(max(1 + shadeStrength * (shade - lightUp) / lightUp, minBrightness), maxBrightness)
        }
    }
}

/// 地形の段彩の色。`stops` は標高(m)の低い順に並べた、標高と色(0xRRGGBB)の組。間の標高は色を直線で混ぜる。
public struct TerrainPalette: Sendable {
    private let stops: [(elevation: Double, rgb: UInt32)]

    public init(_ stops: [(Double, UInt32)]) {
        precondition(!stops.isEmpty, "段彩の色がありません")
        precondition(zip(stops, stops.dropFirst()).allSatisfy { $0.0 < $1.0 }, "段彩の標高が低い順ではありません")
        self.stops = stops.map { (elevation: $0.0, rgb: $0.1) }
    }

    /// 標高 `elevation` の色に、明るさ `brightness` を掛けた不透明な画素(0xAARRGGBB)。
    public func paint(_ elevation: Double, brightness: Double) -> UInt32 {
        let rgb: UInt32
        if let upper = stops.firstIndex(where: { $0.elevation >= elevation }) {
            if upper == 0 {
                rgb = stops[0].rgb
            } else {
                let low = stops[upper - 1]
                let high = stops[upper]
                rgb = Self.mix(low.rgb, high.rgb, (elevation - low.elevation) / (high.elevation - low.elevation))
            }
        } else {
            rgb = stops[stops.count - 1].rgb
        }
        func channel(_ shift: UInt32) -> UInt32 {
            UInt32(min(max((Double(rgb >> shift & 0xFF) * brightness).rounded(), 0), 255))
        }
        return 0xFF00_0000 | channel(16) << 16 | channel(8) << 8 | channel(0)
    }

    private static func mix(_ c0: UInt32, _ c1: UInt32, _ t: Double) -> UInt32 {
        func channel(_ shift: UInt32) -> UInt32 {
            UInt32((Double(c0 >> shift & 0xFF) * (1 - t) + Double(c1 >> shift & 0xFF) * t).rounded())
        }
        return channel(16) << 16 | channel(8) << 8 | channel(0)
    }

    /// 方位盤用の淡い段彩。低地は淡い緑、山地は淡い茶、3,000 m を超えると白に近づける。
    public static let dial = TerrainPalette([
        (0, 0xDCE9C9),
        (200, 0xE5ECC4),
        (500, 0xEEE8BE),
        (1000, 0xEDD9AE),
        (1500, 0xE2C3A0),
        (2000, 0xD4B39A),
        (2500, 0xCDB4A8),
        (3000, 0xDDD6D2),
        (3800, 0xF4F2F0),
    ])
}

/// 地形の画像の作り方(`TerrainRaster.plan`)。`samples` は格子の一辺の点の数、`level` は標高を求めるレベル。
public struct TerrainRasterPlan: Equatable, Sendable {
    public let level: TerrainLevel
    public let samples: Int
}

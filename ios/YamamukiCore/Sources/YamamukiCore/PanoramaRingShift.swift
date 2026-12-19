// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 前に計算した眺望の格子の段(`PanoramaRing`)の値(標高・地表の濃さ)を、近くへ動いた視点の同じ段に写して使い回す。
/// 外側の粗い段は、視点が少し動いても中身がほとんど変わらないので、作り直す時間(格子の計算と地表の読み込み)を省ける。
/// 新しい点の値は、前の格子の周りの 4 点から直線で求める。前の格子の外になる点(`missing`)は、計算し直す。
///
/// 写したものをさらに写すと少しずつぼやけるので、写すもとは、いつもその場で計算した段にする。Android の PanoramaRingShift と同じ。
public struct PanoramaRingShift: Sendable {
    public let ring: PanoramaRing
    /// 新しい点の、前の格子での位置のずれ(列・行、点の間隔が 1)。
    private let shiftA: Double
    private let shiftB: Double
    /// 前の格子の外になり、計算し直す点の番号(小さい順)。
    public let missing: [Int]

    /// 使い回す段の、点の間隔の下限(km)。これより細かい内側の段は、写すとぼやけるので毎回計算する。
    public static let minStepKm = 0.25

    /// 使い回せる視点の動きの上限(段の半径に対する割合)。
    public static let maxShiftRatio = 0.1

    private init(ring: PanoramaRing, shiftA: Double, shiftB: Double) {
        self.ring = ring
        self.shiftA = shiftA
        self.shiftB = shiftB
        let n = ring.samples
        var out: [Int] = []
        for b in 0..<n {
            for a in 0..<n where !Self.inside(Double(a) + shiftA, n) || !Self.inside(Double(b) + shiftB, n) {
                out.append(b * n + a)
            }
        }
        missing = out
    }

    /// 緯度 `fromLat`・経度 `fromLon` を視点に計算した段 `ring` を、視点 `toLat`・`toLon` で使い回すときの写し方。
    /// 段が細かすぎる(`minStepKm` 未満)か、動きが大きすぎる(半径の `maxShiftRatio` 倍を超える)ときは nil(計算し直す)。
    public static func of(_ ring: PanoramaRing, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double) -> PanoramaRingShift? {
        if ring.stepKm < minStepKm { return nil }
        let distance = GeoMath.distanceKm(fromLat, fromLon, toLat, toLon)
        if distance > ring.halfKm * maxShiftRatio { return nil }
        let bearing = GeoMath.bearingDeg(fromLat, fromLon, toLat, toLon) * .pi / 180
        // 新しい点は、前の視点から見て東へ distance·sin・北へ distance·cos ずれた所にある。行は北が上(番号が小さい)。
        return PanoramaRingShift(ring: ring, shiftA: distance * sin(bearing) / ring.stepKm, shiftB: -distance * cos(bearing) / ring.stepKm)
    }

    /// 前の格子の標高 `old` を写す。前の格子の外の点(`missing`)は NaN。周りにデータの無い点(NaN)があれば、いちばん近い点の値にする。
    public func heights(_ old: [Float]) -> [Float] {
        let n = ring.samples
        precondition(old.count == n * n, "標高の数が段と合わない")
        var out = [Float](repeating: .nan, count: n * n)
        forEachInside { i, a0, b0, fa, fb in
            let v00 = old[b0 * n + a0]
            let v10 = old[b0 * n + a0 + 1]
            let v01 = old[(b0 + 1) * n + a0]
            let v11 = old[(b0 + 1) * n + a0 + 1]
            if v00.isNaN || v10.isNaN || v01.isNaN || v11.isNaN {
                out[i] = old[(b0 + Int(fb.rounded())) * n + a0 + Int(fa.rounded())]
            } else {
                let top = Double(v00) * (1 - fa) + Double(v10) * fa
                let bottom = Double(v01) * (1 - fa) + Double(v11) * fa
                out[i] = Float(top * (1 - fb) + bottom * fb)
            }
        }
        return out
    }

    /// 前の格子の地表の濃さ `old`(0〜255)を写す。前の格子の外の点(`missing`)は 0。
    public func bytes(_ old: [UInt8]) -> [UInt8] {
        let n = ring.samples
        precondition(old.count == n * n, "地表の数が段と合わない")
        var out = [UInt8](repeating: 0, count: n * n)
        forEachInside { i, a0, b0, fa, fb in
            func v(_ a: Int, _ b: Int) -> Double { Double(old[b * n + a]) }
            let value = (v(a0, b0) * (1 - fa) + v(a0 + 1, b0) * fa) * (1 - fb) + (v(a0, b0 + 1) * (1 - fa) + v(a0 + 1, b0 + 1) * fa) * fb
            out[i] = UInt8(min(max(value.rounded(), 0), 255))
        }
        return out
    }

    /// 前の格子の内側の新しい点ごとに、番号と、前の格子の左上の点(列 a0・行 b0)と、その点からのずれを渡す。
    private func forEachInside(_ body: (_ i: Int, _ a0: Int, _ b0: Int, _ fa: Double, _ fb: Double) -> Void) {
        let n = ring.samples
        for b in 0..<n {
            let y = Double(b) + shiftB
            guard Self.inside(y, n) else { continue }
            let b0 = min(Int(y.rounded(.down)), n - 2)
            let fb = y - Double(b0)
            for a in 0..<n {
                let x = Double(a) + shiftA
                guard Self.inside(x, n) else { continue }
                let a0 = min(Int(x.rounded(.down)), n - 2)
                body(b * n + a, a0, b0, x - Double(a0), fb)
            }
        }
    }

    private static func inside(_ x: Double, _ n: Int) -> Bool { x >= 0 && x <= Double(n - 1) }
}

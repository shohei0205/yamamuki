// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 空撮の動画と飛行ベンチマーク(`BenchmarkFlight`)のカメラ。位置は、地形の中心から東・北へ何 m かと標高(m)。
public struct DroneCamera: Equatable, Sendable {
    public var east, north, altitudeM: Double
    /// 真北から時計回りの方位(°)と、水平から上向きの角度(°)。
    public var headingDeg, pitchDeg: Double
    /// 画面の幅に入る角度(°)。
    public var fovDeg: Double

    public init(east: Double, north: Double, altitudeM: Double, headingDeg: Double, pitchDeg: Double, fovDeg: Double) {
        self.east = east
        self.north = north
        self.altitudeM = altitudeM
        self.headingDeg = headingDeg
        self.pitchDeg = pitchDeg
        self.fovDeg = fovDeg
    }

    /// 距離(m)の 2 乗に掛けると、地球の丸みと光の屈折で下がって見える高さ(m)になる。眺望と同じ(`GeoMath.dropM`)。
    public static let dropPerM2 = GeoMath.dropM(1)

    /// カメラの前・右・上の向き(東、北、上)。
    public var axes: (forward: SIMD3<Double>, right: SIMD3<Double>, up: SIMD3<Double>) {
        let h = radians(headingDeg), p = radians(pitchDeg)
        return (SIMD3(sin(h) * cos(p), cos(h) * cos(p), sin(p)), SIMD3(cos(h), -sin(h), 0), SIMD3(-sin(h) * sin(p), -cos(h) * sin(p), cos(p)))
    }

    /// カメラから見た地点の位置(東、北、上。m)。
    public func relative(east e: Double, north n: Double, altitudeM z: Double) -> SIMD3<Double> {
        let x = e - east, y = n - north
        return SIMD3(x, y, z - altitudeM - (x * x + y * y) * Self.dropPerM2)
    }

    /// 地点が写る画面の位置(左上が原点。単位は `width`・`height` と同じ)。カメラの後ろなら nil。
    public func project(east e: Double, north n: Double, altitudeM z: Double, width: Double, height: Double) -> (x: Double, y: Double)? {
        let v = relative(east: e, north: n, altitudeM: z)
        let a = axes
        let depth = (v * a.forward).sum()
        guard depth > 1 else { return nil }
        let scale = width / 2 / tan(radians(fovDeg / 2)) / depth
        return (width / 2 + (v * a.right).sum() * scale, height / 2 - (v * a.up).sum() * scale)
    }
}

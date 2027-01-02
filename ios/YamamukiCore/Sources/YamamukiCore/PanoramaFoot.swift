// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望で、足もとの地形が景色を遮らないように下げる量。視点(`eyeM` m)は動かさず、視点から `radiusM` m 以内で `targetM` m より
/// 高い所をそこまで下げ、`radiusM` の 2 倍の距離までで元の高さへ戻す。もともと低い所は変えない。視点と足もとの両方よりはっきり高い所
/// (目の前の岩峰や、見上げる斜面)は景色そのものなので、高いほど下げる量を減らし、`keepFullM` m 以上高ければ下げない。
///
/// `targetM` は、視点を囲む円周の 8 方向の標高の中央値を、視点の `depthM`〜`clearanceM` m 下に収めた高さ。中央値を使うのは、
/// 一方向だけの深い谷や高い岩に引っ張られないため。標高の分かる方向が 4 つに満たなければ nil にし、地点ごとの標高から
/// 半径の 2 割を引いた高さを中央値の代わりに使う。
public struct PanoramaFoot: Sendable {
    /// 下げる深さの上限(視点からの高さの差、m)と、下げ切る半径(m)。
    public static let depthM = 10.0
    public static let radiusM = 100.0

    /// 周りが視点より高くても、視点の下に確保する空間(m)。
    public static let clearanceM = 2.0

    /// 下げる量を減らし始める、視点と足もとの高い方からの高さ(m)と、まったく下げなくなる高さ(m)。
    public static let keepStartM = 10.0
    public static let keepFullM = 30.0

    private static let directions = 8
    private static let minDirections = 4
    private static let fallbackRatio = 0.2

    /// 標高が正の地点で、足もとを下げるときに残す高さ(m)。
    private static let minLandM = 0.1

    /// 下げる範囲の端(km)。
    static let reachKm = radiusM * 2 / 1000

    public let eyeM: Double
    public let targetM: Double?
    private let keepBaseM: Double

    init(eyeM: Double, targetM: Double?, keepBaseM: Double? = nil) {
        self.eyeM = eyeM
        self.targetM = targetM
        self.keepBaseM = keepBaseM ?? eyeM
    }

    /// 視点から `distanceKm` km の地点の標高 `heightM` m を、下げたあとの標高。もとの標高が正なら 0 m までは下げない。
    public func lower(_ heightM: Double, distanceKm: Double) -> Double {
        let t = min(max((distanceKm * 1000 - Self.radiusM) / Self.radiusM, 0), 1)
        let rise = min(max((heightM - keepBaseM - Self.keepStartM) / (Self.keepFullM - Self.keepStartM), 0), 1)
        let weight = (1 - t * t * (3 - 2 * t)) * (1 - rise * rise * (3 - 2 * rise))
        let target = targetM ?? Self.clampTarget(eyeM, heightM - Self.radiusM * Self.fallbackRatio)
        // 標高が分からない所(NaN)は、比べても成り立たないのでそのまま返る。
        guard weight > 0, heightM > target else { return heightM }
        let lowered = heightM - (heightM - target) * weight
        return heightM > 0 ? max(lowered, min(heightM, Self.minLandM)) : lowered
    }

    private static func clampTarget(_ eyeM: Double, _ referenceM: Double) -> Double {
        min(max(referenceM, eyeM - depthM), eyeM - clearanceM)
    }

    /// `grid` の視点のまわりの標高から、視点の高さ `eyeM` m のときの下げ方を決める。
    public static func of(_ grid: PanoramaGrid, eyeM: Double) -> PanoramaFoot {
        // 地形の補間で足もとが視点より高くても、そこから突き出た岩峰だけを残す。
        let center = grid.heightAt(0, 0)
        let keepBaseM = center.isFinite ? max(eyeM, center) : eyeM
        let around = (0..<directions)
            .map { Double($0) * 2 * .pi / Double(directions) }
            .map { grid.heightAt(radiusM / 1000 * sin($0), radiusM / 1000 * cos($0)) }
            .filter { !$0.isNaN }
            .sorted()
        if around.count < minDirections { return PanoramaFoot(eyeM: eyeM, targetM: nil, keepBaseM: keepBaseM) }
        let median = (around[(around.count - 1) / 2] + around[around.count / 2]) / 2
        return PanoramaFoot(eyeM: eyeM, targetM: clampTarget(eyeM, median), keepBaseM: keepBaseM)
    }

    /// `grid` の足もとを下げた格子。もとの格子は変えない(標高の配列は、次の眺望に使い回すことがあるため)。
    public static func lowered(_ grid: PanoramaGrid, eyeM: Double) -> PanoramaGrid {
        let foot = of(grid, eyeM: eyeM)
        var heights = grid.heights
        for (k, ring) in grid.rings.enumerated() {
            let n = ring.samples
            for b in 0..<n {
                let north = ring.halfKm - Double(b) * ring.stepKm
                if abs(north) > reachKm { continue }
                for a in 0..<n {
                    let east = Double(a) * ring.stepKm - ring.halfKm
                    if abs(east) > reachKm { continue }
                    let i = b * n + a
                    heights[k][i] = Float(foot.lower(Double(heights[k][i]), distanceKm: hypot(east, north)))
                }
            }
        }
        return PanoramaGrid(rings: grid.rings, heights: heights, foot: foot, original: grid, limitKm: grid.limitKm)
    }
}

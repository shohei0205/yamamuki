// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 方位盤の平面図の計算。現在地を原点とし、端末を向けている方位を画面の上方向とする。
/// 距離は画面上で等倍(1km あたりの pt が一定)に表す。
public enum DialGeometry {
    public static let tapeSpanDeg = 60.0

    // 方位盤の縦の配置(pt)。描画・ジェスチャー・表示位置の計算で同じ値を使う。
    /// 画面上端のヘッダー(青空と山並み)の高さ。小さなバナー広告(320×50pt)が収まる高さにしておく。
    public static let headerHeight = 64.0
    /// ヘッダーの下に置く方位目盛りの高さ。
    public static let tapeHeight = 44.0
    /// 地図の上端。ヘッダーと方角表示の下に数値の表示を挟む。
    public static let chartTop = headerHeight + tapeHeight + 32
    /// 描画原点(双眼鏡)の画面下端からの高さの既定値。アプリは、下部中央の 2D/3D の切り替えの上に双眼鏡が載るよう、
    /// ボタンの高さから決めた値を各計算に渡す(`chartInsetFor(originBottom:)`)。
    public static let originBottom = 68.0

    /// 描画原点が画面下端から `originBottom` の高さにあるときの、画面の高さから地図上端〜描画原点の高さ(表示範囲の距離に当たる)を引いた残り。
    public static func chartInsetFor(originBottom: Double) -> Double { chartTop + originBottom }

    public static func swipedHeading(_ heading: Double, dx: Double, width: Double) -> Double {
        guard dx.isFinite, width.isFinite, width > 0 else { return heading }
        return Heading.normalize(heading - dx / width * tapeSpanDeg)
    }

    /// ピンチで変えられる表示範囲(現在地から画面上端までの距離)。
    public static let minRangeKm = 2.0
    public static let maxRangeKm = 640.0
    public static let defaultRangeKm = 15.0

    /// 山データを取得する半径の段階。画面の角は上端より遠いので、表示範囲より広く取る。
    private static let fetchRadiiKm = [20.0, 50.0, 120.0, 180.0, 240.0, 340.0, 450.0, 680.0, 900.0]
    private static let fetchMargin = 1.4

    private static let ringStepsKm = [0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0]

    /// 現在地から見た位置を画面上のオフセット(km 単位)に変換する。
    /// x は右が正、y は上(向いている方向)が正。
    public static func project(distanceKm: Double, bearingDeg: Double, headingDeg: Double) -> PlanOffset {
        let rel = radians(Heading.delta(headingDeg, bearingDeg))
        return PlanOffset(x: distanceKm * sin(rel), y: distanceKm * cos(rel))
    }

    /// ピンチの倍率を反映した表示範囲。指を広げる(zoom > 1)と近くを拡大する。
    public static func zoomedRange(_ rangeKm: Double, zoom: Double) -> Double {
        if zoom <= 0 || zoom.isNaN { return rangeKm }
        return min(max(rangeKm / zoom, minRangeKm), maxRangeKm)
    }

    /// 表示範囲に対して山データを取得する半径。段階的に広げ、少しの拡縮では取り直さない。
    public static func fetchRadiusKm(_ rangeKm: Double) -> Double {
        let needed = rangeKm * fetchMargin
        return fetchRadiiKm.first { $0 >= needed } ?? fetchRadiiKm.last!
    }

    /// 広域では手動に切り替える前から、端末内の全国分で山の配置を準備する。
    public static func prepareManualMap(_ rangeKm: Double) -> Bool { rangeKm >= 320 }

    /// 山が多い広域では、配置と山データを更新する間隔を最大 2 倍にする。
    public static func panLayoutStepDp(_ rangeKm: Double) -> Double {
        48 * min(2, max(1, rangeKm / 320))
    }

    /// 手動で広域を移動するときは、次に読み直すまでの分も先に読む。
    public static func panMarginKm(_ rangeKm: Double) -> Double {
        rangeKm > 40 ? rangeKm / 10 * min(2, max(1, rangeKm / 320)) : 0
    }

    /// 拡大・縮小の途中でも、前に読んだ範囲の余裕を超えて移動しない。
    public static func panRefetchKm(_ rangeKm: Double, loadedKm: Double) -> Double {
        max(1, min(panMarginKm(rangeKm), loadedKm - rangeKm * fetchMargin))
    }

    /// 距離の同心円の間隔。表示範囲内に 2〜5 本入るきりのよい値。
    public static func ringStepKm(_ rangeKm: Double) -> Double {
        ringStepsKm.last { rangeKm / $0 >= 2 } ?? ringStepsKm.first!
    }

    /// 同心円の距離ラベル(「500m」「5km」)。
    public static func ringLabel(_ distanceKm: Double) -> String {
        if distanceKm < 1 { return "\(Int((distanceKm * 1000).rounded()))m" }
        let km = distanceKm == floor(distanceKm) ? String(Int(distanceKm)) : String(distanceKm)
        return "\(km)km"
    }

    /// 画面上部の方位目盛り。向いている方位を中心に [spanDeg] の幅を [stepDeg] 刻みで返す。
    /// offsetDeg は中心からのずれ(右が正)。
    public static func tapeTicks(headingDeg: Double, spanDeg: Double, stepDeg: Int = 5) -> [TapeTick] {
        let half = spanDeg / 2
        var a = Int(ceil((headingDeg - half) / Double(stepDeg))) * stepDeg
        var ticks: [TapeTick] = []
        while Double(a) <= headingDeg + half {
            ticks.append(TapeTick(angleDeg: floorMod(a, 360), offsetDeg: Double(a) - headingDeg))
            a += stepDeg
        }
        return ticks
    }

    /// 画面の幅に入れる方位の幅 [spanDeg] に応じた目盛りの刻み(°)。30° 以下なら 1°、広ければ 5°。
    /// 幅は画面の画素数から割り戻すので、30° のつもりでも 30.000000000000004 になることがある。その誤差は見逃す。
    public static func tapeStepDeg(_ spanDeg: Double) -> Int { spanDeg <= 30.01 ? 1 : 5 }

    /// 目盛りの角度に対応する方位記号(N, NE, E, …)。45° の倍数以外は nil。
    public static func cardinalLabel(_ angleDeg: Int) -> String? {
        switch floorMod(angleDeg, 360) {
        case 0: return "N"
        case 45: return "NE"
        case 90: return "E"
        case 135: return "SE"
        case 180: return "S"
        case 225: return "SW"
        case 270: return "W"
        case 315: return "NW"
        default: return nil
        }
    }

    private static func floorMod(_ a: Int, _ n: Int) -> Int {
        let r = a % n
        return r < 0 ? r + n : r
    }
}

public struct PlanOffset: Hashable, Sendable {
    public let x: Double
    public let y: Double
    public init(x: Double, y: Double) { self.x = x; self.y = y }

    /// 北を上にした座標を、単位ベクトル forward の向きが上になるように回す。
    public func rotatedTo(_ forward: PlanOffset) -> PlanOffset {
        PlanOffset(x: x * forward.y - y * forward.x, y: x * forward.x + y * forward.y)
    }
}

public struct TapeTick: Hashable, Sendable {
    public let angleDeg: Int
    public let offsetDeg: Double
}

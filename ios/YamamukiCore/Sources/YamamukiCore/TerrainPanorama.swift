// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 同じ地形・地表データで作った下書きを再利用できる条件。
public struct PanoramaPreviewKey: Equatable, Sendable {
    let lat: Double
    let lon: Double
    let groundM: Double?
    let distanceKm: Int
    let gps: GpsAltitude?

    public init(lat: Double, lon: Double, groundM: Double?, distanceKm: Int, gps: GpsAltitude? = nil) {
        self.lat = lat
        self.lon = lon
        self.groundM = groundM
        self.distanceKm = distanceKm
        self.gps = gps
    }
}

/// 眺望の標高の格子の 1 段。視点を中心にした一辺 2×`halfKm` の正方形に、`samples` × `samples` の点を置く。
/// 点の位置は、視点からの距離と方位で決める(東へ e km・北へ n km の点は、方位 atan2(e, n) へ hypot(e, n) km 進んだ地点)。
/// Android の PanoramaRing と同じ。
public struct PanoramaRing: Hashable, Sendable {
    public let halfKm: Double
    public let samples: Int

    public init(halfKm: Double, samples: Int) {
        precondition(halfKm > 0 && samples >= 2, "格子の段の大きさ \(halfKm) km・\(samples) 点が正しくない")
        self.halfKm = halfKm
        self.samples = samples
        self.stepKm = halfKm * 2 / Double(samples - 1)
    }

    /// 点の間隔(km)。
    public let stepKm: Double
}

/// 眺望の画像の範囲。方位は北(x = 0)から時計回りに 360° を、仰角は `topDeg`(y = 0)から `bottomDeg` までを、
/// どちらも 1 画素 `degPerPx` 度で並べる。一部の方位だけの画像(`PanoramaDetail`)では、方位 `leftDeg`(x = 0)から時計回りに
/// `spanDeg` 度だけを並べる。Android の PanoramaView と同じ。
public struct PanoramaView: Equatable, Sendable {
    public let degPerPx: Double
    public let topDeg: Double
    public let bottomDeg: Double
    public let leftDeg: Double
    public let spanDeg: Double

    public init(degPerPx: Double = 0.06, topDeg: Double = 20, bottomDeg: Double = -15, leftDeg: Double = 0, spanDeg: Double = 360) {
        precondition(degPerPx > 0 && topDeg > bottomDeg && spanDeg > 0 && spanDeg <= 360, "眺望の範囲が正しくない")
        self.degPerPx = degPerPx
        self.topDeg = topDeg
        self.bottomDeg = bottomDeg
        self.leftDeg = leftDeg
        self.spanDeg = spanDeg
    }

    public var width: Int { Int((spanDeg / degPerPx).rounded()) }
    public var height: Int { Int(((topDeg - bottomDeg) / degPerPx).rounded()) }

    /// 方位 `bearingDeg` の画素の列(小数)。
    public func x(_ bearingDeg: Double) -> Double { Heading.normalize(bearingDeg - leftDeg) / degPerPx }

    /// 仰角 `elevationDeg` の画素の行(小数)。
    public func y(_ elevationDeg: Double) -> Double { (topDeg - elevationDeg) / degPerPx }
}

/// 視点のまわりの標高(m)。近いほど細かい段(`rings`、細かい順)を重ね、各段の点の標高を `heights` に持つ
/// (`TerrainPanorama.ringPoints` と同じ並び。求められない点は NaN)。足もとを下げた格子(`PanoramaFoot.lowered`)なら、下げ方を `foot` に持つ。
/// Android の PanoramaGrid と同じ。
public final class PanoramaGrid: @unchecked Sendable {
    // 拡大時だけ、32 点ごとの最高仰角・最後に見えた距離・直前の仰角を記録する。
    private let rayLock = NSLock()
    private var rayEye = Double.nan
    private var rays: [Double: [Double]] = [:]
    private var order: [Double] = []
    private var cursor = 0

    func ray(_ bearing: Double, eye: Double) -> [Double]? {
        rayLock.lock()
        defer { rayLock.unlock() }
        if rayEye != eye {
            rays.removeAll()
            order.removeAll()
            cursor = 0
            rayEye = eye
        }
        return rays[bearing]
    }

    func rememberRay(_ bearing: Double, eye: Double, ray: [Double]) {
        rayLock.lock()
        defer { rayLock.unlock() }
        guard rayEye == eye, rays[bearing] == nil else { return }
        if order.count == 4096 {
            rays.removeValue(forKey: order[cursor])
            order[cursor] = bearing
            cursor = (cursor + 1) % order.count
        } else {
            order.append(bearing)
        }
        rays[bearing] = ray
    }

    public let rings: [PanoramaRing]
    let heights: [[Float]]
    public let foot: PanoramaFoot?
    private let original: PanoramaGrid?
    /// 格子の端より手前でも、これより遠く(km)は描かない(「眺望の距離」)。
    let limitKm: Double
    /// 地形を描き、山名を出す最も遠い距離(km)。
    public let viewKm: Double

    public init(
        rings: [PanoramaRing], heights: [[Float]], foot: PanoramaFoot? = nil, original: PanoramaGrid? = nil,
        limitKm: Double = TerrainPanorama.maxDistanceKm
    ) {
        precondition(!rings.isEmpty && rings.count == heights.count, "格子の段と標高の数が合わない")
        for k in rings.indices {
            precondition(heights[k].count == rings[k].samples * rings[k].samples, "\(k) 段目の標高の数が合わない")
            if k > 0 { precondition(rings[k].halfKm > rings[k - 1].halfKm, "格子の段は細かい(狭い)順に並べる") }
        }
        self.rings = rings
        self.heights = heights
        self.foot = foot
        self.original = original
        self.limitKm = limitKm
        viewKm = min(limitKm, rings[rings.count - 1].halfKm)
    }

    /// 格子の外側の端(km)。
    public var reachKm: Double { rings[rings.count - 1].halfKm }

    /// 視点から東へ `eastKm`・北へ `northKm` の地点の標高(m)。その地点を含む最も細かい段の、周りの 4 点から直線で求める。
    /// 重みが 0 の点(格子点の上ならその点以外)は使わない。周りに求められない点があれば粗い段で求め直し、最も粗い段でも
    /// 求められなければ、求められた点だけで重みを割り直す。格子の外か、周りのどの点も求められなければ NaN。
    public func heightAt(_ eastKm: Double, _ northKm: Double) -> Double {
        let r = max(abs(eastKm), abs(northKm))
        for k in rings.indices {
            let ring = rings[k]
            if r > ring.halfKm { continue }
            let n = ring.samples
            let gx = (eastKm + ring.halfKm) / ring.stepKm
            let gy = (ring.halfKm - northKm) / ring.stepKm
            // 段の内側では格子座標が負にならないので、整数への変換で切り捨てられる。
            let a = min(Int(gx), n - 2)
            let b = min(Int(gy), n - 2)
            let fx = gx - Double(a)
            let fy = gy - Double(b)
            let i = b * n + a
            let (sum, weight, missing) = heights[k].withUnsafeBufferPointer { h -> (Double, Double, Bool) in
                // 格子の内側で 4 点とも標高があれば、点ごとの欠損判定と重みの判定を省く。
                // 端や欠損のある場所では、下で重みが正の点だけを使って計算し直す。
                if fx > 0 && fx < 1 && fy > 0 && fy < 1 {
                    let value = interpolate(h, i, n, fx, fy)
                    if !value.isNaN { return (value, 1, false) }
                }
                var sum = 0.0
                var weight = 0.0
                var missing = false
                // 眺望を作るあいだに何十万回も呼ばれるので、点の組を配列にせずに足す。
                func add(_ index: Int, _ w: Double) {
                    // 重みが 0 の点は、求められなくても結果に関わらない(NaN に 0 を掛けても NaN になるので外す)。
                    if w <= 0 { return }
                    let v = Double(h[index])
                    if v.isNaN {
                        missing = true
                    } else {
                        sum += v * w
                        weight += w
                    }
                }
                add(i, (1 - fx) * (1 - fy))
                add(i + 1, fx * (1 - fy))
                add(i + n, (1 - fx) * fy)
                add(i + n + 1, fx * fy)
                return (sum, weight, missing)
            }
            // 細かい段の端で求められない点があれば、粗い段で求め直す。
            if !missing { return sum / weight }
            if k == rings.count - 1 { return weight > 0 ? sum / weight : .nan }
        }
        return .nan
    }

    /// 視点から `distanceKm` km・方位 `bearingDeg` にある標高 `summitM` m の山頂を、足もとの地面に合わせて下げた標高。
    /// 地形データの山頂は公表の標高より低めなので、標高だけから下げる量を決めると、地面だけが大きく下がって札が浮くことがある。
    /// その地点の地面が下がった分は、必ず下げる。
    public func loweredSummitM(_ summitM: Double, distanceKm: Double, bearingDeg: Double) -> Double {
        guard let foot, let original else { return summitM }
        let east = distanceKm * sin(bearingDeg * .pi / 180)
        let north = distanceKm * cos(bearingDeg * .pi / 180)
        let drop = original.heightAt(east, north) - heightAt(east, north)
        let lowered = foot.lower(summitM, distanceKm: distanceKm)
        // 地面の標高が分からなければ(NaN)、山頂の標高だけで決める。
        return drop > 0 ? min(lowered, summitM - drop) : lowered
    }

    /// `ring` 段目の点のうち、標高が求められた点の割合(0〜1)。
    public func knownFraction(_ ring: Int) -> Double {
        let h = heights[ring]
        return Double(h.reduce(0) { $1.isNaN ? $0 : $0 + 1 }) / Double(h.count)
    }

    /// `eastKm`・`northKm` を含む最も細かい段の点の間隔(km)。格子の外なら最も粗い段の間隔。
    public func stepAt(_ eastKm: Double, _ northKm: Double) -> Double {
        let r = max(abs(eastKm), abs(northKm))
        return (rings.first { r <= $0.halfKm } ?? rings[rings.count - 1]).stepKm
    }

    /// 同じ方位を近くから順に調べ、一度外れた格子は次の距離で探し直さない。
    func rayHeights(_ east: Double, _ north: Double, _ distances: [Double]) -> [Double] {
        var result: [Double] = []
        result.reserveCapacity(distances.count)
        let extent = max(abs(east), abs(north))
        let reach = viewKm
        for (level, ring) in rings.enumerated() {
            let n = ring.samples
            heights[level].withUnsafeBufferPointer { h in
                while result.count < distances.count {
                    let d = distances[result.count]
                    if d > reach || d * extent > ring.halfKm { break }
                    let x = d * east, y = d * north
                    let gx = (x + ring.halfKm) / ring.stepKm
                    let gy = (ring.halfKm - y) / ring.stepKm
                    let a = min(Int(gx), n - 2), b = min(Int(gy), n - 2)
                    let fx = gx - Double(a), fy = gy - Double(b)
                    let value = fx > 0 && fx < 1 && fy > 0 && fy < 1
                        ? interpolate(h, b * n + a, n, fx, fy) : Double.nan
                    // 格子の端や欠損がある場所は、通常の補間に任せる。
                    result.append(value.isNaN ? heightAt(x, y) : value)
                }
            }
        }
        return result
    }

    private func interpolate(_ h: UnsafeBufferPointer<Float>, _ i: Int, _ n: Int, _ fx: Double, _ fy: Double) -> Double {
        let w00 = (1 - fx) * (1 - fy)
        let w10 = fx * (1 - fy)
        let w01 = (1 - fx) * fy
        let w11 = fx * fy
        let value = Double(h[i]) * w00 + Double(h[i + 1]) * w10
            + Double(h[i + n]) * w01 + Double(h[i + n + 1]) * w11
        return value / (w00 + w10 + w01 + w11)
    }

    func lighting(_ dx: Double, _ dy: Double, _ light: (Double, Double, Double)) -> Double {
        if dx.isNaN || dy.isNaN { return 1 }
        let lambert = (-dx * light.0 - dy * light.1 + light.2) / (dx * dx + dy * dy + 1).squareRoot()
        return min(max(lambert / light.2, 0), 1.6)
    }

    /// 東西南北の 4 点が同じ段に収まれば、段と格子の探索を 1 回で済ませる。
    func shade(_ east: Double, _ north: Double, _ light: (Double, Double, Double)) -> Double {
        let r = max(abs(east), abs(north))
        let k = rings.firstIndex { r <= $0.halfKm } ?? (rings.count - 1)
        let ring = rings[k]
        let half = ring.halfKm
        let s = ring.stepKm
        let scale = 2 * s * 1000
        if r + s < half && (k == 0 || r - s > rings[k - 1].halfKm) {
            let n = ring.samples
            let gx = (east + half) / s
            let gy = (half - north) / s
            let a = Int(gx)
            let b = Int(gy)
            let i = b * n + a
            let fx = gx - Double(a)
            let fy = gy - Double(b)
            // 丸めで隣の区画に入る格子線の近くでは、従来どおり各点の位置から求める。
            if fx > 1e-9, fx < 1 - 1e-9, fy > 1e-9, fy < 1 - 1e-9, a >= 1, a < n - 2, b >= 1, b < n - 2 {
                let value = heights[k].withUnsafeBufferPointer { h -> Double? in
                    let dx = interpolate(h, i + 1, n, (east + s + half) / s - Double(a + 1), fy)
                        - interpolate(h, i - 1, n, (east - s + half) / s - Double(a - 1), fy)
                    let dy = interpolate(h, i - n, n, fx, (half - (north + s)) / s - Double(b - 1))
                        - interpolate(h, i + n, n, fx, (half - (north - s)) / s - Double(b + 1))
                    return dx.isNaN || dy.isNaN ? nil : self.lighting(dx / scale, dy / scale, light)
                }
                if let value { return value }
            }
        }
        let dx = (heightAt(east + s, north) - heightAt(east - s, north)) / scale
        let dy = (heightAt(east, north + s) - heightAt(east, north - s)) / scale
        return lighting(dx, dy, light)
    }
}

/// GPS で測った標高(海抜, m)`altitudeM` と、その誤差の目安(m、約 68% の確からしさ)`accuracyM`。誤差が分からなければ nil。
public struct GpsAltitude: Equatable, Sendable {
    public let altitudeM: Double
    public let accuracyM: Double?

    public init(altitudeM: Double, accuracyM: Double?) {
        self.altitudeM = altitudeM
        self.accuracyM = accuracyM
    }
}

/// 地形データの標高から、視点から見た 360° の眺望の画像を作る(試作)。
///
/// 1. 視点のまわりの標高を、近いほど細かい格子(`rings`)で求めておく(`ringPoints` の地点の標高を `PanoramaGrid` にする)。
/// 2. 方位 1 列ごとに、視点から遠くへ向かって格子の標高をたどり、見上げる角度(地球の丸みと大気の屈折を考える)が
///    今までより高くなった所だけを塗る。手前の山に隠れる所は描かれない。
/// 3. 色は標高の段彩(地表データがあれば森林・水域で塗り分ける)と、北西から光を当てた陰影。遠いほど空の色にかすませる。手前の尾根の上端と稜線には線を引く。
///
/// 端末の向きを変えても描き直さず、画像を送って見せる前提。見えている山は `visiblePeaks` で求める。
/// Android の TerrainPanorama と同じ。
public enum TerrainPanorama {
    /// 標高を求める格子の段。半径 4 km を約 25 m、16 km を 100 m、48 km を 300 m、144 km を 1 km おき。
    public static let rings = [
        PanoramaRing(halfKm: 4, samples: 321), PanoramaRing(halfKm: 16, samples: 321),
        PanoramaRing(halfKm: 48, samples: 321), PanoramaRing(halfKm: 144, samples: 289),
    ]

    /// 下書きの画素の間隔だけに使う。標高の格子は本番と共通。
    public static let previewCoarseness = 4

    /// 地形の準備で 80 %、下書きの描画で 99 % まで進め、表示時に 100 % にする。
    public static func previewDrawProgress(_ fraction: Double) -> Double {
        0.8 + 0.19 * min(1, max(0, fraction))
    }

    /// 下書きと同じ上下の範囲で、北から全周を本番の解像度で描く。
    public static func fullView(_ draft: PanoramaView) -> PanoramaView {
        PanoramaView(topDeg: draft.topDeg, bottomDeg: draft.bottomDeg)
    }

    /// 設定で選べる、眺望を描く最も遠い距離(km)。短くすると早く作れる(PC で 30 km は 140 km の 5〜6 割の時間)。
    public static let distanceChoicesKm = [30, 50, 140, 200]

    /// 眺望を描く最も遠い距離の既定(km)。`rings` の広さ。
    public static let defaultDistanceKm = 140

    /// 200 km を選んだときの格子の段。`rings` の外側の段を、同じ 1 km おきのまま 204 km まで広げる。
    private static let farRings = Array(rings.dropLast()) + [PanoramaRing(halfKm: 204, samples: 409)]

    /// 最も遠い距離 `distanceKm` km までの眺望を作る格子の段。既定(`defaultDistanceKm`)なら `rings`、それより長ければ `farRings`。短ければ、
    /// `rings` の内側の 2 段(16 km まで)の外に、`distanceKm` km までの 1 段を置く(外側の 2 段の代わり)。Android と同じ。
    public static func ringsFor(distanceKm: Int) -> [PanoramaRing] {
        if distanceKm > defaultDistanceKm { return farRings }
        if distanceKm == defaultDistanceKm { return rings }
        let inner = Array(rings.prefix(2))
        return inner + [PanoramaRing(halfKm: max(Double(distanceKm), inner[inner.count - 1].halfKm + 4), samples: outerRingSamples)]
    }

    /// `ringsFor(distanceKm:)` で、距離を短くしたときの外側の段の点の数(50 km で約 300 m おき)。
    private static let outerRingSamples = 321

    /// 下書きの画像の範囲のもと。1 画素の角度を `previewCoarseness` 倍にする。
    public static let previewView = PanoramaView(degPerPx: PanoramaView().degPerPx * Double(previewCoarseness))

    /// 設定で選べる最も遠い距離(km)。
    public static let maxDistanceKm = 200.0

    /// 地面に立つ人の目の高さ(m)。
    public static let eyeHeightM = 1.6

    /// 視点を目の高さより上げる高さ(m)。地形データは平滑化と補間で山頂や尾根が実際より低くなりやすく、目の高さちょうどだと
    /// 足もとの地面が手前の景色を隠しすぎるので、少し高い所から見たように描く。
    public static let eyeLiftM = 2.0

    /// 視点の、地面からの高さ(m)。目の高さに `eyeLiftM` を足したもの。
    public static let eyeAboveGroundM = eyeHeightM + eyeLiftM

    /// GPS の標高が地形データよりこれだけ(m)以上高ければ、視点に GPS の標高を使う(`observerGroundM(terrainM:gps:)`)。
    public static let gpsRiseM = 30.0

    /// GPS の標高を視点に使うのに要る、地形データとの差の、誤差(`GpsAltitude.accuracyM`)に対する倍率。約 95% の確からしさにあたる。
    public static let gpsAccuracyRatio = 2.0

    /// たどり始める距離(km)と、距離に対する 1 歩の割合。
    static let startKm = 0.03
    /// 地図を貼った眺望の下端をなじませる行の数を、画像の高さのこの数分の 1 にする(`fadeFoot`)。
    private static let footFadeRows = 16
    static let stepRatio = 0.005
    static let minStepKm = 0.01

    /// 画像を描くときにたどり始める距離(km)と、近くでの距離に対する 1 歩の割合。`startKm` から描くと、それより手前の地面が
    /// どれも同じ地点の色になり、足もとに縦縞の帯が出るので、もっと近くから細かく描く。
    static let drawStartKm = 0.005
    static let nearStepRatio = 0.2

    // すべての方位で同じ距離をたどる。曲率と屈折の補正も先に求める。
    static let distances: [Double] = {
        var result: [Double] = []
        var d = drawStartKm
        while d <= maxDistanceKm {
            result.append(d)
            d += max(min(minStepKm, d * nearStepRatio), d * stepRatio)
        }
        return result
    }()
    static let drops = distances.map { GeoMath.dropM($0 * 1000) }

    /// 山頂の手前で、山頂より高い地形だけを隠すものとみなす範囲(距離に対する割合と最小、km)。
    private static let selfSlopeRatio = 0.03
    private static let selfSlopeMinKm = 0.3

    /// 山頂のすぐ手前で見ない範囲(格子の点の間隔に対する倍率と最小、km)。補間した山頂付近の斜面を除くため。
    private static let summitSteps = 1.5
    private static let summitMinKm = 0.05

    /// 山頂が隠れているとみなす、手前の地形の見上げる角度の差(°)。
    private static let visibleToleranceDeg = 0.1

    /// 山頂から視点の方へ下っていき、最も低い所からこれだけ(m)上り返したら、そこまでの最も低い地点を麓とみなす(`inspectPeak`)。
    private static let footRiseM = 100.0

    /// 眺望で山名の札を出す順の、タグ 1 つあたりの上乗せ(°)。`PanoramaPeak.priority`。
    public static let tagBonusDeg = 1.0

    /// 山頂の手前の、山頂より高いとみなす標高の差(m)。補間の誤差の分。
    private static let higherThanSummitM = 10.0

    /// 画像の上端の仰角の上限(度)。急な斜面の山頂も入るように広げるが、画像が大きくなりすぎないようにする。
    public static let maxTopDeg = 45.0

    /// 画像の下端の仰角の下限(度)。山頂から見下ろす斜面も入るように広げるが、画像が大きくなりすぎないようにする。
    public static let minBottomDeg = -60.0

    /// 陰影の、光の向き(北から時計回り、度)と高さ(度)。
    static let lightAzimuth = 315.0
    static let lightAltitude = 45.0

    /// 遠くがかすむ距離の目安(km)。この距離で約 63% 空の色に近づく。
    static let hazeKm = 45.0

    /// 眺望の画像の、空の画素(透明)。空は時間帯で色が変わるので、画面に出すときに画像の後ろへ描く(`PanoramaTone`)。
    public static let sky: UInt32 = 0

    /// 水面に映る空の割合の最大と、その割合が約 37% に減る見下ろす角度(°)。
    static let maxReflection = 0.5
    static let reflectionDeg = 2.0

    /// 稜線とみなす、手前の尾根と奥の地面の距離の差(km、距離に対する割合と最小)。
    static let ridgeRatio = 0.03
    static let ridgeMinKm = 0.15

    /// 段 `ring` の標高を求めるのに使うレベル。制御点の間隔が段の点の間隔より細かい段のうち最も粗い段
    /// (どの段も粗いときは最も細かい段)。段が無ければ nil。
    public static func ringLevel(_ levels: [TerrainLevel], ring: PanoramaRing, lat: Double) -> TerrainLevel? {
        let coarseFirst = levels.sorted { $0.z < $1.z }
        return coarseFirst.first { pointSpacing(z: $0.z, lat: lat) <= ring.stepKm * 1000 } ?? coarseFirst.last
    }

    /// ズーム `z` のタイルの、緯度 `lat` でのおおよその制御点の間隔(m)。
    private static func pointSpacing(z: Int, lat: Double) -> Double {
        TerrainData.worldWidthMetres * cos(lat * .pi / 180) / pow(2.0, Double(z)) / pointsPerTileSide
    }

    /// 1 枚のタイルの幅を、制御点のおおよその間隔で割った値。ズームを選ぶときの目安。
    private static let pointsPerTileSide = 64.0

    /// 段 `ring` の点の緯度経度。北西の角から行ごとに並べ、点ごとに緯度・経度の順に入れる(長さは点の数の 2 乗の 2 倍)。
    public static func ringPoints(lat: Double, lon: Double, ring: PanoramaRing) -> [Double] {
        let n = ring.samples
        var out = [Double](repeating: 0, count: n * n * 2)
        out.withUnsafeMutableBufferPointer { ringPoints(lat: lat, lon: lon, ring: ring, into: $0, fromRow: 0, untilRow: n) }
        return out
    }

    /// `ringPoints` の `fromRow` 行目から `untilRow` 行目(含まない)だけを `out`(長さは点の数の 2 乗の 2 倍)に書く。
    /// 行ごとに分けて並行に計算できる。Android の ringPoints の out・fromRow・untilRow と同じ。
    public static func ringPoints(
        lat: Double, lon: Double, ring: PanoramaRing, into out: UnsafeMutableBufferPointer<Double>, fromRow: Int, untilRow: Int
    ) {
        let n = ring.samples
        precondition(out.count == n * n * 2 && fromRow >= 0 && fromRow <= untilRow && untilRow <= n, "点の配列の大きさか行の範囲が正しくない")
        // 球面上の移動先を東西・南北の成分から直接求める。左右の点は緯度が同じで、経度の差は逆符号。
        let phi = lat * .pi / 180
        let lambda = lon * .pi / 180
        let s = sin(phi)
        let c = cos(phi)
        for b in fromRow..<untilRow {
            let north = ring.halfKm - Double(b) * ring.stepKm
            for a in 0..<((n + 1) / 2) {
                let east = Double(a) * ring.stepKm - ring.halfKm
                let d = sqrt(east * east + north * north)
                let angle = d / GeoMath.earthRadiusKm
                let scale = d == 0 ? 0 : sin(angle) / d
                let cosAngle = cos(angle)
                let sinLat = min(1, max(-1, s * cosAngle + c * scale * north))
                let delta = atan2(east * scale * c, cosAngle - s * sinLat)
                let i = (b * n + a) * 2
                let j = (b * n + n - 1 - a) * 2
                out[i] = asin(sinLat) * 180 / .pi
                out[j] = out[i]
                out[i + 1] = ((lambda + delta) * 180 / .pi + 540).truncatingRemainder(dividingBy: 360) - 180
                out[j + 1] = ((lambda - delta) * 180 / .pi + 540).truncatingRemainder(dividingBy: 360) - 180
            }
        }
    }

    /// 格子の標高 `rawM` を、眺望の地面の高さ(m)にする。負の標高とデータの外(NaN)は 0 m とみなす。描画・山の見え方・
    /// 稜線の目安で同じ高さを使う。
    public static func surfaceM(_ rawM: Double) -> Double { rawM.isNaN || rawM < 0 ? 0 : rawM }

    /// `grid` で眺望を作れるか。どれかの段に、標高の分かる点(陸)が 1 つでもあれば作れる。標高の分からない所は 0 m の平らな面とみなすので
    /// (色は地表データの水域で決める)、船の上や海の上空のように、視点のまわりが海だけでもよい。眺望の届く範囲に陸がまったく無い所(遠い沖、海外)では、
    /// 平らな面だけになるので作らない。
    public static func hasTerrain(_ grid: PanoramaGrid) -> Bool { grid.rings.indices.contains { grid.knownFraction($0) > 0 } }

    /// 登録標高がないときだけ、最初に取得した地形の標高を使う。
    public static func eyeAltitude(_ groundM: Double?, terrainM: Double) -> Double {
        guard let groundM, groundM.isFinite else { return eyeAltitude(surfaceM(terrainM)) }
        return eyeAltitude(groundM)
    }

    /// 地面の高さ `groundM` に立つ人の視点の高さ(m、`eyeAboveGroundM` を足す)。地面が分からなければ 0 m に立つとみなす。
    public static func eyeAltitude(_ groundM: Double?) -> Double {
        if let groundM, groundM.isFinite { return groundM + eyeAboveGroundM }
        return eyeAboveGroundM
    }

    /// 現在地から見るときの、視点の地面の高さ(m)。ふだんは地形データの標高 `terrainM` を使う。GPS の標高 `gps` がそれより
    /// `gpsRiseM` m 以上、かつ誤差の `gpsAccuracyRatio` 倍以上高いときは、`gps` を使う。粗い地形データでは小さな山が消えていて、視点が実際より大きく下がり、
    /// 手前の丘が遠くの山並みを隠すことがあるため。GPS の標高には誤差があるので、差が小さいとき、GPS の方が低いとき、
    /// 誤差が分からないときは使わない。
    public static func observerGroundM(terrainM: Double, gps: GpsAltitude?) -> Double {
        guard let gps, let accuracyM = gps.accuracyM, gps.altitudeM.isFinite, accuracyM.isFinite, accuracyM >= 0 else { return terrainM }
        let needed = max(gpsRiseM, accuracyM * gpsAccuracyRatio)
        return gps.altitudeM - surfaceM(terrainM) >= needed ? gps.altitudeM : terrainM
    }

    /// 眺望の画像全体(一辺 `view.width` × `view.height`、0xAARRGGBB)。
    public static func render(
        _ grid: PanoramaGrid, eyeM: Double, view: PanoramaView, palette: PanoramaPalette, cover: PanoramaCover? = nil,
        texture: PanoramaTexture? = nil
    ) -> [UInt32] {
        var out = [UInt32](repeating: 0, count: view.width * view.height)
        out.withUnsafeMutableBufferPointer { render(grid, eyeM: eyeM, view: view, palette: palette, into: $0, cover: cover, texture: texture) }
        return out
    }

    /// 眺望の画像のうち、列 `fromX`〜`untilX`(含まない)を `out`(一辺 `view.width` × `view.height`、0xAARRGGBB)に描く。
    /// 視点の目の高さは `eyeM`(m)。列ごとに分けて並行に描ける。
    /// `cover` があれば、地面を森林・水域で塗り分ける(無ければ標高だけで塗る)。`texture` があれば、その上に地図を貼る
    /// (地図の無い所は、下の地面の色が見える)。
    public static func render(
        _ grid: PanoramaGrid,
        eyeM: Double,
        view: PanoramaView,
        palette: PanoramaPalette,
        into out: UnsafeMutableBufferPointer<UInt32>,
        fromX: Int = 0,
        untilX: Int? = nil,
        cover: PanoramaCover? = nil,
        texture: PanoramaTexture? = nil,
        rememberRays: Bool = false, sequence: PanoramaSequence.Frame? = nil, markRidges: Bool = false,
        recordRidge: ((Int, Int) -> Void)? = nil
    ) {
        let width = view.width
        let height = view.height
        precondition(out.count == width * height, "画像の大きさが合わない")
        let maxKm = grid.viewKm
        let light = lightVector()
        let ridgeShade = texture?.ridgeShade ?? palette.ridgeShade
        // 範囲が空(fromX が untilX 以上)なら何も描かない(Android の until と同じ)。
        for x in fromX..<max(fromX, untilX ?? width) {
            for y in 0..<height { out[y * width + x] = sky }
            let bearing = (view.leftDeg + (Double(x) + 0.5) * view.degPerPx) * .pi / 180
            let se = sin(bearing)
            let ce = cos(bearing)
            // 方位ごとに正方形の段の境界までの距離を追う。手前から奥へ進むので段は戻らない。
            let axis = max(abs(se), abs(ce))
            var firstRing = 0
            var firstLayer = 0
            // 描いた中で最も上の行。これより上はまだ空。
            var top = height
            // 今までに見上げた最も高い角度と、それを更新した(地形が手前の尾根に隠れていなかった)最後の距離。
            // 稜線の判定は、画素の行に丸める前の角度で行う(同じ行に留まるあいだも距離を進める)。
            var maxAngle = -Double.infinity
            var lastVisibleKm = 0.0
            var pendingY = -1.0
            var pendingKm = 0.0
            // 1 つ手前の点の距離と、見上げる角度(手前の尾根に隠れていてもよい)。
            var previousKm = 0.0
            var previousAngle = -Double.infinity
            let column = sequence?.columns[x]
            let cached = column == nil && rememberRays ? grid.ray(bearing, eye: eyeM) : nil
            var recording: [Double] = []
            let record = column == nil && rememberRays && cached == nil
            if record { recording.reserveCapacity(distances.count / 32 * 3) }
            var sample = 0
            if let cached {
                var i = 0
                while i < cached.count && view.y(cached[i]) >= Double(height) { i += 3 }
                if i > 0 {
                    sample = i / 3 * 32
                    maxAngle = cached[i - 3]
                    lastVisibleKm = cached[i - 2]
                    previousAngle = cached[i - 1]
                    previousKm = distances[sample - 1]
                }
            }
            if let column { sample = column.first(view, height) }
            let end = column?.steps.count ?? distances.count
            while sample < end {
                let step = column?.steps[sample]
                let k = step?.index ?? sample
                let d = distances[k]
                if d > maxKm { break }
                let angle: Double
                if let step {
                    previousKm = k == 0 ? 0 : distances[k - 1]
                    previousAngle = step.before
                    angle = step.angle
                } else {
                    let raw = grid.heightAt(d * se, d * ce)
                    angle = degrees(atan2(surfaceM(raw) - eyeM - drops[k], d * 1000))
                }
                if angle >= maxAngle {
                    let row = Int(view.y(angle).rounded(.down))
                    // 奥の斜面が同じ行から見え始めたら、次の行に進むまで手前の尾根の高さを保つ。
                    if top < height && pendingY < 0 {
                        let ridge = step?.ridge ?? (d - lastVisibleKm > max(ridgeMinKm, lastVisibleKm * ridgeRatio))
                        if ridge {
                            pendingY = view.y(maxAngle)
                            pendingKm = lastVisibleKm
                        }
                    }
                    if row < top {
                        let start = max(row, 0)
                        // 手前の尾根の上端に線を引く(尾根に隠れていた区間が長く、奥の地面との距離が大きく離れているとき)。
                        // いちばん下の行は画面で下へ引き伸ばして足もとを塗り、そのとき 1 つ上の行の色も混ざることがあるので、下の 2 行には線を引かない(線のある列だけが縦の筋になるため)。
                        if pendingY >= 0 {
                            let level = ridgeOpacity(pendingKm)
                            recordRidge?(top, level)
                            ridgeLine(out, x, width, height, top, pendingY, false, fadedShade(ridgeShade, level), markRidges)
                            pendingY = -1.0
                        }
                        let near = previousKm * axis
                        while firstRing + 1 < grid.rings.count && near > grid.rings[firstRing].halfKm { firstRing += 1 }
                        if let texture {
                            while firstLayer + 1 < texture.layers.count && near > texture.layers[firstLayer].halfKm { firstLayer += 1 }
                        }
                        let neighbors = sequence?.neighbors
                        // 両端の画素は斜面の外にはみ出し得る。内側だけ一定の増分で進める。
                        let advance = sequence?.materials != nil && neighbors == nil && top - start >= 4 &&
                            previousAngle.isFinite && angle > previousAngle
                        let delta = advance ? (previousKm - d) * view.degPerPx / (angle - previousAngle) : 0
                        let stepEast = delta * se
                        let stepNorth = delta * ce
                        var rowKm = d
                        var east = d * se
                        var north = d * ce
                        for r in start..<top {
                            if let neighbors {
                                let shared = neighbors.color(r)
                                if shared != 0 {
                                    out[r * width + x] = shared
                                    continue
                                }
                            }
                            // 1 歩が何行にもなる斜面で同じ色が縦に続いて粗く見えないよう、行ごとの距離を、1 つ手前の点との間で
                            // 求め、その地点の色で塗る。
                            var rowDeg = angle
                            if advance && r > start + 1 && r < top - 1 {
                                rowDeg = view.topDeg - (Double(r) + 0.5) * view.degPerPx
                                rowKm += delta
                                east += stepEast
                                north += stepNorth
                            } else if previousAngle.isFinite && angle > previousAngle {
                                rowDeg = min(max(view.topDeg - (Double(r) + 0.5) * view.degPerPx, previousAngle), angle)
                                rowKm = previousKm + (d - previousKm) * (rowDeg - previousAngle) / (angle - previousAngle)
                                east = rowKm * se
                                north = rowKm * ce
                            }
                            let map = texture?.colorAt(east, north, first: firstLayer) ?? 0
                            if let prepared = sequence?.materials?.color(east, north, rowDeg, map, texture, first: firstRing), prepared != 0 {
                                out[r * width + x] = palette.hazed(prepared, haze(rowKm))
                                continue
                            }
                            let rowRaw = grid.heightAt(east, north)
                            let ground = surfaceM(rowRaw)
                            // 水面は地表データだけで判定する。標高が負の平野もある。
                            // 地図で完全に覆われる画素では、その下の地表の色を求めない。
                            let shade = rowRaw.isNaN ? 1.0 : grid.shade(east, north, light)
                            let color: UInt32
                            if let texture, map >> 24 == 255 {
                                color = palette.draped(0, map: map, sea: false, shade: shade, strength: texture.shadeStrength)
                            } else {
                                let land = cover?.valuesAt(east, north)
                                let water = land?.water ?? 0
                                let base = palette.surface(ground, sea: false, shade: shade, forest: land?.forest ?? .nan,
                                                           water: water, reflection: water > 0 ? reflection(rowDeg) : 0, gap: land?.gap ?? 0)
                                if let texture {
                                    color = palette.draped(base, map: map, sea: false, shade: shade, strength: texture.shadeStrength)
                                } else {
                                    color = base
                                }
                            }
                            out[r * width + x] = palette.hazed(color, haze(rowKm))
                        }
                        top = start
                    }
                    maxAngle = angle
                    lastVisibleKm = d
                    if top == 0 { break }
                }
                previousKm = d
                previousAngle = angle
                sample += 1
                if record && sample % 32 == 0 {
                    recording.append(maxAngle)
                    recording.append(lastVisibleKm)
                    recording.append(previousAngle)
                }
            }
            if record { grid.rememberRay(bearing, eye: eyeM, ray: recording) }
            // 空との境(稜線)にも線を引く。
            if top >= 1 && top < height {
                let level = ridgeOpacity(lastVisibleKm)
                recordRidge?(top, level)
                ridgeLine(out, x, width, height, top, view.y(maxAngle), true, fadedShade(ridgeShade, level), markRidges)
            }
        }
    }

    /// 視点(目の高さ `eyeM` m)から `distanceKm` 先・方位 `bearingDeg` の標高 `targetM` m の地点(山頂など)が、手前の地形に
    /// 隠れずに見えるか。1 つの地点だけを確かめるときに使う(アプリは山をまとめて `visiblePeaks` で調べる)。
    static func isVisible(_ grid: PanoramaGrid, eyeM: Double, distanceKm: Double, bearingDeg: Double, targetM: Double) -> Bool {
        var ray = PeakRay()
        return !inspectPeak(grid, eyeM: eyeM, distanceKm: distanceKm, bearingDeg: bearingDeg, targetM: targetM, ray: &ray).isNaN
    }

    /// 1 つの山を調べるときの、道のりの地点ごとの標高と、そこまでの見上げる角度の最大。山ごとに作り直さずに使い回す。
    private struct PeakRay {
        var heights: [Double] = []
        var nearest: [Double] = []

        init() {
            heights.reserveCapacity(1024)
            nearest.reserveCapacity(1024)
        }
    }

    /// 視点(目の高さ `eyeM` m)から `distanceKm` 先・方位 `bearingDeg` の標高 `targetM` m の山を 1 度たどるだけで、手前の地形に
    /// 隠れずに見えているかと、山として見えている高さ(°)を求める。隠れていれば(または格子の外なら)NaN。道のりの記録には `ray` を使い回す。
    ///
    /// 山頂までの地形の見上げる角度の最大が、山頂の角度を `visibleToleranceDeg` より超えたら隠れているとみなす(標高の補間の
    /// 誤差の分)。山のすぐ手前(`distanceKm` の 3% か 0.3 km の大きい方)は、その山自体の斜面のことが多いので、山頂より高い地形
    /// (手前の別の尾根)だけを数える。山頂の格子の点の間隔の 1.5 倍(最小 0.05 km)までは見ない。
    ///
    /// 見えている高さは、山頂の見上げる角度から、山の麓までの手前の地形(尾根や麓そのもの)を見る角度の最大を引いたもの。
    /// 麓は、山頂から視点の方へ下っていき、最も低い所から `footRiseM` m 上り返す手前の、最も低い地点とする。
    /// 目の前にそびえる山は大きく、遠くで頭だけ出ている山は小さくなる。山名の札を出す順(`PanoramaPeak.priority`)に使う。
    /// 麓より低く見える山は 0。Android と同じ。
    private static func inspectPeak(
        _ grid: PanoramaGrid,
        eyeM: Double,
        distanceKm: Double,
        bearingDeg: Double,
        targetM: Double,
        ray: inout PeakRay
    ) -> Double {
        if distanceKm > grid.viewKm { return .nan }
        let target = GeoMath.elevationAngleDeg(observerAltitudeM: eyeM, targetElevationM: targetM, distanceKm: distanceKm)
        let bearing = bearingDeg * .pi / 180
        let se = sin(bearing)
        let ce = cos(bearing)
        let selfSlope = distanceKm - max(selfSlopeMinKm, distanceKm * selfSlopeRatio)
        let until = distanceKm - max(summitMinKm, grid.stepAt(distanceKm * se, distanceKm * ce) * summitSteps)
        ray.heights.removeAll(keepingCapacity: true)
        ray.nearest.removeAll(keepingCapacity: true)
        var highest = -Double.infinity
        var d = startKm
        while d < until {
            let raw = grid.heightAt(d * se, d * ce)
            let h = surfaceM(raw)
            let angle = GeoMath.elevationAngleDeg(observerAltitudeM: eyeM, targetElevationM: h, distanceKm: d)
            if angle > target + visibleToleranceDeg && (d < selfSlope || h > targetM + higherThanSummitM) {
                return .nan
            }
            // 見えている高さには、データのある地点だけを使う。
            if !raw.isNaN {
                highest = max(highest, angle)
                ray.heights.append(h)
                ray.nearest.append(highest)
            }
            d += max(minStepKm, d * stepRatio)
        }
        // 地形が無い(すぐそばの山・データの外)ときは、山頂の角度を大きさとみなす。
        if ray.heights.isEmpty { return max(0, target) }
        let heights = ray.heights
        var foot = heights.count - 1
        for i in heights.indices.reversed() {
            if heights[i] < heights[foot] { foot = i }
            if heights[i] > heights[foot] + footRiseM { break }
        }
        return max(0, target - ray.nearest[foot])
    }

    /// `peaks` のうち、視点(目の高さ `eyeM` m)から手前の地形に隠れずに見える山と、その見上げる角度。標高の分からない山、
    /// 眺望の外の山、視点のすぐそば(0.05 km 以内)の山は除く。山名を出す順(`PanoramaPeak.priority` の高い順)に並べる。
    /// 山ごとに `isCancelled` を確かめ、取り消されたら残りの山を調べずに空の一覧を返す(山が多いと時間がかかるため)。
    /// `view` を渡すと、見上げる角度が眺望の画像の範囲の外になる山(足もとのすぐ近くの山など)も除く。
    public static func visiblePeaks(
        _ grid: PanoramaGrid, eyeM: Double, peaks: [NearbyMountain], view: PanoramaView? = nil, isCancelled: () -> Bool = { false }
    ) -> [PanoramaPeak] {
        var out: [PanoramaPeak] = []
        var ray = PeakRay()
        for p in peaks {
            if isCancelled() { return [] }
            guard let summit = p.mountain.elevationM, p.distanceKm >= 0.05 else { continue }
            // 足もとを下げた範囲の山は、札が地面から浮かないよう、山頂も下げる。
            let elevation = grid.loweredSummitM(summit, distanceKm: p.distanceKm, bearingDeg: p.bearingDeg)
            // 画像の範囲の外の山は、地形をたどる前に除く。
            let angle = GeoMath.elevationAngleDeg(observerAltitudeM: eyeM, targetElevationM: elevation, distanceKm: p.distanceKm)
            if let view, angle < view.bottomDeg || angle > view.topDeg { continue }
            // 見えているかと見えている高さを、1 度たどるだけで求める(山ごとに 2 度たどると、見える山が多い山頂で時間がかかるため)。
            let apparent = inspectPeak(grid, eyeM: eyeM, distanceKm: p.distanceKm, bearingDeg: p.bearingDeg, targetM: elevation,
                                       ray: &ray)
            if apparent.isNaN { continue }
            out.append(PanoramaPeak(peak: p, angleDeg: angle, apparentDeg: apparent))
        }
        return out.sorted { $0.priority > $1.priority }
    }

    /// 視点(目の高さ `eyeM` m)から見た、空との境(稜線)の見上げる角度の目安(°)。方位 `stepDeg` 度ごとに、遠くへ向かって
    /// 地形を見上げる角度の最大を求め、低い方から `fraction` の位置の値を返す(一部の方位の近い斜面に引っ張られないため)。
    /// 画面の地平線の高さを決めるのに使う(`PanoramaScreen.horizonY`)。どの方位も地形が無ければ NaN。Android と同じ。
    public static func skylineDeg(_ grid: PanoramaGrid, eyeM: Double, stepDeg: Double = 1, fraction: Double = 0.9) -> Double {
        skylineDeg(skylineAngles(grid, eyeM: eyeM, stepDeg: stepDeg), fraction: fraction)
    }

    /// `angles`(`skylineAngles`)の、低い方から `fraction` の位置の値。空なら NaN。
    public static func skylineDeg(_ angles: [Double], fraction: Double = 0.9) -> Double {
        guard !angles.isEmpty else { return .nan }
        let sorted = angles.sorted()
        return sorted[Int((Double(sorted.count - 1) * min(max(fraction, 0), 1)).rounded())]
    }

    /// 眺望の画像の範囲。`base` の上端より高い稜線(`angles` の最大)があれば、その山頂が切れないように上端を広げる
    /// (`maxTopDeg` まで)。足もとの地面を見下ろす角度 `lowestDeg`(`footBottomDeg`)が `base` の下端より深ければ、
    /// 山頂から見下ろす斜面が切れないように下端を広げる(`minBottomDeg` まで)。
    public static func fitView(_ angles: [Double], base: PanoramaView = PanoramaView(), lowestDeg: Double = .nan) -> PanoramaView {
        let top = angles.max().map { min(max(($0 + 1).rounded(.up), base.topDeg), max(base.topDeg, maxTopDeg)) } ?? base.topDeg
        let bottom = lowestDeg.isNaN
            ? base.bottomDeg
            : min(max((lowestDeg - 1).rounded(.down), min(base.bottomDeg, minBottomDeg)), base.bottomDeg)
        if top == base.topDeg && bottom == base.bottomDeg { return base }
        return PanoramaView(degPerPx: base.degPerPx, topDeg: top, bottomDeg: bottom)
    }

    /// 視点(目の高さ `eyeM` m)から方位 `stepDeg` 度ごとに、いちばん近い地面(たどり始める距離)を見る角度のうち、最も深い角度(°)。
    /// 画像の下端をここまで広げれば、足もとの斜面が切れない(`footBottomDeg`)。足もとを下げる前の格子(`PanoramaFoot`)で求める。
    /// 地形データがまったく無ければ NaN。
    public static func lowestGroundDeg(_ grid: PanoramaGrid, eyeM: Double, stepDeg: Double = 1) -> Double {
        var lowest = Double.nan
        var bearingDeg = 0.0
        while bearingDeg < 360 {
            let bearing = bearingDeg * .pi / 180
            let raw = grid.heightAt(startKm * sin(bearing), startKm * cos(bearing))
            if !raw.isNaN {
                let angle = GeoMath.elevationAngleDeg(observerAltitudeM: eyeM, targetElevationM: surfaceM(raw), distanceKm: startKm)
                if lowest.isNaN || angle < lowest { lowest = angle }
            }
            bearingDeg += stepDeg
        }
        return lowest
    }

    /// 視点(目の高さ `eyeM` m)から方位 `stepDeg` 度ごとに、足もとの地面(地面を下げる範囲の `PanoramaFoot.reachKm` km まで)を見上げる
    /// 角度の最大(足もとの地面の縁)を求め、そのうち最も低い角度(°)。画像の下端がこれより上だと、下端の行に、足もとの地面が写る方位と、
    /// その奥の谷や斜面が写る方位が混ざり、画面で下へ引き伸ばしたときに色の違う長方形に見える。描画と同じ、足もとを下げた格子
    /// (`PanoramaFoot.lowered`)で、描画と同じ地点をたどって求める。地形データがまったく無ければ NaN。
    static func footEdgeDeg(_ grid: PanoramaGrid, eyeM: Double, stepDeg: Double = 1) -> Double {
        var lowest = Double.nan
        var bearingDeg = 0.0
        while bearingDeg < 360 {
            let bearing = bearingDeg * .pi / 180
            let se = sin(bearing)
            let ce = cos(bearing)
            var edge = -Double.infinity
            var found = false
            var d = drawStartKm
            while d <= PanoramaFoot.reachKm {
                let raw = grid.heightAt(d * se, d * ce)
                if !raw.isNaN { found = true }
                edge = max(edge, GeoMath.elevationAngleDeg(observerAltitudeM: eyeM, targetElevationM: surfaceM(raw), distanceKm: d))
                d += max(min(minStepKm, d * nearStepRatio), d * stepRatio)
            }
            if found && (lowest.isNaN || edge < lowest) { lowest = edge }
            bearingDeg += stepDeg
        }
        return lowest
    }

    /// 画像の下端に入れる、足もとの地面を見下ろす角度(°)。いちばん近い地面を見る角度(`lowestGroundDeg`、足もとを下げる前の格子
    /// `measured`)と、足もとの地面の縁(`footEdgeDeg`、下げた格子 `lowered`)の、低い方。地形データがまったく無ければ NaN。
    public static func footBottomDeg(measured: PanoramaGrid, lowered: PanoramaGrid, eyeM: Double) -> Double {
        [lowestGroundDeg(measured, eyeM: eyeM), footEdgeDeg(lowered, eyeM: eyeM)].filter { !$0.isNaN }.min() ?? .nan
    }

    /// 眺望の画像 `pixels`(一辺 `view.width` × `view.height`、0xAARRGGBB)の、いちばん下の行の平均の色。
    /// 画面の下が画像の下端より下まであるとき、その部分を足もとの地面として一様に塗るのに使う(1 行を縦に引き伸ばすと、
    /// 列ごとの色の違いが縦縞になるため)。
    public static func footColor(_ pixels: [UInt32], view: PanoramaView) -> UInt32 {
        let width = view.width
        let row = (view.height - 1) * width
        var r = 0
        var g = 0
        var b = 0
        for x in 0..<width {
            let c = pixels[row + x]
            r += Int(c >> 16 & 0xFF)
            g += Int(c >> 8 & 0xFF)
            b += Int(c & 0xFF)
        }
        func avg(_ sum: Int) -> UInt32 { UInt32((sum + width / 2) / width) }
        return 0xFF00_0000 | avg(r) << 16 | avg(g) << 8 | avg(b)
    }

    /// 眺望の画像 `pixels` の下端を、いちばん下の行の平均の色(`footColor`)へなじませる。地図を貼った眺望に使う。
    /// 画面には画像の下端より下もいちばん下の行を引き伸ばして描くので、地図の線や文字の色があると、はっきりした縦縞になるため。
    public static func fadeFoot(_ pixels: inout [UInt32], view: PanoramaView) {
        fadeFoot(&pixels, view: view, base: view, foot: footColor(pixels, view: view))
    }

    /// `base` の眺望の一部を細かく描いた画像 `pixels`(範囲は `view`)を、`base` の画像と同じ高さで、足もとの色 `foot` へなじませる。
    public static func fadeFoot(_ pixels: inout [UInt32], view: PanoramaView, base: PanoramaView, foot: UInt32) {
        let bottomDeg = base.topDeg - Double(base.height) * base.degPerPx
        let fadeDeg = Double(max(1, base.height / footFadeRows)) * base.degPerPx
        for y in 0..<view.height {
            let t = min(1 - (view.topDeg - Double(y + 1) * view.degPerPx - bottomDeg) / fadeDeg, 1)
            // 端数の誤差で、なじませる範囲のすぐ上の行を塗り直さない。
            if t <= 1e-9 { continue }
            for p in (y * view.width)..<((y + 1) * view.width) { pixels[p] = PanoramaPalette.blend(pixels[p], foot, t * t * (3 - 2 * t)) }
        }
    }

    /// 視点(目の高さ `eyeM` m)から方位 `stepDeg` 度ごとに、遠くへ向かって地形を見上げる角度の最大(稜線の見上げる角度)。
    /// 地形データがまったく無い方位は除く。
    public static func skylineAngles(
        _ grid: PanoramaGrid, eyeM: Double, stepDeg: Double = 1, fromDeg: Int = 0, untilDeg: Int = 360
    ) -> [Double] {
        let maxKm = grid.viewKm
        var angles: [Double] = []
        var bearingDeg = Double(fromDeg)
        while bearingDeg < Double(untilDeg) {
            let bearing = bearingDeg * .pi / 180
            let se = sin(bearing)
            let ce = cos(bearing)
            // 距離が正なら傾きと仰角の大小は同じ。角度への変換は方位ごとに 1 回で済む。
            var bestSlope = -Double.infinity
            var bestKm = startKm
            var bestHeight = 0.0
            var found = false
            var d = startKm
            while d <= maxKm {
                let raw = grid.heightAt(d * se, d * ce)
                if !raw.isNaN { found = true }
                let height = surfaceM(raw)
                let meters = d * 1000
                let slope = (height - eyeM - GeoMath.dropM(meters)) / meters
                if slope > bestSlope {
                    bestSlope = slope
                    bestKm = d
                    bestHeight = height
                }
                d += max(minStepKm, d * stepRatio)
            }
            // 地形データがまったく無い方位は数えない(海やデータの外は 0 m とみなすが、どこにも無ければ目安にならない)。
            if found {
                angles.append(GeoMath.elevationAngleDeg(observerAltitudeM: eyeM, targetElevationM: bestHeight, distanceKm: bestKm))
            }
            bearingDeg += stepDeg
        }
        return angles
    }

    static func lightVector() -> (Double, Double, Double) {
        let azimuth = lightAzimuth * .pi / 180
        let altitude = lightAltitude * .pi / 180
        return (sin(azimuth) * cos(altitude), cos(azimuth) * cos(altitude), sin(altitude))
    }

    // 10 m ごとの霞を補間し、画素ごとの指数関数を省く。最大距離の次の点まで用意する。
    private static let hazeTable: [Double] = (0...(Int(maxDistanceKm * 100) + 1)).map {
        1 - exp(-Double($0) / (100 * hazeKm))
    }

    static func haze(_ distanceKm: Double) -> Double {
        let x = distanceKm * 100
        let i = Int(x)
        return hazeTable[i] + (hazeTable[i + 1] - hazeTable[i]) * (x - Double(i))
    }

    /// 水面に映る空の割合(0〜`maxReflection`)。見下ろす角度が浅い(遠い)水面ほど空を映して明るく、足もとの水面は暗い。
    /// `angleDeg` は水面を見る角度(見下ろすと負)。
    static func reflection(_ angleDeg: Double) -> Double { maxReflection * exp(-max(0, -angleDeg) / reflectionDeg) }

    // 通常の地表での黒の不透明度（%）。遠景でも線を残す。
    static func ridgeOpacity(_ km: Double) -> Int {
        let level: Double
        if km <= 1 { return 45 }
        else if km <= 10 { level = 45 - (km - 1) * 5 / 9 }
        else if km <= 30 { level = 40 - (km - 10) / 2 }
        else if km <= 50 { level = 30 - (km - 30) * 0.4 }
        else if km <= 100 { level = 22 - (km - 50) * 0.2 }
        else if km <= 140 { level = 12 - (km - 100) * 0.1 }
        else { return 8 }
        return Int(level.rounded())
    }

    static func fadedShade(_ shade: Double, _ level: Int) -> Double {
        level == 45 ? shade : 1 - (1 - shade) * Double(level) / 45
    }

    // 先頭行の端数を 1/64 画素刻みで記録する。空との境では透明度が地面の被覆率を兼ねる。
    static func ridgeLine(_ out: UnsafeMutableBufferPointer<UInt32>, _ x: Int, _ width: Int, _ height: Int,
                          _ top: Int, _ y: Double, _ sky: Bool, _ shade: Double, _ mark: Bool) {
        let q = max(0, min(63, Int(((y - Double(top)) * 64).rounded())))
        let p = top * width + x
        if mark {
            out[p] = (0 &- out[p]) &+ (UInt32(q + (sky && q > 0 ? 63 : 0)) << 24)
            return
        }
        if sky { out[p] = skyEdge(out[p], q) }
        let part = (1 - shade) * Double(q) / 64
        if top < height - 2 { out[p] = darken(out[p], sky ? shade : shade + part) }
        if top + 1 < height - 2 { out[p + width] = darken(out[p + width], shade) }
        if q != 0 && top + 2 < height - 2 { out[p + width * 2] = darken(out[p + width * 2], 1 - part) }
    }

    static func skyEdge(_ color: UInt32, _ q: Int) -> UInt32 {
        (color & 0xffffff) | (UInt32((255 * (64 - q) + 32) / 64) << 24)
    }

    static func darken(_ color: UInt32, _ factor: Double) -> UInt32 {
        func c(_ shift: UInt32) -> UInt32 { UInt32(min(max((Double(color >> shift & 0xFF) * factor).rounded(), 0), 255)) }
        return (color & 0xFF00_0000) | c(16) << 16 | c(8) << 8 | c(0)
    }
}

/// 眺望の色。地面は標高の段彩(`stops`、標高(m)と 0xRRGGBB の組を低い順)に陰影を掛け、遠いほど `haze` に近づける。
/// 地表データがあるときは、森林でない地面を `openStops`、森林を `forestStops` の段彩で塗り、森林の割合で混ぜる。
/// 海と水域は `sea` に、映り込む空の色 `skyHorizon` を混ぜる。空そのものは塗らない(`PanoramaTone`)。
/// Android の PanoramaPalette と同じ。
public struct PanoramaPalette: Sendable {
    private let plain, openColors, forested, darkest, brightest: [UInt32]
    let stops: [(elevation: Double, rgb: UInt32)]
    let openStops: [(elevation: Double, rgb: UInt32)]
    let forestStops: [(elevation: Double, rgb: UInt32)]
    let sea: UInt32
    let hazeColor: UInt32
    let skyHorizon: UInt32
    /// 陰影の強さ(0 で陰影なし)。
    let shadeStrength: Double
    /// 稜線の線の濃さ(色に掛ける倍率)。地図を貼ったときは `PanoramaTexture.ridgeShade` を使う。
    public let ridgeShade: Double

    public init(
        _ stops: [(Double, UInt32)], sea: UInt32, haze: UInt32, skyHorizon: UInt32,
        shadeStrength: Double = 0.55, ridgeShade: Double = 0.55,
        openStops: [(Double, UInt32)]? = nil, forestStops: [(Double, UInt32)]? = nil
    ) {
        for s in [stops, openStops ?? stops, forestStops ?? stops] {
            precondition(!s.isEmpty && zip(s, s.dropFirst()).allSatisfy { $0.0 < $1.0 }, "段彩の標高は低い順に並べる")
        }
        self.stops = stops.map { (elevation: $0.0, rgb: $0.1) }
        self.openStops = (openStops ?? stops).map { (elevation: $0.0, rgb: $0.1) }
        self.forestStops = (forestStops ?? stops).map { (elevation: $0.0, rgb: $0.1) }
        self.sea = sea
        hazeColor = haze
        self.skyHorizon = skyHorizon
        self.shadeStrength = shadeStrength
        self.ridgeShade = ridgeShade
        darkest = (0..<256).map { Self.scale(UInt32($0), 1 - shadeStrength) & 255 }
        brightest = (0..<256).map { Self.scale(UInt32($0), 1 + (1.6 - 1) * shadeStrength) & 255 }
        plain = Self.colors(self.stops)
        openColors = openStops == nil ? plain : Self.colors(self.openStops)
        forested = forestStops == nil ? plain : Self.colors(self.forestStops)
    }

    /// 標高 `elevationM` の地面の色。`sea` なら海の色。`shade` は明るさ(平らで 1)、`haze` はかすみの割合(0〜1)。
    /// `forest` は森林の割合(0〜1、地表データが無ければ NaN で標高だけで塗る)、`water` は水面として塗る割合(0〜1)。
    /// 水面(海を含む)には陰影を掛けず、`reflection`(0〜1)の割合で地平線の空の色を映す。
    public func ground(
        _ elevationM: Double, sea isSea: Bool, shade: Double, haze: Double,
        forest: Double = .nan, water: Double = 0, reflection: Double = 0
    ) -> UInt32 {
        hazed(surface(elevationM, sea: isSea, shade: shade, forest: forest, water: water, reflection: reflection), haze)
    }

    /// `color` を、かすみの割合 `haze`(0〜1)だけかすませる。
    func hazed(_ color: UInt32, _ haze: Double) -> UInt32 { Self.blend(color, hazeColor, haze) }

    /// 地面の色 `base` に、地図の色 `map`(0xAARRGGBB)を透明度に合わせて重ねる。海でなければ、地図に強さ `strength` の
    /// 陰影(`shade`)を掛ける。
    func draped(_ base: UInt32, map: UInt32, sea isSea: Bool, shade: Double, strength: Double) -> UInt32 {
        let alpha = map >> 24
        if alpha == 0 { return base }
        let color = isSea ? map : Self.scale(map, 1 + (shade - 1) * strength)
        return alpha == 255 ? color : Self.blend(base, color, Double(alpha) / 255)
    }

    /// かすませる前の地面の色。引数は `ground` と同じ。
    func surface(_ elevationM: Double, sea isSea: Bool, shade: Double, forest: Double, water: Double, reflection: Double, gap: Double = 0) -> UInt32 {
        // 水がない地面では反射色、森林率が両端のときは使わない側の段彩を省く。
        let waterColor = isSea || water > 0 ? Self.blend(sea, skyHorizon, min(max(reflection, 0), 1)) : 0
        if isSea || (water >= 1 && gap <= 0) { return waterColor }
        let base: UInt32
        if forest.isNaN {
            base = Self.elevationColor(stops, plain, elevationM)
        } else if forest <= 0 {
            base = Self.elevationColor(openStops, openColors, elevationM)
        } else if forest >= 1 {
            base = Self.elevationColor(forestStops, forested, elevationM)
        } else {
            base = Self.blend(Self.elevationColor(openStops, openColors, elevationM), Self.elevationColor(forestStops, forested, elevationM), forest)
        }
        let lit: UInt32
        switch shade {
        case 1: lit = base | 0xFF00_0000
        case 0: lit = Self.shaded(base, darkest)
        case 1.6: lit = Self.shaded(base, brightest)
        default: lit = Self.scale(base, 1 + (shade - 1) * shadeStrength)
        }
        let color = water > 0 ? Self.blend(lit, waterColor, water) : lit
        return gap > 0 ? Self.blend(color, Self.scale(PanoramaCover.dialGroundRGB, 1 + (shade - 1) * shadeStrength), gap) : color
    }

    private static func shaded(_ rgb: UInt32, _ table: [UInt32]) -> UInt32 {
        let red = table[Int((rgb >> 16) & 255)]
        let green = table[Int((rgb >> 8) & 255)]
        return 0xFF00_0000 | (red << 16) | (green << 8) | table[Int(rgb & 255)]
    }

    // 段彩の節が整数なら、1 m 区間の両端が同色のところは途中も同じ色になる。
    private static func colors(_ stops: [(elevation: Double, rgb: UInt32)]) -> [UInt32] {
        guard stops.allSatisfy({ $0.elevation == floor($0.elevation) }) else { return [] }
        return (0...4096).map { exactColor(stops, Double($0)) }
    }

    private static func elevationColor(_ stops: [(elevation: Double, rgb: UInt32)], _ table: [UInt32], _ elevationM: Double) -> UInt32 {
        if elevationM >= 0 && elevationM < Double(table.count - 1) {
            let i = Int(elevationM)
            if table[i] == table[i + 1] { return table[i] }
        }
        return exactColor(stops, elevationM)
    }

    private static func exactColor(_ stops: [(elevation: Double, rgb: UInt32)], _ elevationM: Double) -> UInt32 {
        if elevationM <= stops[0].elevation { return stops[0].rgb }
        for i in 1..<stops.count where elevationM <= stops[i].elevation {
            let lower = stops[i - 1]
            let upper = stops[i]
            return blend(lower.rgb, upper.rgb, (elevationM - lower.elevation) / (upper.elevation - lower.elevation))
        }
        return stops[stops.count - 1].rgb
    }

    private static func scale(_ rgb: UInt32, _ factor: Double) -> UInt32 {
        func c(_ shift: UInt32) -> UInt32 { UInt32(min(max((Double(rgb >> shift & 0xFF) * factor).rounded(), 0), 255)) }
        return 0xFF00_0000 | c(16) << 16 | c(8) << 8 | c(0)
    }

    static func blend(_ a: UInt32, _ b: UInt32, _ t: Double) -> UInt32 {
        func c(_ shift: UInt32) -> UInt32 {
            let v = Double(a >> shift & 0xFF) * (1 - t) + Double(b >> shift & 0xFF) * t
            return UInt32(min(max(v.rounded(), 0), 255))
        }
        return 0xFF00_0000 | c(16) << 16 | c(8) << 8 | c(0)
    }

    /// 方位盤の眺望の色。低い山は緑、2,000 m を超えると岩の茶、3,000 m を超えると雪の白に近づく。
    /// 地表データがあるときの、森林でない地面は、低い所は畑や草地の黄緑、森林限界(2,500 m 付近)より上は岩の灰褐色から
    /// 明るい灰色(雪は季節で変わるので塗らない)。森林は、低い所は広葉樹の緑、高い所は針葉樹の濃い緑、森林限界の近くは
    /// ハイマツの暗い緑。
    public static let view = PanoramaPalette(
        [(0, 0x7A9A6A), (800, 0x6E8F60), (1600, 0x7D8A64), (2300, 0x8C7F6E), (2800, 0xA59C96), (3300, 0xEDEDF0)],
        sea: 0x7FA3BE, haze: 0xB4C6DA, skyHorizon: 0xD8E6F2,
        openStops: [(0, 0xA7AE7C), (1000, 0x9CA673), (1900, 0x97986F), (2500, 0x938A7B), (3000, 0xA19C95), (3700, 0xC4C1BC)],
        forestStops: [(0, 0x62844C), (1000, 0x587C46), (1800, 0x4A6C40), (2500, 0x566A47)]
    )
}

/// 眺望で見えている山と、視点から見上げる角度(`angleDeg`、°)。Android の PanoramaPeak と同じ。
public struct PanoramaPeak: Equatable, Sendable {
    public let peak: NearbyMountain
    public let angleDeg: Double
    /// 山として見えている高さ(°)。山頂の見上げる角度から、山の麓までの手前の地形を見る角度の最大を引いたもの。
    public let apparentDeg: Double

    public init(peak: NearbyMountain, angleDeg: Double, apparentDeg: Double) {
        self.peak = peak
        self.angleDeg = angleDeg
        self.apparentDeg = apparentDeg
    }

    /// 山名を出す順。山として見えている高さ(`apparentDeg`)が大きいほど、タグ(「日本百名山」など)が多いほど先にする。
    /// 見上げる角度で決めると、山頂から見下ろす近くの山が、遠くで地平線に頭を出す山より後になるため。
    /// タグの上乗せは方位盤(`PeakLayout.tagBonusDeg`)より小さくし、遠くの有名な山が目の前の山より先にならないようにする。
    public var priority: Double { apparentDeg + TerrainPanorama.tagBonusDeg * Double(peak.mountain.tagCount) }
}

/// 眺望を画面に出すときの位置。画面の中央が方位 `headingDeg`、地平線(仰角 0°)が上から `horizonY` 画素で、
/// 1° を `pxPerDeg` 画素で描く。Android の PanoramaScreen と同じ。
public struct PanoramaScreen: Equatable, Sendable {
    public let widthPx: Double
    public let headingDeg: Double
    public let pxPerDeg: Double
    public let horizonY: Double
    public let verticalScale: Double

    public init(widthPx: Double, headingDeg: Double, pxPerDeg: Double, horizonY: Double, verticalScale: Double = 1) {
        self.widthPx = widthPx
        self.headingDeg = headingDeg
        self.pxPerDeg = pxPerDeg
        self.horizonY = horizonY
        self.verticalScale = verticalScale
    }

    /// 方位 `bearingDeg` の横の位置(画素)。正面から ±180° の範囲で、画面の外にもなる。
    public func x(_ bearingDeg: Double) -> Double { widthPx / 2 + Heading.delta(headingDeg, bearingDeg) * pxPerDeg }

    /// 仰角 `elevationDeg` の縦の位置(画素)。
    public func y(_ elevationDeg: Double) -> Double { horizonY - elevationDeg * pxPerDeg * verticalScale }

    /// 画面の幅に入る方位の幅(°)。
    public var fovDeg: Double { widthPx / pxPerDeg }

    /// 画面の幅に入れる方位の幅(°)の既定と範囲。既定は方位盤の目盛りと同じ 60°。
    public static let defaultFovDeg = 60.0
    public static let minFovDeg = 15.0
    public static let maxFovDeg = 120.0

    /// 縦画面で最初に出すときの、方位の幅(°)の下限(`initialFov`)。狭すぎると見える山が減るため。
    public static let minInitialFovDeg = 30.0

    /// 稜線が分からないときに地平線を置く高さ(画面の上からの割合)。
    public static let horizonRatio = 0.6

    /// 縦の強調の倍率。1 倍(強調しない)に固定している。遠くの山は見上げる角度が 1° 前後しかなく細い帯になるので、
    /// 以前は縦だけ伸ばしてタップで切り替えていたが、誤作動しやすいのでやめた。
    public static let verticalExaggeration = 1.0

    /// 稜線の目安(`TerrainPanorama.skylineDeg`)を置く高さ(画面の上からの割合)。上に山名の札を並べる余白を残す。
    public static let skylineRatio = 0.45

    /// 横画面プレビューで、稜線の目安を置く高さ。画面が低く、上部の方位目盛りの分だけ余白が狭いので、周りより高い山の山名の札が
    /// 上端を越えて消えないよう、縦画面より下げる。
    public static let landscapeSkylineRatio = 0.5

    /// 地平線を置ける高さの範囲(画面の上からの割合)。
    public static let minHorizonRatio = 0.35
    public static let maxHorizonRatio = 0.8

    /// 高さ `heightPx` の画面で、稜線の目安 `skylineDeg`(°)が `skylineRatio` の高さ(画面の上からの割合)に来るような地平線の位置(画素)。
    /// 縦は 1° を `verticalPxPerDeg` 画素で描く。`minHorizonRatio`〜`maxHorizonRatio` に収め、
    /// `skylineDeg` が NaN なら `horizonRatio` にする。
    public static func horizonY(
        heightPx: Double, verticalPxPerDeg: Double, skylineDeg: Double, skylineRatio: Double = PanoramaScreen.skylineRatio
    ) -> Double {
        guard !skylineDeg.isNaN else { return heightPx * horizonRatio }
        let y = heightPx * skylineRatio + skylineDeg * verticalPxPerDeg
        return min(max(y, heightPx * minHorizonRatio), heightPx * maxHorizonRatio)
    }

    /// 眺望を最初に出すときの方位の幅(°)。画像の下端(仰角 `bottomDeg`)が、画面の下端から `bottomInsetPx` の高さに来る幅を
    /// `minDeg`〜`maxDeg` に収める。平地では、山が細い帯になって足もとの一様な地面ばかりが見えるのを防ぐ。
    /// 地平線の高さは `horizonY` と同じ決め方で、拡大すると動く分も入れる。Android と同じ。
    public static func initialFov(
        widthPx: Double, heightPx: Double, bottomInsetPx: Double, skylineDeg: Double, bottomDeg: Double,
        verticalScale: Double = 1, minDeg: Double = minInitialFovDeg, maxDeg: Double = defaultFovDeg,
        skylineRatio: Double = PanoramaScreen.skylineRatio, perspective: Bool = true
    ) -> Double {
        let target = heightPx - bottomInsetPx
        // 方位の幅が狭いほど画像の下端は下がるので、下端が target を越えない最も狭い幅を二分探索で求める。
        func fits(_ fov: Double) -> Bool {
            let vertical = widthPx / fov * verticalScale
            let horizon = horizonY(heightPx: heightPx, verticalPxPerDeg: vertical, skylineDeg: skylineDeg, skylineRatio: skylineRatio)
            let focal = PanoramaPerspective.focalLength(widthPx, fov)
            let rise = perspective ? focal * tan(bottomDeg * .pi / 180) * verticalScale : bottomDeg * vertical
            return horizon - rise <= target
        }
        guard widthPx > 0, heightPx > 0, fits(maxDeg) else { return maxDeg }
        if fits(minDeg) { return minDeg }
        var narrow = minDeg
        var wide = maxDeg
        for _ in 0..<30 {
            let mid = (narrow + wide) / 2
            if fits(mid) { wide = mid } else { narrow = mid }
        }
        return wide
    }

    /// 画面の幅 `widthPx` に方位 `fovDeg` 度を入れるときの 1° あたりの画素。
    public static func pxPerDeg(widthPx: Double, fovDeg: Double) -> Double {
        widthPx / min(max(fovDeg, minFovDeg), maxFovDeg)
    }

    /// 手動モードで、横に `dxPx` 画素スワイプしたあとの向き。画面の幅 `widthPx` が方位の幅 `fovDeg` に当たる。
    /// 指を右へ動かすと景色も右へ動き、左(反時計回り)の方角を向く。
    public static func swipedHeading(_ headingDeg: Double, dxPx: Double, widthPx: Double, fovDeg: Double) -> Double {
        guard widthPx > 0, dxPx.isFinite else { return Heading.normalize(headingDeg) }
        return Heading.normalize(headingDeg - dxPx / pxPerDeg(widthPx: widthPx, fovDeg: fovDeg))
    }

    /// ピンチの倍率 `zoom` を反映した方位の幅。指を広げる(zoom > 1)と狭くなる(拡大する)。
    public static func zoomedFov(_ fovDeg: Double, zoom: Double) -> Double {
        guard zoom > 0, !zoom.isNaN else { return fovDeg }
        return min(max(fovDeg / zoom, minFovDeg), maxFovDeg)
    }
}

/// 現在地から作った眺望の地点から離れたか。離れたら、その地点を「現在地」とは呼ばない。Android の PanoramaOriginRule と同じ。
public enum PanoramaOriginRule {
    /// これ以上離れたら、離れたとみなす(km)。
    public static let leaveKm = 0.03

    /// 離れたあと、これ以内に戻ったら、戻ったとみなす(km)。境目で位置の誤差により行き来しないよう、`leaveKm` より近くする。
    public static let returnKm = 0.02

    /// 直前の判定 `wasLeft` と、今の現在地までの距離 `distanceKm` から決める。距離が分からないあいだは変えない。
    public static func left(wasLeft: Bool, distanceKm: Double?) -> Bool {
        guard let distanceKm else { return wasLeft }
        return wasLeft ? distanceKm > returnKm : distanceKm >= leaveKm
    }
}

/// 眺望の山名の札を、重ならないように選んで並べる。札は山頂の真上に置き、重なるときは 1 段ずつ上へずらす(`levels` 段まで)。
/// 上の余白が足りないときは、山頂が画面に見えていれば、段にこだわらず空いている所まで上下にずらす(山頂より下になることもある)。
/// どこにも置けない札は出さない。Android の PanoramaLabels と同じ。
public enum PanoramaLabels {
    /// 札の大きさ。`x` は山頂の横の位置、`bottom` は 0 段目の札の下端、`width`・`height` は札の大きさ、
    /// `peakY` は山頂の縦の位置(画素。省くと `bottom` と同じ)。
    public struct Candidate: Equatable, Sendable {
        public let x: Double
        public let bottom: Double
        public let width: Double
        public let height: Double
        public let peakY: Double

        public init(x: Double, bottom: Double, width: Double, height: Double, peakY: Double? = nil) {
            self.x = x
            self.bottom = bottom
            self.width = width
            self.height = height
            self.peakY = peakY ?? bottom
        }
    }

    /// 出す札。`index` は候補の番号、`bottom` は札の下端(画素)。`pointer` は、札から山頂へ線を引いて山頂に点を描くか。
    /// ほかの札が無くても山頂の上に札が収まらないほど拡大していて、札が山頂のすぐ下にあるときは、目の前のピークがその山だと
    /// 分かるので描かない。ほかの札に押されて山頂から離れたときは描く。
    public struct Placed: Equatable, Sendable {
        public let index: Int
        public let bottom: Double
        public let pointer: Bool

        public init(index: Int, bottom: Double, pointer: Bool = true) {
            self.index = index
            self.bottom = bottom
            self.pointer = pointer
        }
    }

    /// 札を重ねない範囲(画素)。上に重ねて置くボタンなど。
    public struct Area: Equatable, Sendable {
        public let left: Double
        public let top: Double
        public let right: Double
        public let bottom: Double

        public init(left: Double, top: Double, right: Double, bottom: Double) {
            self.left = left
            self.top = top
            self.right = right
            self.bottom = bottom
        }
    }

    /// 札で隠したくない山頂の位置(画素)。
    public struct Summit: Equatable, Sendable {
        public let x: Double
        public let y: Double

        public init(x: Double, y: Double) {
            self.x = x
            self.y = y
        }
    }

    /// 札 `box` が山頂 `summit` を隠すか。山頂のすぐ横やすぐ下(札の高さの `summitClearRatio` 倍まで)に札があるときも、
    /// 山頂の周りの稜線が隠れるので、隠すとみなす。札が山頂より上にあれば、近くても隠さない。
    static func covers(_ box: Area, _ summit: Summit) -> Bool {
        let reach = (box.bottom - box.top) * summitClearRatio
        return summit.x > box.left - reach && summit.x < box.right + reach && summit.y > box.top - reach && summit.y < box.bottom
    }

    /// 札 `candidate` で隠したくない山頂。`summits` から、その札の山の山頂を除く。
    static func others(_ summits: [Summit], _ candidate: Candidate) -> [Summit] {
        summits.filter { $0.x != candidate.x || $0.y != candidate.peakY }
    }

    /// (`x`, `y`) から `reach` 画素以内にある `boxes` のうち、最も近いものの番号。無ければ nil。同じ近さなら先のものを選ぶ。
    public static func nearest(_ boxes: [Area], x: Double, y: Double, reach: Double) -> Int? {
        // 隣り合う札では、まわりの受ける範囲が重なる。先に見つけた札ではなく、近い方を選ぶ。
        func distance(_ box: Area) -> Double {
            hypot(max(box.left - x, 0, x - box.right), max(box.top - y, 0, y - box.bottom))
        }
        guard let index = boxes.indices.min(by: { distance(boxes[$0]) < distance(boxes[$1]) }),
              distance(boxes[index]) <= reach else { return nil }
        return index
    }

    /// 計算の誤差で、ちょうど `place` の gap だけ離れた札を重なっているとみなさないための余裕(画素)。
    private static let slack = 1e-6

    /// ほかの山の山頂から札を離す距離の、札の高さに対する割合。山頂の点と、その周りの稜線の形が見えるようにする。
    private static let summitClearRatio = 0.25

    /// 山頂のすぐ下から、札とすきまの何段分までのずれなら、線が無くてもどの山の札か分かるとみなすか。
    private static let nearSteps = 1.5

    /// `candidates`(出す順)から、互いに `gap` 画素以上離れるように最大 `maxCount` 枚を選ぶ。画面の横幅 `widthPx` の外に
    /// はみ出す札は出さない。縦は `minTop`(上の方位の目盛りの下端)から `maxBottom`(下のボタンの上端)までに収める。
    /// `avoid` の範囲からも `gap` 画素以上離す。山頂が `visibleTop` より上にある山は、画面に見えていないので上下にずらさない。
    /// `summits` の山頂は、ほかの山の札でなるべく隠さない。隠さずに置ける所が無ければ、隠れても札を出す。
    public static func place(
        _ candidates: [Candidate], widthPx: Double, maxCount: Int, levels: Int = 3, gap: Double = 4,
        minTop: Double = -.infinity, maxBottom: Double = .infinity, avoid: [Area] = [], visibleTop: Double = -.infinity,
        summits: [Summit] = []
    ) -> [Placed] {
        var boxes = avoid
        var out: [Placed] = []
        for (index, c) in candidates.enumerated() {
            if out.count >= maxCount { break }
            let left = c.x - c.width / 2
            let right = c.x + c.width / 2
            if left < 0 || right > widthPx { continue }
            // 横に重なる札とボタンだけを、縦の位置を決めるときに見る。
            let near = boxes.filter { $0.left < right + gap && left - gap < $0.right }
            let otherSummits = others(summits, c)
            let step = c.height + gap
            // 上端に付けたときと、山頂の下に(上に置くときと同じだけ離して)置いたときの、札の下端。
            let topmost = minTop + c.height
            let below = max(minTop, c.peakY + (c.peakY - c.bottom)) + c.height
            let blockedByTop = c.bottom - Double(levels - 1) * step - c.height < minTop
            // 札の下端の位置を探す。`clear` なら、ほかの山の山頂を隠す所を除く。
            func find(clear: Bool) -> Double? {
                func fits(_ bottom: Double) -> Bool {
                    let top = bottom - c.height
                    if top < minTop - slack || bottom > maxBottom + slack { return false }
                    let box = Area(left: left, top: top, right: right, bottom: bottom)
                    if clear, otherSummits.contains(where: { covers(box, $0) }) { return false }
                    return !near.contains { $0.top < bottom + gap - slack && top - gap + slack < $0.bottom }
                }
                let stacked = (0..<max(levels, 0)).map { c.bottom - Double($0) * step }
                if let spot = stacked.first(where: fits) { return spot }
                guard blockedByTop, c.peakY >= visibleTop, c.peakY <= maxBottom else { return nil }
                // 上端に付けても山頂にかかる(または山頂がそれより上にある)ときは、山頂の下に置く。
                let anchor = c.bottom >= topmost ? c.bottom : (topmost <= c.peakY ? topmost : below)
                // ほかの札のすぐ上・すぐ下も候補にし、山頂の上、山頂の下、山頂にかかる所の順に、本来の位置に最も近い所へ置く。
                var spots: [Double] = [anchor, below]
                for box in near {
                    spots.append(box.top - gap)
                    spots.append(box.bottom + gap + c.height)
                }
                func rank(_ spot: Double) -> Int { spot <= c.peakY ? 0 : (spot - c.height >= c.peakY ? 1 : 2) }
                let usable = spots.filter { abs($0 - anchor) <= Double(levels) * step + slack && fits($0) }
                return usable.min { (rank($0), abs($0 - anchor)) < (rank($1), abs($1 - anchor)) }
            }
            let bottom = (otherSummits.isEmpty ? nil : find(clear: true)) ?? find(clear: false)
            if let bottom {
                boxes.append(Area(left: left, top: bottom - c.height, right: right, bottom: bottom))
                let pointer = topmost <= c.peakY + slack || abs(bottom - below) > nearSteps * step
                out.append(Placed(index: index, bottom: bottom, pointer: pointer))
            }
        }
        return out
    }
}

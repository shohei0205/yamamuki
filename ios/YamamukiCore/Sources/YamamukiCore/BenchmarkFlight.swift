// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 飛行ベンチマークのカメラの動き。眺望の地点(格子の中心)のまわりを、遠景が見える高い所から回り込みながら降りて近づき、
/// また高い所へ戻る。`seconds` 秒で 1 周し、終わりが始まりにつながるので、止めるまで繰り返せる。
/// Android の BenchmarkFlight と同じ。
public struct BenchmarkFlight: Sendable {
    /// 1 周の長さ(秒)。
    public static let seconds = 60.0

    /// 中心からの水平の距離(m)と、中心の地面からの高さ(m)。始まりと、いちばん近づいたとき。
    static let farM = 6000.0, farAboveM = 3500.0
    static let nearM = 1800.0, nearAboveM = 600.0

    /// 近さを何段に分けて、山にぶつからないかを調べるか。
    private static let nearSteps = 20
    /// 地面とのあいだに必ずあける高さ(m)。
    static let clearanceM = 200.0
    /// 中心を画面の中央より下に写し、遠景を入れるために、中心より上を向く角度(°)。
    static let tiltDeg = 12.0
    /// 下を向く角度の上限(°)。高く飛ぶときも、地平線を画面に残す。
    static let lowestPitchDeg = -20.0
    /// 画面の短い辺に入る角度(°)。
    static let shortSideFovDeg = 42.0

    /// 中心の地面の標高(m)。
    public let centerM: Double
    /// まわりの山にぶつからず、中心が隠れないように、全体を持ち上げた高さ(m)。
    public let liftM: Double
    private let startDeg: Double

    /// `headingDeg` は、始まりにカメラが向く方位(°)。`groundM` は、中心から東・北へ何 m かの地点の標高(m)を返す。
    public init(headingDeg: Double, groundM: (_ east: Double, _ north: Double) -> Double) {
        startDeg = headingDeg + 180
        centerM = groundM(0, 0)
        var lift = 0.0
        // スワイプでどの向きへも回れるので、近さごとに全方位を調べる。
        for step in 0...Self.nearSteps {
            for bearing in 0..<360 {
                let p = Self.point(near: Double(step) / Double(Self.nearSteps), bearingDeg: Double(bearing))
                for k in 4...10 {
                    // カメラ(1)から中心(0)までの見通しのうち、中心寄りの 4 割は、地点そのものの山なので調べない。
                    let f = Double(k) / 10
                    let need = groundM(p.east * f, p.north * f) + Self.clearanceM * f - (centerM + p.above * f)
                    lift = max(lift, need / f)
                }
            }
        }
        liftM = lift
    }

    /// 近さ `near`(0 が始まり、1 がいちばん近づいたとき)と、中心から見た方位 `bearingDeg`(°)での、中心から東・北への距離と高さ(m)。
    private static func point(near: Double, bearingDeg: Double) -> (east: Double, north: Double, above: Double) {
        let radius = farM + (nearM - farM) * near
        let bearing = radians(bearingDeg)
        return (radius * sin(bearing), radius * cos(bearing), farAboveM + (nearAboveM - farAboveM) * near)
    }

    /// 画面の幅に入る角度(°)。`aspect` は画面の幅÷高さ。
    public static func fovDeg(aspect: Double) -> Double {
        2 * degrees(atan(tan(radians(shortSideFovDeg / 2)) * max(1, aspect)))
    }

    /// 始めてから `time` 秒のカメラ。`aspect` は画面の幅÷高さ、`turnDeg` は飛行の道筋から時計回りに回した角度(°)。
    public func camera(at time: Double, aspect: Double, turnDeg: Double = 0) -> DroneCamera {
        let lap = time / Self.seconds
        let t = lap - lap.rounded(.down)
        let p = Self.point(near: (1 - cos(2 * .pi * t)) / 2, bearingDeg: startDeg + 360 * t + turnDeg)
        let altitude = centerM + p.above + liftM
        let flat = hypot(p.east, p.north)
        let toCenter = degrees(atan2(centerM - altitude - GeoMath.dropM(flat), flat))
        return DroneCamera(
            east: p.east, north: p.north, altitudeM: altitude,
            headingDeg: Heading.normalize(degrees(atan2(-p.east, -p.north))),
            pitchDeg: max(toCenter + Self.tiltDeg, Self.lowestPitchDeg), fovDeg: Self.fovDeg(aspect: aspect))
    }
}

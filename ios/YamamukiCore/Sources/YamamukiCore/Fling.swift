// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 境界を越えて引いた距離。上下は画面上の距離、拡縮は倍率の自然対数で扱う。
public struct EdgePull: Equatable {
    public let distance: Double
    public let anchor: PlanOffset?
    public init(_ distance: Double = 0, anchor: PlanOffset? = nil) {
        self.distance = distance
        self.anchor = anchor
    }

    /// 指を戻すときは、境界の外に出た分を先に戻す。
    public func move(_ delta: Double, range: ClosedRange<Double>) -> (Double, EdgePull) {
        guard delta.isFinite, range.lowerBound < range.upperBound else { return (0, EdgePull()) }
        let requested = distance + delta
        let applied = min(max(requested, range.lowerBound), range.upperBound)
        return (applied, EdgePull(requested - applied))
    }

    public func zoom(_ factor: Double, span: Double, panorama: Bool, midpoint: PlanOffset? = nil) -> (Double, EdgePull) {
        guard factor > 0, factor.isFinite else { return (1, self) }
        let near = panorama ? PanoramaScreen.minFovDeg : DialGeometry.minRangeKm
        let far = panorama ? PanoramaScreen.maxFovDeg : DialGeometry.maxRangeKm
        let (step, pull) = move(log(factor), range: log(span / far)...log(span / near))
        // 限界に着いたときの指の中点を、戻り切るまで拡縮の中心にする。
        return (exp(step), pull.distance == 0 ? pull : EdgePull(pull.distance, anchor: anchor ?? midpoint))
    }

    /// 引くほど重くし、表示上のずれを limit 以内に抑える。
    public func offset(limit: Double) -> Double { limit > 0 ? distance / (1.5 + abs(distance) / limit) : 0 }
    public var scale: Double { exp(offset(limit: 0.24)) }
    public static let returnS = 0.45

    /// 拡縮しても中点の下の地図が動かないよう、描画原点を補正する。
    public func mapShift() -> PlanOffset {
        guard let anchor else { return PlanOffset(x: 0, y: 0) }
        return PlanOffset(x: anchor.x * (1 - scale), y: anchor.y * (1 - scale))
    }

    /// 境界に着いた速さを引き継ぎ、臨界減衰で戻す。
    public func returning(seconds: Double, speed: Double) -> EdgePull {
        guard seconds < Self.returnS else { return EdgePull() }
        let v = speed * distance > 0 ? speed : 0
        let t = 24 * seconds
        return EdgePull((distance * (1 + t) + v * seconds) * exp(-t), anchor: anchor)
    }
}

/// 二本指を置いてからの回転を追い、拡縮の限界では小さなねじれだけを無視する。
public struct MapRotation {
    private var totalDeg = 0.0
    private var rotating = false

    public init() {}

    public mutating func step(_ angle: Double, pull: EdgePull) -> Double {
        guard angle.isFinite else { return 0 }
        totalDeg += angle
        // 一度回し始めたら、限界に達したり逆向きに回したりしても止めない。
        if abs(totalDeg) >= 3 { rotating = true }
        return pull.distance == 0 || rotating ? angle : 0
    }
}

/// ドラッグ中の指の位置から、離したときの速さを求める。位置は pt(Android は dp)、時刻は秒。
public struct SwipeVelocity {
    /// 速さを求めるのに使う、直近の時間(秒)。長いと、加速しながら離したときに実際より遅くなる。
    private static let windowS = 0.05

    /// 最後に動いてからこれだけ(秒)たって離したら、止めてから離したとみなす。
    private static let stillS = 0.05

    private var samples: [(time: Double, x: Double, y: Double)] = []

    public init() {}

    public mutating func add(timeS: Double, x: Double, y: Double) {
        samples.append((timeS, x, y))
        // 指の位置が届く間隔が `windowS` より長くても速さを求められるよう、最後の 2 点は残す。
        while samples.count > 2 && samples[0].time < timeS - Self.windowS { samples.removeFirst() }
    }

    /// 時刻 `timeS` に指を離したときの速さ(1 秒あたり)。離す前に指を止めていたら 0。
    public func at(timeS: Double) -> PlanOffset {
        guard let first = samples.first, let last = samples.last else { return PlanOffset(x: 0, y: 0) }
        let elapsed = last.time - first.time
        if elapsed <= 0 || timeS - last.time > Self.stillS { return PlanOffset(x: 0, y: 0) }
        return PlanOffset(x: (last.x - first.x) / elapsed, y: (last.y - first.y) / elapsed)
    }
}

/// フリックして指を離したあとの、慣性での動き。速さは時間とともに指数で減り、`stopSpeed` まで落ちたら止まる。
/// 地図の移動(2D)と、眺望の左右の向き(3D)に使う。
public struct Fling {
    /// 速さが約 37 % に減るまでの時間(秒)。
    public static let decayS = 0.15

    /// これより遅く離したら、慣性を付けない(pt/秒)。位置を細かく合わせたいときに流れないようにする。
    public static let minSpeed = 120.0

    /// 速さの上限(pt/秒)。強く払っても行き過ぎないようにする。
    public static let maxSpeed = 6000.0

    /// ここまで遅くなったら止める(pt/秒)。
    public static let stopSpeed = 15.0

    private let vx: Double
    private let vy: Double

    /// 止まるまでの時間(秒)。
    public let durationS: Double

    /// 指を離したときの速さ `velocity` からの慣性。遅すぎる・求められないときは nil。
    public init?(velocity: PlanOffset) {
        let speed = hypot(velocity.x, velocity.y)
        guard speed.isFinite, speed >= Self.minSpeed else { return nil }
        let scale = min(1, Self.maxSpeed / speed)
        vx = velocity.x * scale
        vy = velocity.y * scale
        durationS = Self.decayS * log(speed * scale / Self.stopSpeed)
    }

    /// 指を離してから `timeS` 秒後までに動いた量(pt)。
    public func offset(at timeS: Double) -> PlanOffset {
        let travelled = Self.decayS * (1 - exp(-min(max(timeS, 0), durationS) / Self.decayS))
        return PlanOffset(x: vx * travelled, y: vy * travelled)
    }
}

/// 二本指の操作(拡大・縮小と回転)の動きから、離したときの慣性(`PinchFling`)を求める。時刻は秒。
/// 二本の指は少しずれて離れるので、1 本目が離れた時点の速さを使う。
public struct PinchVelocity {
    /// 1 本目が離れてから最後の指が離れるまでがこれ(秒)より長ければ、慣性を付けない。
    private static let liftGapS = 0.15

    private var moves = SwipeVelocity()
    private var logZoom = 0.0
    private var rotation = 0.0
    private var liftedAt: Double?
    private var lifted = PlanOffset(x: 0, y: 0)

    public init() {}

    /// 直前からの拡大の倍率 `zoom` と、回した角度 `rotationDeg`。
    public mutating func add(timeS: Double, zoom: Double, rotationDeg: Double) {
        guard zoom.isFinite, zoom > 0, rotationDeg.isFinite else { return }
        if zoom == 1 && rotationDeg == 0 { return }
        logZoom += log(zoom)
        rotation += rotationDeg
        moves.add(timeS: timeS, x: logZoom, y: rotation)
    }

    /// 触れている指の数が `from` から `to` になった。二本指でなくなったら、そのときの速さを覚える。
    /// 二本以上のまま増減したら、操作を始め直したとみなし、前の動きは使わない。
    public mutating func fingersChanged(from: Int, to: Int, timeS: Double) {
        if from == to { return }
        if to >= 2 {
            moves = SwipeVelocity()
            liftedAt = nil
        } else if from >= 2 {
            lifted = moves.at(timeS: timeS)
            liftedAt = timeS
        }
    }

    /// 時刻 `timeS` に最後の指が離れたときの慣性。遅かった、または 1 本を残して止めていたときは nil。
    public func fling(at timeS: Double) -> PinchFling? {
        guard let liftedAt, timeS - liftedAt <= Self.liftGapS else { return nil }
        return PinchFling(zoomSpeed: lifted.x, rotationSpeed: lifted.y)
    }
}

/// 二本指の操作のあとの、拡大・縮小と回転の慣性。`Fling` と同じように、だんだん遅くなって止まる。
/// 拡大・縮小は倍率の自然対数で扱い、拡大と縮小が同じ効き具合になるようにする。
/// 片方だけがゆっくりなら、そちらは流さない(拡大しただけで地図が回らないように)。
public struct PinchFling {
    /// 回転の速さが約 37 % に減るまでの時間(秒)。拡大・縮小と同じだと回り過ぎるので、半分にする。
    public static let rotationDecayS = Fling.decayS / 2

    /// これより遅く離したら流さない。倍率の自然対数(毎秒)と、角度(°/秒)。
    public static let minZoomSpeed = 0.5
    public static let minRotationSpeed = 45.0

    /// 速さの上限。拡大・縮小は約 2.4 倍、回転は約 54° まで流れる。
    public static let maxZoomSpeed = 6.0
    public static let maxRotationSpeed = 720.0

    /// ここまで遅くなったら止める。
    public static let stopZoomSpeed = 0.05
    public static let stopRotationSpeed = 5.0

    private let zoomSpeed: Double
    private let rotationSpeed: Double
    private let zoomS: Double
    private let rotationS: Double

    /// 止まるまでの時間(秒)。
    public let durationS: Double

    /// 離したときの、倍率の自然対数の速さ `zoomSpeed`(毎秒)と回す速さ `rotationSpeed`(°/秒)からの慣性。どちらも遅ければ nil。
    public init?(zoomSpeed: Double, rotationSpeed: Double) {
        let zoom = Self.limited(zoomSpeed, min: Self.minZoomSpeed, max: Self.maxZoomSpeed)
        let rotation = Self.limited(rotationSpeed, min: Self.minRotationSpeed, max: Self.maxRotationSpeed)
        if zoom == 0 && rotation == 0 { return nil }
        self.zoomSpeed = zoom
        self.rotationSpeed = rotation
        zoomS = Self.duration(zoom, stop: Self.stopZoomSpeed, decayS: Fling.decayS)
        rotationS = Self.duration(rotation, stop: Self.stopRotationSpeed, decayS: Self.rotationDecayS)
        durationS = max(zoomS, rotationS)
    }

    /// 指を離してから `timeS` 秒後までに拡大した倍率。
    public func zoom(at timeS: Double) -> Double { exp(zoomSpeed * Self.travelled(timeS, durationS: zoomS, decayS: Fling.decayS)) }

    /// 指を離してから `timeS` 秒後までに回った角度(°)。
    public func rotation(at timeS: Double) -> Double { rotationSpeed * Self.travelled(timeS, durationS: rotationS, decayS: Self.rotationDecayS) }

    private static func limited(_ speed: Double, min lower: Double, max upper: Double) -> Double {
        guard speed.isFinite, abs(speed) >= lower else { return 0 }
        return Swift.min(Swift.max(speed, -upper), upper)
    }

    private static func duration(_ speed: Double, stop: Double, decayS: Double) -> Double {
        speed == 0 ? 0 : decayS * log(abs(speed) / stop)
    }

    private static func travelled(_ timeS: Double, durationS: Double, decayS: Double) -> Double {
        decayS * (1 - exp(-min(max(timeS, 0), durationS) / decayS))
    }
}

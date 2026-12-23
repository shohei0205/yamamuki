// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// ドラッグ中の指の位置から、離したときの速さを求める。位置は pt(Android は dp)、時刻は秒。
public struct SwipeVelocity {
    /// 速さを求めるのに使う、直近の時間(秒)。
    private static let windowS = 0.1

    /// 最後に動いてからこれだけ(秒)たって離したら、止めてから離したとみなす。
    private static let stillS = 0.05

    private var samples: [(time: Double, x: Double, y: Double)] = []

    public init() {}

    public mutating func add(timeS: Double, x: Double, y: Double) {
        samples.append((timeS, x, y))
        samples.removeAll { $0.time < timeS - Self.windowS }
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
    public static let decayS = 0.325

    /// これより遅く離したら、慣性を付けない(pt/秒)。位置を細かく合わせたいときに流れないようにする。
    public static let minSpeed = 120.0

    /// 速さの上限(pt/秒)。強く払っても行き過ぎないようにする。
    public static let maxSpeed = 3000.0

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

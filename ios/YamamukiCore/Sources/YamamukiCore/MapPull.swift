// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 配信範囲を越えて引いた分。位置には反映せず、描画だけをずらす。単位は pt。
public struct MapPull: Equatable {
    public let x: Double
    public let y: Double

    public init(_ x: Double = 0, _ y: Double = 0) {
        self.x = x
        self.y = y
    }

    public func shift(_ origin: PlanOffset, width: Double, height: Double) -> PlanOffset {
        let limit = min(width, height) * 0.2
        let length = hypot(x, y)
        guard length > 0 else { return origin }
        let ratio = EdgePull(length).offset(limit: limit) / length
        return PlanOffset(x: origin.x + x * ratio, y: origin.y + y * ratio)
    }

    public func returning(_ seconds: Double) -> MapPull {
        MapPull(EdgePull(x).returning(seconds: seconds, speed: 0).distance,
                EdgePull(y).returning(seconds: seconds, speed: 0).distance)
    }

    public func constrain(_ observer: MapCenter, from: MapCenter, target: MapCenter,
                          scale: Double, heading: Double, coverage: PointCoverage?) -> (MapCenter, MapPull) {
        guard let coverage else { return (target, MapPull()) }
        // 逆向きに動かした分は、前回の伸びから先に差し引く。
        let point = PanGeometry.pan(observer, viewport: target, dx: x, dy: y, scale: scale, heading: heading)
        let center = coverage.bounded(from, point, scroll: true)
        if center == point { return (center, MapPull()) }
        let wanted = PanGeometry.observerOffset(observer, viewport: point, heading: heading)
        let actual = PanGeometry.observerOffset(observer, viewport: center, heading: heading)
        return (center, MapPull((wanted.x - actual.x) * scale, (actual.y - wanted.y) * scale))
    }
}

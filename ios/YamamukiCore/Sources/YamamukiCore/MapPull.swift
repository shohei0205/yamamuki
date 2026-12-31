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

    public func shift(_ origin: PlanOffset, limit: Double) -> PlanOffset {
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
                          scale: Double, heading: Double) -> (MapCenter, MapPull) {
        // 逆向きに動かした分は、前回の伸びから先に差し引く。
        let point = PanGeometry.pan(observer, viewport: target, dx: x, dy: y, scale: scale, heading: heading)
        let center = Self.bounded(from, point)
        if center == point { return (center, MapPull()) }
        let wanted = PanGeometry.observerOffset(observer, viewport: point, heading: heading)
        let actual = PanGeometry.observerOffset(observer, viewport: center, heading: heading)
        return (center, MapPull((wanted.x - actual.x) * scale, (actual.y - wanted.y) * scale))
    }

    // 経度、緯度の順に移動できる区間を求め、境界に沿う動きは残す。
    static func bounded(_ from: MapCenter, _ point: MapCenter) -> MapCenter {
        let area = PeakData.coverage
        // 圏外の現在地から操作し始めたときは、配信範囲に入るまで位置を飛ばさない。
        guard area.contains(from.latitude, from.longitude),
              !PeakData.outsideCoverage(Tile.of(from.latitude, from.longitude)) else { return point }
        var lon = min(area.east, max(area.west, point.longitude))
        var lat = min(area.north, max(area.south, point.latitude))
        // 除外タイルは西端と南端を含むので、その手前で止める。
        for box in PeakData.foreignAreas where from.latitude >= box.south && from.latitude < box.north {
            lon = from.longitude < box.west ? min(lon, box.west - 1e-9) : max(lon, box.east)
        }
        for box in PeakData.foreignAreas where lon >= box.west && lon < box.east {
            lat = from.latitude < box.south ? min(lat, box.south - 1e-9) : max(lat, box.north)
        }
        return MapCenter(lat, lon)
    }
}

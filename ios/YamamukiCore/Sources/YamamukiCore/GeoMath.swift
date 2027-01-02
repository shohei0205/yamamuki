// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

public enum GeoMath {
    public static let earthRadiusKm = 6371.0088

    /// 2点間の大円距離(km)。
    public static func distanceKm(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let dLat = radians(lat2 - lat1)
        let dLon = radians(lon2 - lon1)
        let a = pow(sin(dLat / 2), 2) + cos(radians(lat1)) * cos(radians(lat2)) * pow(sin(dLon / 2), 2)
        return 2 * earthRadiusKm * asin(min(1, sqrt(a)))
    }

    /// 地点1から地点2への初期方位角(真北 0°、時計回り、0〜360°)。
    public static func bearingDeg(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let phi1 = radians(lat1)
        let phi2 = radians(lat2)
        let dLon = radians(lon2 - lon1)
        let y = sin(dLon) * cos(phi2)
        let x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (degrees(atan2(y, x)) + 360).truncatingRemainder(dividingBy: 360)
    }

    /// 地点1から地点2へ大円に沿って進む間に、方位角が増える量(°)。経度が違うと真北の向きがずれるために生じ、
    /// 北半球では東へ進むと正になる。同じ地点なら 0。
    public static func convergenceDeg(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        degrees(2 * atan(tan(radians(lon2 - lon1) / 2) * sin(radians(lat1 + lat2) / 2) / cos(radians(lat2 - lat1) / 2)))
    }

    /// 地点から方位角 `bearingDeg`(真北 0°、時計回り)へ大円に沿って `distanceKm` 進んだ地点の緯度と経度。
    /// `distanceKm` と `bearingDeg` の逆の計算で、経度は -180〜180° に収める。
    public static func destination(_ lat: Double, _ lon: Double, distanceKm: Double, bearingDeg: Double) -> (lat: Double, lon: Double) {
        let phi1 = radians(lat)
        let delta = distanceKm / earthRadiusKm
        let theta = radians(bearingDeg)
        let sinPhi2 = min(max(sin(phi1) * cos(delta) + cos(phi1) * sin(delta) * cos(theta), -1), 1)
        let phi2 = asin(sinPhi2)
        let lambda = radians(lon) + atan2(sin(theta) * sin(delta) * cos(phi1), cos(delta) - sin(phi1) * sinPhi2)
        return (degrees(phi2), (degrees(lambda) + 540).truncatingRemainder(dividingBy: 360) - 180)
    }

    /// 大気の屈折の標準的な係数。光が地面に沿って少し曲がり、遠くの山が実際より少し高く見える。
    public static let refractionCoefficient = 0.13

    /// 標高 [observerAltitudeM] の地点から、[distanceKm] 先の標高 [targetElevationM] の地点を見上げる角度(仰角、°)。
    /// 地球の丸みで遠くほど低く沈んで見える分と、大気の屈折で浮き上がる分を考える。下に見えるときは負。
    public static func elevationAngleDeg(observerAltitudeM: Double, targetElevationM: Double, distanceKm: Double) -> Double {
        let distanceM = distanceKm * 1000
        return degrees(atan2(targetElevationM - observerAltitudeM - dropM(distanceM), distanceM))
    }

    /// 地点 `from` から見た、東・北への距離(m)。`TerrainPanorama.ringPoints` の逆の計算。
    public static func localM(_ lat: Double, _ lon: Double, from: (lat: Double, lon: Double)) -> SIMD2<Double> {
        let d = distanceKm(from.lat, from.lon, lat, lon) * 1000
        let b = radians(bearingDeg(from.lat, from.lon, lat, lon))
        return SIMD2(d * sin(b), d * cos(b))
    }

    /// 地球の丸みと光の屈折による見かけの標高の下がり幅(m)。
    static func dropM(_ distanceM: Double) -> Double {
        distanceM * distanceM / (2 * earthRadiusKm * 1000) * (1 - refractionCoefficient)
    }
}

func radians(_ deg: Double) -> Double { deg * .pi / 180 }
func degrees(_ rad: Double) -> Double { rad * 180 / .pi }

/// 緯度経度の矩形。日付変更線をまたぐ範囲は扱わない。
public struct BoundingBox: Hashable, Sendable {
    public let south: Double
    public let west: Double
    public let north: Double
    public let east: Double

    public init(south: Double, west: Double, north: Double, east: Double) {
        self.south = south
        self.west = west
        self.north = north
        self.east = east
    }

    public func contains(_ lat: Double, _ lon: Double) -> Bool {
        (south...north).contains(lat) && (west...east).contains(lon)
    }

    /// 中心から半径 radiusKm の円を含む矩形。
    public static func around(_ lat: Double, _ lon: Double, radiusKm: Double) -> BoundingBox {
        let dLat = degrees(radiusKm / GeoMath.earthRadiusKm)
        let cosLat = max(cos(radians(lat)), 0.01)
        let dLon = min(degrees(radiusKm / (GeoMath.earthRadiusKm * cosLat)), 180)
        return BoundingBox(
            south: max(lat - dLat, -90),
            west: max(lon - dLon, -180),
            north: min(lat + dLat, 90),
            east: min(lon + dLon, 180)
        )
    }
}

/// キャッシュの単位となる緯度経度グリッドのタイル。
/// 取得済みかどうかをタイル単位で記録し、まだ取得していない地域を見分ける。
public struct Tile: Hashable, Codable, Sendable {
    public let latIndex: Int
    public let lonIndex: Int

    public init(latIndex: Int, lonIndex: Int) {
        self.latIndex = latIndex
        self.lonIndex = lonIndex
    }

    /// 0.5° ≒ 南北 55km。半径 100km の範囲で 5×6 枚程度。
    public static let sizeDeg = 0.5

    public var bounds: BoundingBox {
        BoundingBox(
            south: Double(latIndex) * Tile.sizeDeg,
            west: Double(lonIndex) * Tile.sizeDeg,
            north: Double(latIndex + 1) * Tile.sizeDeg,
            east: Double(lonIndex + 1) * Tile.sizeDeg
        )
    }

    public static func of(_ lat: Double, _ lon: Double) -> Tile {
        Tile(latIndex: Int(floor(lat / sizeDeg)), lonIndex: Int(floor(lon / sizeDeg)))
    }

    public static func covering(_ box: BoundingBox) -> [Tile] {
        let sw = of(box.south, box.west)
        let ne = of(box.north, box.east)
        return (sw.latIndex...ne.latIndex).flatMap { la in
            (sw.lonIndex...ne.lonIndex).map { lo in Tile(latIndex: la, lonIndex: lo) }
        }
    }
}

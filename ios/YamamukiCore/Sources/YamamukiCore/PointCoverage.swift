// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 地点データ本体の提供範囲。重ならない多角形と穴を、辺を横切る回数の偶奇で扱う。
public struct PointCoverage: Codable, Equatable, Sendable {
    private let rings: [[MapCenter]]
    public let tiles: Set<Tile>

    static func read(_ root: Any?) throws -> PointCoverage? {
        guard let metadata = (root as? [String: Any])?["metadata"] as? [String: Any],
              let coverage = metadata["coverage"] as? [String: Any],
              let geometry = coverage["geometry"] else { return nil }
        return try PointCoverage(geometry)
    }

    init(_ value: Any) throws {
        let invalid = PeakDataError("地点データの提供範囲が不正です")
        guard let geometry = value as? [String: Any], let coordinates = geometry["coordinates"] as? [Any],
              !coordinates.isEmpty else { throw invalid }
        let polygons: [[Any]]
        switch geometry["type"] as? String {
        case "Polygon": polygons = [coordinates]
        case "MultiPolygon":
            guard let parts = coordinates as? [[Any]], parts.allSatisfy({ !$0.isEmpty }) else { throw invalid }
            polygons = parts
        default: throw invalid
        }
        let rings = try polygons.joined().map { ring -> [MapCenter] in
            guard let positions = ring as? [[Any]], positions.count >= 4 else { throw invalid }
            let points = try positions.map { pair -> MapCenter in
                guard pair.count == 2, let x = PeakData.jsonNumber(pair[0]), let y = PeakData.jsonNumber(pair[1]),
                      (-180...180).contains(x), (-90...90).contains(y) else { throw invalid }
                return MapCenter(y, x)
            }
            guard points.first == points.last else { throw invalid }
            var area = 0.0
            for (a, b) in zip(points, points.dropFirst()) {
                guard abs(a.longitude - b.longitude) <= 180, a != b else { throw invalid }
                area += (a.longitude - b.longitude) * (a.latitude + b.latitude)
            }
            guard area != 0 else { throw invalid }
            return points
        }
        self.rings = rings
        tiles = Self.coveredTiles(rings)
    }

    // 端末内ではリングの並びだけを保存する。外周と穴の向きには依存しない。
    public init(from decoder: Decoder) throws {
        let coordinates = try decoder.singleValueContainer().decode([[[Double]]].self)
        try self.init(["type": "Polygon", "coordinates": coordinates] as [String: Any])
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rings.map { ring in ring.map { [$0.longitude, $0.latitude] } })
    }

    public func contains(_ point: MapCenter) -> Bool {
        var inside = false
        let x = point.longitude, y = point.latitude
        for ring in rings {
            for (a, b) in zip(ring, ring.dropFirst()) {
                if y < min(a.latitude, b.latitude) - 1e-10 || y > max(a.latitude, b.latitude) + 1e-10 { continue }
                let dx = b.longitude - a.longitude, dy = b.latitude - a.latitude
                let cross = dx * (y - a.latitude) - dy * (x - a.longitude)
                if abs(cross) <= 1e-10 * (abs(dx) + abs(dy)) &&
                    x >= min(a.longitude, b.longitude) - 1e-10 && x <= max(a.longitude, b.longitude) + 1e-10 { return true }
                if (a.latitude > y) != (b.latitude > y) && (cross > 0) == (dy > 0) { inside.toggle() }
            }
        }
        return inside
    }

    /// 境界に沿って動けるように、緯度による東西の距離の違いを補正して最寄りの辺に下ろす。
    public func bounded(_ from: MapCenter, _ point: MapCenter) -> MapCenter {
        if contains(point) || !contains(from) { return point }
        let scale = cos(point.latitude * .pi / 180)
        var best = Double.infinity
        var result = from
        for ring in rings {
            for (a, b) in zip(ring, ring.dropFirst()) {
                let dx = (b.longitude - a.longitude) * scale, dy = b.latitude - a.latitude
                let x = (point.longitude - a.longitude) * scale, y = point.latitude - a.latitude
                let t = min(1, max(0, (x * dx + y * dy) / (dx * dx + dy * dy)))
                let distance = (x - t * dx) * (x - t * dx) + (y - t * dy) * (y - t * dy)
                if distance < best {
                    best = distance
                    result = MapCenter(a.latitude + t * dy, a.longitude + t * (b.longitude - a.longitude))
                }
            }
        }
        return result
    }

    /// 各行で辺が通る区画を拾い、行の中央で外周と穴を横切る順に内側を埋める。
    private static func coveredTiles(_ rings: [[MapCenter]]) -> Set<Tile> {
        var result = Set<Tile>()
        var crossings: [Int: [Double]] = [:]
        func index(_ v: Double) -> Int { Int(floor(v / Tile.sizeDeg)) }
        func span(_ row: Int, _ x: Double, _ z: Double) {
            for col in index(min(x, z))...index(max(x, z)) { result.insert(Tile(latIndex: row, lonIndex: col)) }
        }
        for ring in rings {
            for (a, b) in zip(ring, ring.dropFirst()) {
                let (low, high) = a.latitude <= b.latitude ? (a, b) : (b, a)
                if low.latitude == high.latitude {
                    span(index(low.latitude), low.longitude, high.longitude)
                    continue
                }
                let slope = (high.longitude - low.longitude) / (high.latitude - low.latitude)
                func x(_ y: Double) -> Double { low.longitude + (y - low.latitude) * slope }
                for row in index(low.latitude)...index(high.latitude) {
                    let south = Double(row) * Tile.sizeDeg
                    let mid = south + Tile.sizeDeg / 2
                    span(row, x(max(south, low.latitude)), x(min(south + Tile.sizeDeg, high.latitude)))
                    if mid >= low.latitude && mid < high.latitude { crossings[row, default: []].append(x(mid)) }
                }
            }
        }
        for (row, values) in crossings {
            let xs = values.sorted()
            for j in stride(from: 1, to: xs.count, by: 2) { span(row, xs[j - 1], xs[j]) }
        }
        return result
    }

    public func ignoresMissing(latitude: Double, longitude: Double) -> @Sendable (Tile) -> Bool {
        guard contains(MapCenter(latitude, longitude)) else { return { _ in false } }
        return { !tiles.contains($0) }
    }
}

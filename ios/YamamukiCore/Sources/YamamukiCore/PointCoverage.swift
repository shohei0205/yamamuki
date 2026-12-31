// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 地点データ本体の提供範囲。重ならない多角形と穴を、辺を横切る回数の偶奇で扱う。
public struct PointCoverage: Codable, Equatable, Sendable {
    private let rings: [[MapCenter]]
    private let scrollRings: [[MapCenter]]

    /// 地点 JSON に図形がないときだけ、地理院版の 2026 年 12 月 11 日の提供範囲を使う。
    public static let fallback: PointCoverage = {
        let url = Bundle.module.url(forResource: "gsi-coverage", withExtension: "geojson")!
        return try! PointCoverage(JSONSerialization.jsonObject(with: Data(contentsOf: url)))
    }()

    // 全領域の凸包を作り、元の領域を削らずに角を丸めるため、外側に約 20 km の円を沿わせる。
    private static func roundedHull(_ points: [MapCenter]) -> [MapCenter] {
        let sorted = Set(points).sorted {
            $0.longitude == $1.longitude ? $0.latitude < $1.latitude : $0.longitude < $1.longitude
        }
        func half(_ order: [MapCenter]) -> [MapCenter] {
            var chain: [MapCenter] = []
            for p in order {
                while chain.count >= 2 {
                    let a = chain[chain.count - 2], b = chain[chain.count - 1]
                    if (b.longitude - a.longitude) * (p.latitude - a.latitude) >
                        (b.latitude - a.latitude) * (p.longitude - a.longitude) { break }
                    chain.removeLast()
                }
                chain.append(p)
            }
            return Array(chain.dropLast())
        }
        let hull = half(sorted) + half(Array(sorted.reversed()))
        let latitudes = hull.map { $0.latitude }
        let mid = (latitudes.min()! + latitudes.max()!) / 2
        let scale = max(0.01, cos(mid * .pi / 180))
        let radius = 20.0 / 111.2
        func normal(_ a: MapCenter, _ b: MapCenter) -> Double {
            atan2((a.longitude - b.longitude) * scale, b.latitude - a.latitude)
        }
        var ring: [MapCenter] = []
        for i in hull.indices {
            let p = hull[i]
            let start = normal(hull[(i + hull.count - 1) % hull.count], p)
            let end = normal(p, hull[(i + 1) % hull.count])
            let turn = (end - start + 2 * .pi).truncatingRemainder(dividingBy: 2 * .pi)
            let steps = max(1, Int(ceil(turn * 180 / .pi)))
            for j in 0...steps {
                let angle = start + turn * Double(j) / Double(steps)
                let vertex = MapCenter(p.latitude + radius * sin(angle), p.longitude + radius * cos(angle) / scale)
                if ring.last != vertex { ring.append(vertex) }
            }
        }
        ring.append(ring[0])
        return ring
    }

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
        scrollRings = [Self.roundedHull(rings.flatMap { $0 })]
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

    public func contains(_ point: MapCenter, scroll: Bool = false) -> Bool {
        var inside = false
        let x = point.longitude, y = point.latitude
        for ring in (scroll ? scrollRings : rings) {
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
    public func bounded(_ from: MapCenter, _ point: MapCenter, scroll: Bool = false) -> MapCenter {
        if contains(point, scroll: scroll) || !contains(from, scroll: scroll) { return point }
        let scale = cos(point.latitude * .pi / 180)
        var best = Double.infinity
        var result = from
        for ring in (scroll ? scrollRings : rings) {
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

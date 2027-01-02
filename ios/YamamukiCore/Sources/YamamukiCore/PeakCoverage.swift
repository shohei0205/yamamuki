// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 日本周辺の配信対象外の陸地。Natural Earth の海岸線から作った緯度ごとの経度区間。
public enum PeakCoverage {
    private static let units = 50.0
    private static let rows: [Int: [Int]] = {
        guard let url = Bundle.module.url(forResource: "peak-land", withExtension: "txt"),
              let data = try? String(contentsOf: url, encoding: .utf8) else { return [:] }
        var result: [Int: [Int]] = [:]
        for line in data.split(separator: "\n") {
            let values = line.split(separator: " ").compactMap { Int($0) }
            if let row = values.first { result[row] = values }
        }
        return result
    }()

    /// 地図の四辺を緯度経度に戻し、各緯度で画面と陸地の経度区間が重なるか調べる。
    public static func showsUnservedLand(
        observer: MapCenter, viewport: MapCenter, heading: Double, rangeKm: Double,
        width: Double, height: Double, originBottom: Double
    ) -> Bool {
        let scale = (height - DialGeometry.chartInsetFor(originBottom: originBottom)) / rangeKm
        guard width > 0, scale > 0, scale.isFinite, heading.isFinite else { return false }
        let offset = PanGeometry.observerOffset(observer, viewport: viewport, heading: heading)
        let half = width / (2 * scale)
        let top = (height - originBottom - DialGeometry.headerHeight - DialGeometry.tapeHeight) / scale
        let bottom = -originBottom / scale
        // 広域での地図の曲がりに合わせ、辺を約 60 km ごとに分ける。
        let steps = Int(min(48, max(1, ceil(max(2 * half, top - bottom) / 60))))
        var points: [MapCenter] = []
        func point(_ x: Double, _ y: Double) {
            points.append(PanGeometry.drag(observer, dx: offset.x - x, dy: y - offset.y, scale: 1, heading: heading))
        }
        for i in 0..<steps { point(-half + 2 * half * Double(i) / Double(steps), top) }
        for i in 0..<steps { point(half, top - (top - bottom) * Double(i) / Double(steps)) }
        for i in 0..<steps { point(half - 2 * half * Double(i) / Double(steps), bottom) }
        for i in 0..<steps { point(-half, bottom + (top - bottom) * Double(i) / Double(steps)) }

        let first = Int(floor(points.map { $0.latitude }.min()! * units))
        let last = Int(floor(points.map { $0.latitude }.max()! * units))
        var west = [Double](repeating: .infinity, count: last - first + 1)
        var east = [Double](repeating: -.infinity, count: west.count)
        var a = points.last!
        for b in points {
            let y0 = a.latitude * units, y1 = b.latitude * units
            let x0 = a.longitude * units, x1 = b.longitude * units
            if abs(x1 - x0) > 180 * units { return false }
            let slope = y0 == y1 ? 0 : (x1 - x0) / (y1 - y0)
            let low = min(y0, y1), high = max(y0, y1)
            for row in Int(floor(low))...Int(floor(high)) {
                let x = x0 + (max(low, Double(row)) - y0) * slope
                let z = low == high ? x1 : x0 + (min(high, Double(row + 1)) - y0) * slope
                let i = row - first
                west[i] = min(west[i], x, z)
                east[i] = max(east[i], x, z)
            }
            a = b
        }
        for i in west.indices {
            guard let spans = rows[first + i] else { continue }
            for j in stride(from: 1, to: spans.count, by: 2) {
                if Double(spans[j]) < east[i] && Double(spans[j + 1]) > west[i] { return true }
            }
        }
        return false
    }
}

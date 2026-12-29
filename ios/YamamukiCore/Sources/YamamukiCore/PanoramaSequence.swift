// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 視点が同じあいだ、地形が見える区間を方位ごとに共有する。画素数や地図の種類は区間に含めない。
public final class PanoramaSequence: @unchecked Sendable {
    public let grid: PanoramaGrid
    public let eyeM: Double
    private let cache = NSCache<NSNumber, Column>()

    public init(grid: PanoramaGrid, eyeM: Double) {
        self.grid = grid
        self.eyeM = eyeM
        cache.totalCostLimit = 24 * 1024 * 1024
    }

    struct Sample: Sendable {
        let angle: Double
        let before: Double
        let index: Int
        let ridge: Bool
    }

    final class Column: Sendable {
        let steps: [Sample]
        init(_ steps: [Sample]) { self.steps = steps }

        func first(_ view: PanoramaView, _ row: Int) -> Int {
            var lo = 0
            var hi = steps.count
            while lo < hi {
                let mid = (lo + hi) / 2
                if view.y(steps[mid].angle) >= Double(row) { lo = mid + 1 } else { hi = mid }
            }
            return lo
        }
    }

    public struct Frame: Sendable {
        let columns: [Column]

        /// 列の開始位置に続けて、各区間の両端の仰角と距離を並べる。負の距離は尾根の境目を表す。
        public func pack(_ view: PanoramaView) -> [Float] {
            let distances = TerrainPanorama.distances
            var out = [Float](repeating: 0, count: columns.count + 1)
            for (x, col) in columns.enumerated() {
                out[x] = Float((out.count - columns.count - 1) / 4)
                let end = min(col.steps.count, col.first(view, 0) + 1)
                for i in col.first(view, view.height)..<end {
                    let step = col.steps[i]
                    let k = step.index
                    out.append(Float(step.angle))
                    out.append(k == 0 ? -1e30 : Float(step.before))
                    out.append(Float(step.ridge ? -distances[k] : distances[k]))
                    out.append(k == 0 ? 0 : Float(distances[k - 1]))
                }
            }
            out[columns.count] = Float((out.count - columns.count - 1) / 4)
            return out
        }
    }

    public func prepare(_ view: PanoramaView, workers: Int = 1) -> Frame {
        var result = [[Column]](repeating: [], count: workers)
        result.withUnsafeMutableBufferPointer { buffer in
            let parts = buffer
            DispatchQueue.concurrentPerform(iterations: workers) { i in
                let range = (view.width * i / workers)..<(view.width * (i + 1) / workers)
                parts[i] = range.map { self.column(view.leftDeg + (Double($0) + 0.5) * view.degPerPx) }
            }
        }
        return Frame(columns: result.flatMap { $0 })
    }

    private func column(_ direction: Double) -> Column {
        let key = NSNumber(value: Int64((Heading.normalize(direction) * 1e9).rounded()) % 360_000_000_000)
        if let old = cache.object(forKey: key) { return old }
        let bearing = direction * .pi / 180
        let se = sin(bearing), ce = cos(bearing)
        var highest = -Double.infinity
        var slope = highest
        var previousHeight = 0.0
        var last = 0.0
        var steps: [Sample] = []
        let distances = TerrainPanorama.distances
        for (k, d) in distances.enumerated() {
            if d > grid.reachKm { break }
            let h = TerrainPanorama.surfaceM(grid.heightAt(d * se, d * ce))
            let dh = h - eyeM - TerrainPanorama.drops[k]
            defer { previousHeight = dh }
            let gradient = dh / (d * 1000)
            if gradient < slope - 1e-12 { continue }
            let angle = degrees(atan2(dh, d * 1000))
            if angle < highest { continue }
            // 尾根に隠れた区間を補間しないよう、直前の点が見えていなくても仰角を残す。
            let previous: Double
            if k == 0 { previous = -.infinity }
            else if last == distances[k - 1] { previous = highest }
            else { previous = degrees(atan2(previousHeight, distances[k - 1] * 1000)) }
            let ridge = d - last > max(TerrainPanorama.ridgeMinKm, last * TerrainPanorama.ridgeRatio)
            steps.append(Sample(angle: angle, before: previous, index: k, ridge: ridge))
            last = d
            slope = gradient
            highest = angle
        }
        let col = Column(steps)
        cache.setObject(col, forKey: key, cost: 160 + steps.capacity * MemoryLayout<Sample>.stride)
        return col
    }
}

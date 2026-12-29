// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 視点が同じあいだ、地形が見える区間を方位ごとに共有する。画素数や地図の種類は区間に含めない。
public final class PanoramaSequence: @unchecked Sendable {
    public let grid: PanoramaGrid
    public let eyeM: Double
    private var materials: PanoramaMaterials?

    public static func prepared(grid: PanoramaGrid, eyeM: Double, cover: PanoramaCover?, texture: PanoramaTexture?) -> PanoramaSequence {
        let sequence = PanoramaSequence(grid: grid, eyeM: eyeM, cover: cover, texture: texture)
        sequence.materials = PanoramaMaterials(grid, cover, prepareLand: texture == nil)
        return sequence
    }

    private let cache = NSCache<NSNumber, Column>()

    public init(grid: PanoramaGrid, eyeM: Double, cover: PanoramaCover? = nil, texture: PanoramaTexture? = nil) {
        self.cover = cover
        self.texture = texture
        self.grid = grid
        self.eyeM = eyeM
        cache.totalCostLimit = 12 * 1024 * 1024
        strips.totalCostLimit = 12 * 1024 * 1024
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
        var neighbors: Neighbors?
        var materials: PanoramaMaterials?
    }

    struct Neighbors: Sendable {
        let left: Slice
        let right: Slice
        let first: Int

        /// 空と尾根の境界や、色が大きく変わる地図の線では元の地表位置を調べる。
        func color(_ row: Int) -> UInt32 {
            let a = left.strip.values[left.first + first + row]
            let b = right.strip.values[right.first + first + row]
            guard a >= 0xff000000 && b >= 0xff000000 else { return 0 }
            if a == b { return a }
            func difference(_ shift: Int) -> Int {
                abs(Int((a >> shift) & 255) - Int((b >> shift) & 255))
            }
            if difference(0) > 12 || difference(8) > 12 || difference(16) > 12 { return 0 }
            return (a & b) + (((a ^ b) & 0xfefefe) >> 1)
        }
    }

    private let strips = NSCache<NSNumber, Strip>()
    public let cover: PanoramaCover?
    public let texture: PanoramaTexture?

    final class Strip: Sendable {
        let top: Double
        let step: Double
        let values: [UInt32]

        init(_ view: PanoramaView, _ values: [UInt32]) {
            top = view.topDeg
            step = view.degPerPx
            self.values = values
        }

        func offset(_ view: PanoramaView) -> Int? {
            guard step == view.degPerPx else { return nil }
            let shift = (top - view.topDeg) / step
            let row = Int(shift.rounded())
            return abs(shift - Double(row)) < 1e-7 && row < values.count && row > -view.height ? row : nil
        }
    }

    struct Slice: Sendable {
        let strip: Strip
        let first: Int
    }

    /// 稜線で暗くする画素だけを転送する。負の値は直上にも稜線があるので 2 回暗くする。
    struct Ridges: Sendable {
        var positions: [Int] = []
        var codes: [Float] = []

        func apply(to out: UnsafeMutableBufferPointer<UInt32>, pixels: UnsafePointer<UInt32>) {
            for i in positions.indices { out[positions[i]] = pixels[i] }
        }
    }

    public struct Colors: Sendable {
        let slices: [Slice]
        let height: Int
        public let shade: Double

        // 空は 0、通常は負、稜線の先頭は正。符号付きで扱うと絶対値が 2 の 24 乗以下に収まる。
        func pack() -> [Float] {
            var out = [Float](repeating: 0, count: slices.count * height)
            for (x, slice) in slices.enumerated() {
                for y in 0..<height {
                    out[y * slices.count + x] = Float(Int32(bitPattern: slice.strip.values[slice.first + y]))
                }
            }
            return out
        }

        /// 各担当列の地表色を直接書き、稜線だけを転送順に集める。
        func collectRidges(_ out: UnsafeMutableBufferPointer<UInt32>, from: Int, until: Int) -> Ridges {
            let width = slices.count
            precondition(out.count == width * height)
            var result = Ridges()
            for x in from..<until {
                let slice = slices[x]
                var previous = false
                for y in 0..<height {
                    let code = Int32(bitPattern: slice.strip.values[slice.first + y])
                    let ridge = code > 0 && y > 0
                    let value = -abs(code)
                    let p = y * width + x
                    out[p] = UInt32(bitPattern: value)
                    if (ridge || previous) && y < height - 2 {
                        result.positions.append(p)
                        result.codes.append(Float(ridge && previous ? value : -value))
                    }
                    previous = ridge
                }
            }
            return result
        }

        public func draw(_ out: UnsafeMutableBufferPointer<UInt32>, from: Int, until: Int, firstX: Int = 0) {
            let width = out.count / height
            precondition(firstX >= 0 && firstX + until <= width)
            for x in from..<until {
                let slice = slices[x]
                var previous = false
                for y in 0..<height {
                    let code = Int32(bitPattern: slice.strip.values[slice.first + y])
                    let ridge = code > 0 && y > 0
                    var value = UInt32(bitPattern: -abs(code))
                    if y < height - 2 {
                        if ridge { value = TerrainPanorama.darken(value, shade) }
                        if previous { value = TerrainPanorama.darken(value, shade) }
                    }
                    out[y * width + firstX + x] = value
                    previous = ridge
                }
            }
        }
    }

    public func colors(_ view: PanoramaView, workers: Int = 1) -> Colors {
        var result = [[Slice]](repeating: [], count: workers)
        result.withUnsafeMutableBufferPointer { buffer in
            let parts = buffer
            DispatchQueue.concurrentPerform(iterations: workers) { i in
                let range = (view.width * i / workers)..<(view.width * (i + 1) / workers)
                parts[i] = self.slices(view, range)
            }
        }
        return Colors(slices: result.flatMap { $0 }, height: view.height, shade: texture?.ridgeShade ?? PanoramaPalette.view.ridgeShade)
    }

    /// 先読みでは画面の描画を待たせないよう、少しずつ 1 スレッドで生成する。
    public func prefetch(_ view: PanoramaView) -> [UInt32]? {
        var pixels = [UInt32](repeating: 0, count: view.width * view.height)
        for start in stride(from: 0, to: view.width, by: 16) {
            if Task.isCancelled { return nil }
            let range = start..<min(view.width, start + 16)
            let band = Colors(slices: slices(view, range), height: view.height,
                              shade: texture?.ridgeShade ?? PanoramaPalette.view.ridgeShade)
            pixels.withUnsafeMutableBufferPointer { band.draw($0, from: 0, until: range.count, firstX: start) }
        }
        return pixels
    }

    /// 北を基準に 1 列おきに色を計算し、分割位置やスクロールによるずれを防ぐ。
    private func slices(_ view: PanoramaView, _ range: Range<Int>) -> [Slice] {
        guard view.degPerPx <= 0.03, !range.isEmpty else { return range.map { slice(view, $0) } }
        let origin = Int(floor(view.leftDeg / view.degPerPx + 0.5))
        var x = range.lowerBound
        if !(origin + x).isMultiple(of: 2) { x -= 1 }
        var anchor = slice(view, x)
        var result: [Slice] = []
        result.reserveCapacity(range.count)
        if x == range.lowerBound { result.append(anchor) }
        while x + 1 < range.upperBound {
            let next = slice(view, x + 2)
            result.append(slice(view, x + 1, between: (anchor, next)))
            if x + 2 < range.upperBound { result.append(next) }
            anchor = next
            x += 2
        }
        return result
    }

    private func slice(_ view: PanoramaView, _ x: Int, between: (Slice, Slice)? = nil) -> Slice {
        let direction = view.leftDeg + (Double(x) + 0.5) * view.degPerPx
        let key = NSNumber(value: Int64((Heading.normalize(direction) * 1e9).rounded()) % 360_000_000_000)
        let old = strips.object(forKey: key)
        let offset = old?.offset(view)
        if let old, let offset, offset >= 0 && offset + view.height <= old.values.count {
            return Slice(strip: old, first: offset)
        }
        let source = column(direction)
        var values = [UInt32](repeating: 0, count: view.height)
        func fill(_ first: Int, _ end: Int) {
            if first >= end { return }
            // 稜線の開始を判定するため、上に 1 行余分に含める。
            let start = max(0, first - 1)
            let v = PanoramaView(degPerPx: view.degPerPx, topDeg: view.topDeg - Double(start) * view.degPerPx,
                                 bottomDeg: view.topDeg - Double(end) * view.degPerPx,
                                 leftDeg: view.leftDeg + Double(x) * view.degPerPx, spanDeg: view.degPerPx)
            let neighbors = between.map { Neighbors(left: $0.0, right: $0.1, first: start) }
            let frame = Frame(columns: [source], neighbors: neighbors, materials: materials)
            var data = [UInt32](repeating: 0, count: end - start)
            data.withUnsafeMutableBufferPointer {
                TerrainPanorama.render(grid, eyeM: eyeM, view: v, palette: .view, into: $0, cover: cover,
                                       texture: texture, sequence: frame, markRidges: true)
            }
            if end - start == view.height { values = data }
            else { values.replaceSubrange(first..<end, with: data.dropFirst(first - start)) }
        }
        if let old, let offset {
            let first = max(0, 1 - offset)
            let end = min(view.height, old.values.count - offset)
            if first < end { values.replaceSubrange(first..<end, with: old.values[(first + offset)..<(end + offset)]) }
            fill(0, first)
            fill(end, view.height)
        } else { fill(0, view.height) }
        let strip = Strip(view, values)
        strips.setObject(strip, forKey: key, cost: 160 + values.capacity * 4)
        return Slice(strip: strip, first: 0)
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

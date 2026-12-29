// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

/// 画面の実画素ごとに稜線の濃さを求める。Android の PanoramaStrokes と同じ。
public struct PanoramaRidgeMask: Sendable {
    public static let side = 256

    private struct Segment: Sendable {
        let left: Double
        let center: Double
        let right: Double
        let strength: Double
    }
    private let columns: [[Segment]]

    public init(_ lines: PanoramaSequence.Lines) {
        self.init(joined: lines.joinedRidges())
    }

    init(joined: [[Int]]) {
        func edge(_ x: Int, _ row: Int) -> Double {
            guard joined.indices.contains(x) else { return Double(row) / 64 }
            var closest = row
            var distance = 65
            for item in joined[x] {
                let other = item >> 6
                guard abs(other - row) < distance else { continue }
                closest = other
                distance = abs(other - row)
            }
            return Double(row + closest) / 128
        }
        columns = joined.indices.map { x in
            joined[x].map { item in
                let row = item >> 6
                return Segment(left: edge(x - 1, row), center: Double(row) / 64, right: edge(x + 1, row),
                               strength: Double(item & 63) * (255.0 / 45))
            }
        }
    }

    /// 透明な背景に黒い線を描いた ARGB 画像。線がなければ空配列を返す。
    public func tile(left: Int, top: Int, sx: Double, sy: Double, thickness: Double) -> [UInt32] {
        let size = Self.side
        let lift = min(thickness / 2, max(0, sy - thickness / 2))
        var pixels: [UInt32] = []
        for x in 0..<size {
            let source = (Double(left + x) + 0.5) / sx
            let col = Int(source)
            guard columns.indices.contains(col) else { break }
            let offset = 2 * (source - Double(col)) - 1
            for segment in columns[col] {
                let edge = offset < 0 ? segment.left : segment.right
                let center = segment.center + (edge - segment.center) * abs(offset)
                let y = center * sy - Double(top) - lift
                let end = y + thickness
                if end <= 0 || y >= Double(size) { continue }
                if pixels.isEmpty { pixels = [UInt32](repeating: 0, count: size * size) }
                // 列の境や線の交点で半透明の黒が重ならないよう、濃い方だけを残す。
                for row in max(0, Int(y))..<min(size, Int(end.rounded(.up))) {
                    let coverage = min(end, Double(row + 1)) - max(y, Double(row))
                    let alpha = UInt32((coverage * segment.strength).rounded())
                    let i = row * size + x
                    pixels[i] = max(pixels[i], alpha << 24)
                }
            }
        }
        return pixels
    }
}

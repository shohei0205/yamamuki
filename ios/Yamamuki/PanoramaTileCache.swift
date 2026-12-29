// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import YamamukiCore

/// 眺望ごとの拡大画像と帯を保持する。PanoramaBuilder のアクター内で使う。
struct PanoramaTileCache {
    private struct Tile {
        let view: PanoramaView
        let pixels: [UInt32]
        let first: Int
        let lines: PanoramaSequence.Lines
    }
    private var tiles: [Tile] = []
    private var tileOwner: UUID?

    mutating func clear() {
        tileOwner = nil
        tiles.removeAll()
    }

    mutating func select(_ image: PanoramaImage) {
        guard tileOwner != image.tileOwner else { return }
        tiles.removeAll()
        tileOwner = image.tileOwner
    }

    func needs(_ image: PanoramaImage, target: PanoramaView) -> Bool {
        tileOwner == image.tileOwner && !tiles.contains { PanoramaDetail.tileOffset($0.view, target: target) != nil }
    }

    /// 上下の余白も含めて 16 MiB まで。描画済みの配列そのものを使う。
    mutating func save(view: PanoramaView, pixels: [UInt32], first: Int, lines: PanoramaSequence.Lines) {
        let tile = Tile(view: view, pixels: pixels, first: first, lines: lines)
        guard tile.pixels.count <= PanoramaDetail.tilePixels else { return }
        var size = tiles.reduce(tile.pixels.count) { $0 + $1.pixels.count }
        while tiles.count >= 64 || size > PanoramaDetail.tilePixels { size -= tiles.removeLast().pixels.count }
        tiles.insert(tile, at: 0)
    }

    /// 稜線を写し、地形の画素と先頭行を返す。幅が同じなら元の配列を使う。
    func read(_ target: PanoramaView, lines: PanoramaSequence.Lines, dx: Int, dy: Int, cancelled: () -> Bool) -> ([UInt32], Int)? {
        for tile in tiles {
            guard let (x, y) = PanoramaDetail.tileOffset(tile.view, target: target) else { continue }
            lines.copy(tile.lines, x, tile.first + y, dx, dy, target.width, target.height)
            if tile.view.width == target.width { return (tile.pixels, tile.first + y) }
            var part: [UInt32] = []
            part.reserveCapacity(target.width * target.height)
            for row in 0..<target.height {
                if cancelled() { return nil }
                let start = (tile.first + y + row) * tile.view.width + x
                part.append(contentsOf: tile.pixels[start..<(start + target.width)])
            }
            return (part, 0)
        }
        return nil
    }
}

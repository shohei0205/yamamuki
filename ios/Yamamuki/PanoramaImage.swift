// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreGraphics
import Foundation
import UIKit
import YamamukiCore

/// 視点から見た 360° の眺望の画像。端末が一度に描ける幅を超えないよう、横に `PanoramaBuilder.chunkWidth` 画素ずつに分けて持つ。
/// 山が見えるかを確かめるため、作るのに使った格子(`grid`)と目の高さ(`eyeM`)、視点の位置も残す。
struct PanoramaImage {
    let tileOwner = UUID()
    let chunks: [CGImage]
    let view: PanoramaView
    let grid: PanoramaGrid
    let eyeM: Double
    let latitude: Double
    let longitude: Double
    /// 稜線の見上げる角度の目安(`TerrainPanorama.skylineDeg`)。画面の地平線の高さを決めるのに使う。
    let skylineDeg: Double
    /// 最も高い稜線を見上げる角度(°)。拡大中に見上げられる範囲を決めるのに使う。地形が無ければ NaN。
    let highestDeg: Double
    /// 画像のいちばん下の行の平均の色(`TerrainPanorama.footColor`)。画像より下の足もとを塗るのに使う。
    let footColor: UInt32
    /// 地面の塗り分けと、貼った地図。拡大したときに細かく描き直す(`PanoramaBuilder.renderDetail`)のに使う。
    let cover: PanoramaCover?
    let texture: PanoramaTexture?
    /// 本番の眺望ができるまで先に見せる、粗い下書きか。
    var preview = false
    /// 地面をすべて通信して取った地図(`PanoramaMap`)で描けたか。地表データの色が見えないので、出典も地図だけにする。
    var mapOnly = false
    /// 地面に貼った地図の種類。貼っていなければ nil。
    var map: OnlineSurface?
    var strokes: PanoramaStrokes?
}

/// 拡大したときに、画面に見えている範囲(`view`)だけを細かく描き直した画像。360° の画像(`PanoramaImage`)に重ねる。
struct PanoramaDetailImage {
    let image: CGImage
    let data: Data
    let view: PanoramaView
    var strokes: PanoramaStrokes?
}

/// 地形画像の 2 行分の太さで線を重ねる。
struct PanoramaStrokes {
    let lines: PanoramaSequence.Lines
    private let opacity: Double
    private let mask: PanoramaRidgeMask
    private final class Tile {
        let image: CGImage?
        init(_ image: CGImage?) { self.image = image }
    }
    private let tiles = NSCache<NSString, Tile>()

    init(_ source: PanoramaSequence.Lines, _ texture: PanoramaTexture?) {
        lines = source
        opacity = 1 - (texture?.ridgeShade ?? PanoramaPalette.view.ridgeShade)
        mask = PanoramaRidgeMask(source)
        tiles.totalCostLimit = 8 * 1024 * 1024
        tiles.countLimit = 256
    }

    private func tile(_ x: Int, _ y: Int, _ sx: Double, _ sy: Double, _ thickness: Double) -> CGImage? {
        let key = "\(x):\(y):\(sx):\(sy):\(thickness)" as NSString
        if let cached = tiles.object(forKey: key) { return cached.image }
        let pixels = mask.tile(left: x, top: y, sx: sx, sy: sy, thickness: thickness)
        guard !pixels.isEmpty else {
            tiles.setObject(Tile(nil), forKey: key)
            return nil
        }
        let side = PanoramaRidgeMask.side
        let data = pixels.withUnsafeBufferPointer { Data(buffer: $0) }
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        let flags = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        let image = CGImage(width: side, height: side, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: side * 4,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGBitmapInfo(rawValue: flags),
                            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent)
        tiles.setObject(Tile(image), forKey: key, cost: data.count)
        return image
    }

    func draw(_ context: CGContext, _ rect: CGRect, _ size: CGSize, _ thickness: CGFloat, _ scale: CGFloat) {
        context.saveGState()
        defer { context.restoreGState() }
        context.clip(to: rect)
        context.setAlpha(CGFloat(opacity))
        context.interpolationQuality = .none
        forEachTile(rect, size, thickness, scale) { image, area, _ in
            UIImage(cgImage: image).draw(in: area)
        }
    }

    /// 通常表示と書き出しで、稜線の太さと区画の境界をそろえる。
    func forEachTile(_ rect: CGRect, _ size: CGSize, _ thickness: CGFloat, _ scale: CGFloat,
                     draw: (CGImage, CGRect, Double) -> Void) {
        let visible = rect.intersection(CGRect(origin: .zero, size: size))
        guard !visible.isEmpty, scale > 0, thickness > 0 else { return }
        let sx = Double(rect.width * scale) / Double(lines.width)
        let sy = Double(rect.height * scale) / Double(lines.height)
        let side = PanoramaRidgeMask.side
        // すべての区画を同じ実画素の原点にそろえ、端を二重に描かない。
        let left = (rect.minX * scale).rounded()
        let top = (rect.minY * scale).rounded()
        let firstX = max(0, Int(visible.minX * scale - left) / side * side)
        let firstY = max(0, Int(visible.minY * scale - top) / side * side)
        let endX = Int((visible.maxX * scale - left).rounded(.up))
        let endY = Int((visible.maxY * scale - top).rounded(.up))
        for x in stride(from: firstX, to: endX, by: side) {
            for y in stride(from: firstY, to: endY, by: side) {
                guard let image = tile(x, y, sx, sy, Double(thickness * scale)) else { continue }
                let area = CGRect(x: (left + CGFloat(x)) / scale, y: (top + CGFloat(y)) / scale,
                                  width: CGFloat(side) / scale, height: CGFloat(side) / scale)
                draw(image, area, opacity)
            }
        }
    }
}

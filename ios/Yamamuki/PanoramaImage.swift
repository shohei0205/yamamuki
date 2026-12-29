// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreGraphics
import Foundation
import SwiftUI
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
    let opacity: Double
    private let paths: [[Int: Path]]

    init(_ source: PanoramaSequence.Lines, _ texture: PanoramaTexture?) {
        lines = source
        opacity = 1 - (texture?.ridgeShade ?? PanoramaPalette.view.ridgeShade)
        let joined = source.joinedRidges()
        func side(_ x: Int, _ row: Int) -> CGFloat {
            var closest = row
            var distance = 65
            if x >= 0 && x < source.width {
                for item in joined[x] {
                    let other = item >> 6
                    guard abs(other - row) < distance else { continue }
                    closest = other
                    distance = abs(other - row)
                }
            }
            return CGFloat(row + closest) / 128
        }
        paths = stride(from: 0, to: source.width, by: 128).map { first in
            var groups: [Int: Path] = [:]
            for x in first..<min(first + 128, source.width) {
                for item in joined[x] {
                    let row = item >> 6
                    let level = item & 63
                    groups[level, default: Path()].move(to: CGPoint(x: CGFloat(x), y: side(x - 1, row)))
                    groups[level, default: Path()].addLine(to: CGPoint(x: CGFloat(x) + 0.5, y: CGFloat(row) / 64))
                    groups[level, default: Path()].addLine(to: CGPoint(x: CGFloat(x + 1), y: side(x + 1, row)))
                }
            }
            return groups
        }
    }

    func draw(_ context: GraphicsContext, _ rect: CGRect, _ width: CGFloat, _ thickness: CGFloat) {
        let sx = rect.width / CGFloat(lines.width)
        let sy = rect.height / CGFloat(lines.height)
        guard sx > 0 && sy > 0 else { return }
        var layer = context
        layer.clip(to: Path(rect))
        // 詳細画像を待つ間は、引き伸ばした地形の境目に線の中心を寄せる。
        let lift = min(thickness / 2, max(0, sy - thickness / 2))
        layer.translateBy(x: rect.minX, y: rect.minY + thickness / 2 - lift)
        layer.scaleBy(x: sx, y: sy)
        for (index, groups) in paths.enumerated() {
            let left = rect.minX + CGFloat(index * 128) * sx
            if left > width || left + 128 * sx < 0 { continue }
            for (level, path) in groups {
                layer.stroke(path, with: .color(.black.opacity(opacity * Double(level) / 45)), lineWidth: thickness / sy)
            }
        }
    }
}

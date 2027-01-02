// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#if DEBUG
import Metal
import UIKit
import YamamukiCore

/// 飛行ベンチマークに重ねる山名の札。地形と同じコマの中で描き、速く回しても札が遅れないようにする。見た目は眺望と同じ。
/// Android の BenchmarkLabels と同じ。
@MainActor final class BenchmarkLabels {
    private struct Label {
        let text: PanoramaLabelPen.Text
        let width, height: Double
        var texture: MTLTexture?
    }

    private let peaks: DronePeaks
    private let pen: PanoramaLabelPen
    private let maxCount: Int
    private let rowHeight: CGFloat
    private let tracker = DroneLabels(.live)
    private var labels: [Int: Label] = [:]
    private var dot, white: MTLTexture?

    init(peaks: DronePeaks, dark: Bool, textScale: Double, maxCount: Int) {
        self.peaks = peaks
        pen = PanoramaLabelPen(dark: dark, textScale: textScale)
        self.maxCount = maxCount
        rowHeight = pen.rowHeight
    }

    private func label(_ peak: Int) -> Label {
        if let known = labels[peak] { return known }
        let m = peaks.peaks[peak].mountain
        let text = pen.text(m.name, tagged: !m.displayTags.isEmpty)
        let made = Label(text: text, width: Double(pen.boxWidth(text).rounded(.up)), height: Double(pen.boxHeight(text, rowHeight: rowHeight).rounded(.up)))
        labels[peak] = made
        return made
    }

    /// 時刻 `time`(秒)に描く札の絵を、描く順に並べる。`size` は画面の大きさ、`scale` は 1 pt の画素数、`avoid` は札を重ねない所(pt)。
    func sprites(_ camera: DroneCamera, size: CGSize, scale: Double, time: Double, avoid: [PanoramaLabels.Area],
                 renderer: DroneRenderer) throws -> [DroneRenderer.Sprite] {
        let spots = peaks.spots(camera, width: size.width, height: size.height, time: time, labels: tracker)
        let candidates = spots.map { s in
            let l = label(s.peak)
            return DroneLabels.Candidate(id: peaks.peaks[s.peak].mountain.id, x: s.x, y: s.y, width: l.width, height: l.height,
                                         priority: s.priority, visible: s.visible)
        }
        let shown = tracker.update(time: time, candidates: candidates, width: size.width, height: size.height, maxCount: maxCount, avoid: avoid)
        let round = Int((5 * scale).rounded(.up))
        let dot = try self.dot ?? renderer.image(width: round, height: round) {
            $0.setFillColor(UIColor.white.cgColor)
            $0.fillEllipse(in: CGRect(x: 0, y: 0, width: round, height: round))
        }
        let white = try self.white ?? renderer.image(width: 1, height: 1) {
            $0.setFillColor(UIColor.white.cgColor)
            $0.fill(CGRect(x: 0, y: 0, width: 1, height: 1))
        }
        (self.dot, self.white) = (dot, white)
        var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0
        pen.pointerColor.getRed(&red, green: &green, blue: &blue, alpha: nil)
        func pixels(_ x: Double, _ y: Double, _ width: Double, _ height: Double) -> CGRect {
            CGRect(x: x * scale, y: y * scale, width: width * scale, height: height * scale)
        }
        var out: [DroneRenderer.Sprite] = []
        // 線と山頂の点は、山名より先にまとめて描く。
        for s in shown {
            let c = candidates[s.index]
            let line = SIMD4(Float(red), Float(green), Float(blue), 1) * Float(0.8 * s.alpha)
            out.append(.init(texture: white, rect: pixels(c.x - 0.5, s.bottom, 1, c.y - s.bottom), tint: line))
            out.append(.init(texture: dot, rect: pixels(c.x - 2.5, c.y - 2.5, 5, 5), tint: line))
        }
        for s in shown {
            let c = candidates[s.index], peak = spots[s.index].peak
            var l = label(peak)
            let texture = try l.texture ?? renderer.image(width: Int((l.width * scale).rounded(.up)), height: Int((l.height * scale).rounded(.up))) { cg in
                cg.scaleBy(x: scale, y: scale)
                pen.draw(cg, l.text, box: CGRect(x: 0, y: 0, width: l.width, height: l.height), alpha: 1)
            }
            l.texture = texture
            labels[peak] = l
            out.append(.init(texture: texture, rect: pixels(c.x - c.width / 2, s.bottom - c.height, c.width, c.height),
                             tint: SIMD4(repeating: Float(s.alpha))))
        }
        return out
    }
}
#endif

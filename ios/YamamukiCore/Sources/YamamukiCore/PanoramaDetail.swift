// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望を拡大したときに、画面に見えている範囲だけを画面の細かさで描き直して、360° の画像に重ねるための範囲を決める。
/// 描き直すのは画像だけで、時間のかかる標高の格子は眺望を作ったときのものを使う。Android の PanoramaDetail と同じ。
public enum PanoramaDetail {
    /// 読み込み中も完成後と同じ太さにするため、要求した画像の縦 2 画素分を使う。
    public static func ridgeWidth(base: PanoramaView, requested: PanoramaView?, screen: PanoramaScreen, displayScale: Double = 1) -> Double {
        max(1 / displayScale, 2 * (requested ?? base).degPerPx * screen.pxPerDeg * screen.verticalScale)
    }

    public static let tilePixels = 4 * 1024 * 1024

    /// 対象の全画素がタイルに収まるときの読み出し位置。
    public static func tileOffset(_ tile: PanoramaView, target: PanoramaView) -> (Int, Int)? {
        let step = tile.degPerPx
        guard step == target.degPerPx else { return nil }
        let dx = Heading.delta(tile.leftDeg, target.leftDeg) / step
        let dy = (tile.topDeg - target.topDeg) / step
        let x = Int(dx.rounded())
        let y = Int(dy.rounded())
        guard abs(Double(x) - dx) <= 1e-6, abs(Double(y) - dy) <= 1e-6,
              x >= 0, y >= 0, x + target.width <= tile.width, y + target.height <= tile.height else { return nil }
        return (x, y)
    }

    /// 最初は左右に画面幅の 1/5 ずつ、その後は直前の移動と同じ方向に 1 回分だけ用意する。
    public static func prefetch(_ base: PanoramaView, old: PanoramaView?, current: PanoramaView) -> [PanoramaView] {
        if let old, old.degPerPx == current.degPerPx {
            return ahead(base, old: old, current: current).map { [$0] } ?? []
        }
        guard current.height > 0, current.spanDeg < 360 else { return [] }
        let step = current.degPerPx
        let count = min(current.width / 5, tilePixels / 8 / current.height, Int(floor((360 - current.spanDeg) / (2 * step))))
        guard count > 0 else { return [] }
        return [current.width, -count].map { x in
            PanoramaView(degPerPx: step, topDeg: current.topDeg, bottomDeg: current.bottomDeg,
                         leftDeg: Heading.normalize(current.leftDeg + Double(x) * step), spanDeg: Double(count) * step)
        }
    }

    /// 同じ幅だけ続けて移動したときに必要になる帯。斜めや大きな移動では先読みしない。
    public static func ahead(_ base: PanoramaView, old: PanoramaView, current: PanoramaView) -> PanoramaView? {
        guard old.degPerPx == current.degPerPx, old.width == current.width, old.height == current.height else { return nil }
        let dx = Heading.delta(old.leftDeg, current.leftDeg)
        let dy = current.topDeg - old.topDeg
        guard (dx == 0) != (dy == 0) else { return nil }
        let next = PanoramaView(degPerPx: current.degPerPx, topDeg: current.topDeg + dy, bottomDeg: current.bottomDeg + dy,
                                leftDeg: Heading.normalize(current.leftDeg + dx), spanDeg: current.spanDeg)
        guard next.topDeg <= base.topDeg, next.bottomDeg >= base.bottomDeg,
              let change = update(old: current, next: next), change.strips.count == 1 else { return nil }
        let strip = change.strips[0].view
        return strip.width * strip.height <= tilePixels / 4 ? strip : nil
    }

    public struct Strip: Sendable {
        public let view: PanoramaView
        public let x, y: Int
    }

    /// 新しく描く帯と、前の画像から写す長方形の左上と貼り先。
    public struct Update: Sendable {
        public let strips: [Strip]
        public let oldX, oldY, newX, newY: Int
        public let copyWidth, copyHeight: Int
    }

    public static func update(old: PanoramaView, next: PanoramaView, gpu: Bool = false) -> Update? {
        let step = next.degPerPx
        guard old.degPerPx == step, old.width == next.width else { return nil }
        let shift = Heading.delta(old.leftDeg, next.leftDeg) / step
        let dx = Int(shift.rounded())
        guard abs(shift - Double(dx)) <= 1e-6, abs(dx) < next.width else { return nil }
        let width = next.width - abs(dx)
        let newX = max(0, -dx)

        // 360° 画像の上下端で切れる場合は、移動前後の高さが異なる。
        let rows = (old.topDeg - next.topDeg) / step
        let dy = Int(rows.rounded())
        guard abs(rows - Double(dy)) <= 1e-6, dy < old.height, dy > -next.height else { return nil }
        let oldY = max(0, dy)
        let newY = max(0, -dy)
        let height = min(old.height - oldY, next.height - newY)
        // GPU では縦横の帯を別々に描くと全体描画より遅くなる。
        if gpu && dx != 0 && height < next.height { return nil }

        // 左右の帯を全高にわたって描き、上下の帯からその分を除いて角の重複を防ぐ。
        var strips = [Strip]()
        if dx != 0 {
            let x = dx > 0 ? width : 0
            let view = PanoramaView(degPerPx: step, topDeg: next.topDeg, bottomDeg: next.bottomDeg,
                                    leftDeg: next.leftDeg + Double(x) * step, spanDeg: Double(abs(dx)) * step)
            strips.append(Strip(view: view, x: x, y: 0))
        }
        func addRows(_ y: Int, _ count: Int) {
            guard count > 0 else { return }
            let top = next.topDeg - Double(y) * step
            let view = PanoramaView(degPerPx: step, topDeg: top, bottomDeg: top - Double(count) * step,
                                    leftDeg: next.leftDeg + Double(newX) * step, spanDeg: Double(width) * step)
            strips.append(Strip(view: view, x: newX, y: y))
        }
        addRows(0, newY)
        addRows(newY + height, next.height - newY - height)
        guard !strips.isEmpty else { return nil }
        return Update(strips: strips, oldX: max(0, dx), oldY: oldY, newX: newX, newY: newY,
                      copyWidth: width, copyHeight: height)
    }

    /// 稜線の線は上下端で描き方が変わる。全体も帯も前後 2 行を含めて描き、必要な行だけ使う。
    public static func padded(_ view: PanoramaView, base: PanoramaView) -> (view: PanoramaView, firstRow: Int) {
        let step = view.degPerPx
        let above = min(2, max(0, Int(((base.topDeg - view.topDeg) / step).rounded())))
        let below = min(2, max(0, Int(((view.topDeg - base.bottomDeg) / step).rounded()) - view.height))
        let top = view.topDeg + Double(above) * step
        let bottom = view.topDeg - Double(view.height + below) * step
        return (PanoramaView(degPerPx: step, topDeg: top, bottomDeg: bottom, leftDeg: view.leftDeg, spanDeg: view.spanDeg), above)
    }

    /// 360° の画像の 1 画素が、画面でこの数の画素より大きく引き伸ばされるときに描き直す。
    static let minScale = 1.5

    /// 360° の画像の何倍まで細かく描くか。格子の間隔(近くで約 25 m)より細かくしても、形は細かくならない。
    static let maxFactor = 4

    /// 描き直す画像の画素数の上限(約 32 MB)。画面の大きい端末でメモリを使いすぎないようにする。
    static let maxPixels = 8_000_000.0

    /// 倍率の端数がこれ以下なら切り捨てる(わずかな拡大のために画素を増やさない)。
    private static let factorSlack = 0.25

    /// 画面の左右に余分に描く幅と、描き直さなくてよい余りの幅(画面に入る方位の幅に対する割合)。
    private static let sideRatio = 0.5
    private static let keepRatio = 0.1

    /// 画素数の上限に収めるために左右の余分を狭めるときの、最小の幅。
    private static let minSideRatio = 0.25

    /// 描く範囲の中央の方位を、画面に入る方位の幅のこの割合ごとに区切る(向きが少し動くたびに範囲を変えない)。
    private static let centerRatio = 0.2

    /// 画面 `screen`(大きさは端末の画素。高さは `heightPx`)に合わせて描き直す範囲。拡大していなくて描き直さなくてよければ nil。
    /// `maxPixels` を超えるときは、細かさを落とし、それでも超えれば左右の余分を狭める(収まらなければ nil)。
    /// `base` は 360° の画像の範囲。今描いてある範囲 `current` で足りていれば、それをそのまま返す。
    public static func view(base: PanoramaView, screen: PanoramaScreen, heightPx: Double, current: PanoramaView? = nil) -> PanoramaView? {
        guard screen.widthPx > 0, heightPx > 0 else { return nil }
        let scale = base.degPerPx * screen.pxPerDeg
        if scale < minScale { return nil }
        var factor = min(max(Int((scale - factorSlack).rounded(.up)), 2), maxFactor)
        let verticalPxPerDeg = screen.pxPerDeg * screen.verticalScale
        let topDeg = min(screen.horizonY / verticalPxPerDeg, base.topDeg)
        let bottomDeg = max((screen.horizonY - heightPx) / verticalPxPerDeg, base.bottomDeg)
        if topDeg - bottomDeg < base.degPerPx { return nil }
        let fov = screen.fovDeg
        // 描く範囲の幅(°)のうち、細かさ `factor` 倍で画素数の上限に収まる最大。
        func widestDeg(_ factor: Int) -> Double {
            maxPixels * pow(base.degPerPx / Double(factor), 2) / (topDeg - bottomDeg + 2 * base.degPerPx)
        }
        let wantedDeg = min(fov * (1 + 2 * sideRatio), 360)
        while factor > 2 && widestDeg(factor) < wantedDeg { factor -= 1 }
        let degPerPx = base.degPerPx / Double(factor)
        let spanDeg = min(wantedDeg, widestDeg(factor))
        if spanDeg < min(fov * (1 + 2 * minSideRatio), 360) { return nil }
        // 360° の画像と画素の境をそろえ、重ねたときに絵がずれないようにする。
        func snap(_ deg: Double, _ rule: FloatingPointRoundingRule) -> Double { (deg / base.degPerPx).rounded(rule) * base.degPerPx }
        let top = base.topDeg - snap(base.topDeg - topDeg, .down)
        let bottom = max(base.topDeg - snap(base.topDeg - bottomDeg, .up), base.bottomDeg)
        if let current, current.degPerPx == degPerPx {
            let center = Heading.delta(current.leftDeg + current.spanDeg / 2, screen.headingDeg)
            if abs(center) + fov * (0.5 + keepRatio) <= current.spanDeg / 2 {
                if current.topDeg >= topDeg, current.bottomDeg <= bottomDeg { return current }
                // 上下に動かす間は、方位が少し揺れても前と同じ列を使う。
                let shifted = PanoramaView(degPerPx: degPerPx, topDeg: top, bottomDeg: bottom,
                                           leftDeg: current.leftDeg, spanDeg: current.spanDeg)
                if Double(shifted.width * shifted.height) <= maxPixels { return shifted }
            }
        }
        let step = fov * centerRatio
        let center = (screen.headingDeg / step).rounded() * step
        return PanoramaView(
            degPerPx: degPerPx,
            topDeg: top,
            bottomDeg: bottom,
            leftDeg: Heading.normalize(snap(center - spanDeg / 2, .down)),
            spanDeg: min(snap(spanDeg, .up), 360)
        )
    }
}

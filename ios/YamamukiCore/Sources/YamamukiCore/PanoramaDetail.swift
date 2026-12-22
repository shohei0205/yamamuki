// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望を拡大したときに、画面に見えている範囲だけを画面の細かさで描き直して、360° の画像に重ねるための範囲を決める。
/// 描き直すのは画像だけで、時間のかかる標高の格子は眺望を作ったときのものを使う。Android の PanoramaDetail と同じ。
public enum PanoramaDetail {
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
        if let current, current.degPerPx == degPerPx, current.topDeg >= topDeg, current.bottomDeg <= bottomDeg {
            let center = Heading.delta(current.leftDeg + current.spanDeg / 2, screen.headingDeg)
            if abs(center) + fov * (0.5 + keepRatio) <= current.spanDeg / 2 { return current }
        }
        // 360° の画像と画素の境をそろえ、重ねたときに絵がずれないようにする。
        func snap(_ deg: Double, _ rule: FloatingPointRoundingRule) -> Double { (deg / base.degPerPx).rounded(rule) * base.degPerPx }
        let step = fov * centerRatio
        let center = (screen.headingDeg / step).rounded() * step
        return PanoramaView(
            degPerPx: degPerPx,
            topDeg: base.topDeg - snap(base.topDeg - topDeg, .down),
            bottomDeg: max(base.topDeg - snap(base.topDeg - bottomDeg, .up), base.bottomDeg),
            leftDeg: Heading.normalize(snap(center - spanDeg / 2, .down)),
            spanDeg: min(snap(spanDeg, .up), 360)
        )
    }
}

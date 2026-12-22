// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

/**
 * 眺望を拡大したときに、画面に見えている範囲だけを画面の細かさで描き直して、360° の画像に重ねるための範囲を決める。
 * 描き直すのは画像だけで、時間のかかる標高の格子は眺望を作ったときのものを使う。
 */
object PanoramaDetail {
    /** 360° の画像の 1 画素が、画面でこの数の画素より大きく引き伸ばされるときに描き直す。 */
    internal const val MIN_SCALE = 1.5

    /** 360° の画像の何倍まで細かく描くか。格子の間隔(近くで約 25 m)より細かくしても、形は細かくならない。 */
    internal const val MAX_FACTOR = 4

    /** 描き直す画像の画素数の上限(約 32 MB)。画面の大きい端末でメモリを使いすぎないようにする。 */
    internal const val MAX_PIXELS = 8_000_000.0

    /** 倍率の端数がこれ以下なら切り捨てる(わずかな拡大のために画素を増やさない)。 */
    private const val FACTOR_SLACK = 0.25

    /** 画面の左右に余分に描く幅と、描き直さなくてよい余りの幅(画面に入る方位の幅に対する割合)。 */
    private const val SIDE_RATIO = 0.5
    private const val KEEP_RATIO = 0.1

    /** 画素数の上限に収めるために左右の余分を狭めるときの、最小の幅。 */
    private const val MIN_SIDE_RATIO = 0.25

    /** 描く範囲の中央の方位を、画面に入る方位の幅のこの割合ごとに区切る(向きが少し動くたびに範囲を変えない)。 */
    private const val CENTER_RATIO = 0.2

    /**
     * 画面 [screen](高さは [heightPx])に合わせて描き直す範囲。拡大していなくて描き直さなくてよければ null。
     * [MAX_PIXELS] を超えるときは、細かさを落とし、それでも超えれば左右の余分を狭める(収まらなければ null)。
     * [base] は 360° の画像の範囲。今描いてある範囲 [current] で足りていれば、それをそのまま返す。
     */
    fun view(base: PanoramaView, screen: PanoramaScreen, heightPx: Double, current: PanoramaView? = null): PanoramaView? {
        if (screen.widthPx <= 0 || heightPx <= 0) return null
        val scale = base.degPerPx * screen.pxPerDeg
        if (scale < MIN_SCALE) return null
        var factor = ceil(scale - FACTOR_SLACK).toInt().coerceIn(2, MAX_FACTOR)
        val verticalPxPerDeg = screen.pxPerDeg * screen.verticalScale
        val topDeg = min(screen.horizonY / verticalPxPerDeg, base.topDeg)
        val bottomDeg = max((screen.horizonY - heightPx) / verticalPxPerDeg, base.bottomDeg)
        if (topDeg - bottomDeg < base.degPerPx) return null
        val fov = screen.fovDeg
        // 描く範囲の幅(°)のうち、細かさ factor 倍で画素数の上限に収まる最大。
        fun widestDeg(factor: Int): Double =
            MAX_PIXELS * (base.degPerPx / factor).pow(2) / (topDeg - bottomDeg + 2 * base.degPerPx)
        val wantedDeg = min(fov * (1 + 2 * SIDE_RATIO), 360.0)
        while (factor > 2 && widestDeg(factor) < wantedDeg) factor--
        val degPerPx = base.degPerPx / factor
        val spanDeg = min(wantedDeg, widestDeg(factor))
        if (spanDeg < min(fov * (1 + 2 * MIN_SIDE_RATIO), 360.0)) return null
        if (current != null && current.degPerPx == degPerPx && current.topDeg >= topDeg && current.bottomDeg <= bottomDeg) {
            val center = Heading.delta(current.leftDeg + current.spanDeg / 2, screen.headingDeg)
            if (abs(center) + fov * (0.5 + KEEP_RATIO) <= current.spanDeg / 2) return current
        }
        // 360° の画像と画素の境をそろえ、重ねたときに絵がずれないようにする。
        fun snapDown(deg: Double) = floor(deg / base.degPerPx) * base.degPerPx
        fun snapUp(deg: Double) = ceil(deg / base.degPerPx) * base.degPerPx
        val step = fov * CENTER_RATIO
        val center = round(screen.headingDeg / step) * step
        return PanoramaView(
            degPerPx = degPerPx,
            topDeg = base.topDeg - snapDown(base.topDeg - topDeg),
            bottomDeg = max(base.topDeg - snapUp(base.topDeg - bottomDeg), base.bottomDeg),
            leftDeg = Heading.normalize(snapDown(center - spanDeg / 2)),
            spanDeg = min(snapUp(spanDeg), 360.0),
        )
    }
}

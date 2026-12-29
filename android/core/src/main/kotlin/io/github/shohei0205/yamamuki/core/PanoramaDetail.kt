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
    /** 読み込み中も完成後と同じ太さにするため、要求した画像の縦 2 画素分を使う。 */
    fun ridgeWidth(base: PanoramaView, requested: PanoramaView?, screen: PanoramaScreen): Double =
        max(1.0, 2 * (requested ?: base).degPerPx * screen.pxPerDeg * screen.verticalScale)

    /** 描画済みのタイルに対象の全画素が収まるときの読み出し位置。北をまたぐ場合にも対応する。 */
    fun tileOffset(tile: PanoramaView, target: PanoramaView): Pair<Int, Int>? {
        val step = tile.degPerPx
        if (step != target.degPerPx) return null
        val dx = Heading.delta(tile.leftDeg, target.leftDeg) / step
        val dy = (tile.topDeg - target.topDeg) / step
        val x = round(dx).toInt()
        val y = round(dy).toInt()
        if (abs(x - dx) > 1e-6 || abs(y - dy) > 1e-6) return null
        if (x < 0 || y < 0 || x + target.width > tile.width || y + target.height > tile.height) return null
        return x to y
    }

    const val TILE_PIXELS = 4 * 1024 * 1024

    /** 最初は左右に画面幅の 1/5 ずつ、その後は直前の移動と同じ方向に 1 回分だけ用意する。 */
    fun prefetch(base: PanoramaView, old: PanoramaView?, current: PanoramaView): List<PanoramaView> {
        if (old != null && old.degPerPx == current.degPerPx) return listOfNotNull(ahead(base, old, current))
        if (current.height <= 0 || current.spanDeg >= 360.0) return emptyList()
        val step = current.degPerPx
        val count = minOf(current.width / 5, TILE_PIXELS / 8 / current.height,
            floor((360.0 - current.spanDeg) / (2 * step)).toInt())
        if (count < 1) return emptyList()
        return listOf(current.width, -count).map { x ->
            current.copy(leftDeg = Heading.normalize(current.leftDeg + x * step), spanDeg = count * step)
        }
    }

    /** 同じ幅だけ続けて移動したときに必要になる帯。斜めや大きな移動では先読みしない。 */
    fun ahead(base: PanoramaView, old: PanoramaView, current: PanoramaView): PanoramaView? {
        if (old.degPerPx != current.degPerPx || old.width != current.width || old.height != current.height) return null
        val dx = Heading.delta(old.leftDeg, current.leftDeg)
        val dy = current.topDeg - old.topDeg
        if ((dx == 0.0) == (dy == 0.0)) return null
        val next = current.copy(leftDeg = Heading.normalize(current.leftDeg + dx),
            topDeg = current.topDeg + dy, bottomDeg = current.bottomDeg + dy)
        if (next.topDeg > base.topDeg || next.bottomDeg < base.bottomDeg) return null
        val strip = update(current, next)?.strips?.singleOrNull()?.view ?: return null
        return strip.takeIf { it.width.toLong() * it.height <= TILE_PIXELS / 4 }
    }

    data class Strip(val view: PanoramaView, val x: Int, val y: Int)

    /** 新しく描く帯と、前の画像から写す長方形の左上と貼り先。 */
    data class Update(
        val strips: List<Strip>,
        val oldX: Int, val oldY: Int, val newX: Int, val newY: Int,
        val copyWidth: Int, val copyHeight: Int,
    )

    fun update(old: PanoramaView, next: PanoramaView, gpu: Boolean = false): Update? {
        val step = next.degPerPx
        if (old.degPerPx != step || old.width != next.width) return null
        val shift = Heading.delta(old.leftDeg, next.leftDeg) / step
        val dx = round(shift).toInt()
        if (abs(shift - dx) > 1e-6 || abs(dx) >= next.width) return null
        val width = next.width - abs(dx)
        val newX = max(0, -dx)

        // 360° 画像の上下端で切れる場合は、移動前後の高さが異なる。
        val rows = (old.topDeg - next.topDeg) / step
        val dy = round(rows).toInt()
        if (abs(rows - dy) > 1e-6 || dy >= old.height || dy <= -next.height) return null
        val oldY = max(0, dy)
        val newY = max(0, -dy)
        val height = min(old.height - oldY, next.height - newY)
        // GPU では縦横の帯を別々に描くと全体描画より遅くなる。
        if (gpu && dx != 0 && height < next.height) return null

        // 左右の帯を全高にわたって描き、上下の帯からその分を除いて角の重複を防ぐ。
        val strips = mutableListOf<Strip>()
        if (dx != 0) {
            val x = if (dx > 0) width else 0
            strips += Strip(next.copy(leftDeg = next.leftDeg + x * step, spanDeg = abs(dx) * step), x, 0)
        }
        fun addRows(y: Int, count: Int) {
            if (count <= 0) return
            val top = next.topDeg - y * step
            val view = PanoramaView(step, top, top - count * step, next.leftDeg + newX * step, width * step)
            strips += Strip(view, newX, y)
        }
        addRows(0, newY)
        addRows(newY + height, next.height - newY - height)
        if (strips.isEmpty()) return null
        return Update(strips, max(0, dx), oldY, newX, newY, width, height)
    }

    data class Padded(val view: PanoramaView, val firstRow: Int)

    /** 稜線の線は上下端で描き方が変わる。全体も帯も前後 2 行を含めて描き、必要な行だけ使う。 */
    fun padded(view: PanoramaView, base: PanoramaView): Padded {
        val step = view.degPerPx
        val above = round((base.topDeg - view.topDeg) / step).toInt().coerceIn(0, 2)
        val below = (round((view.topDeg - base.bottomDeg) / step).toInt() - view.height).coerceIn(0, 2)
        val top = view.topDeg + above * step
        val bottom = view.topDeg - (view.height + below) * step
        return Padded(view.copy(topDeg = top, bottomDeg = bottom), above)
    }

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
        // 360° の画像と画素の境をそろえ、重ねたときに絵がずれないようにする。
        fun snapDown(deg: Double) = floor(deg / base.degPerPx) * base.degPerPx
        fun snapUp(deg: Double) = ceil(deg / base.degPerPx) * base.degPerPx
        val top = base.topDeg - snapDown(base.topDeg - topDeg)
        val bottom = max(base.topDeg - snapUp(base.topDeg - bottomDeg), base.bottomDeg)
        if (current != null && current.degPerPx == degPerPx) {
            val center = Heading.delta(current.leftDeg + current.spanDeg / 2, screen.headingDeg)
            if (abs(center) + fov * (0.5 + KEEP_RATIO) <= current.spanDeg / 2) {
                if (current.topDeg >= topDeg && current.bottomDeg <= bottomDeg) return current
                // 上下に動かす間は、方位が少し揺れても前と同じ列を使う。
                val shifted = current.copy(topDeg = top, bottomDeg = bottom)
                if (shifted.width.toLong() * shifted.height <= MAX_PIXELS) return shifted
            }
        }
        val step = fov * CENTER_RATIO
        val center = round(screen.headingDeg / step) * step
        return PanoramaView(
            degPerPx = degPerPx,
            topDeg = top,
            bottomDeg = bottom,
            leftDeg = Heading.normalize(snapDown(center - spanDeg / 2)),
            spanDeg = min(snapUp(spanDeg), 360.0),
        )
    }
}

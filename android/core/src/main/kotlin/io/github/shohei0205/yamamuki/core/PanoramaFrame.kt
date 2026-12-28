// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 眺望で見ている所。[headingDeg] は画面の中央の方位、[fovDeg] は画面の幅に入る方位の幅、
 * [tiltDeg] はふだんの高さから景色を上下にずらした角度(°)。見上げる向き(景色が下がる向き)が正。
 */
data class PanoramaAim(val headingDeg: Double, val fovDeg: Double, val tiltDeg: Double = 0.0)

/**
 * 眺望を出す画面の大きさと、眺望の上下の範囲。スワイプとピンチで見る所([PanoramaAim])を決める。
 * [bottomInsetPx] は、ふだん画像の下端を置く、画面の下端からの高さ。[skylineDeg] は稜線の目安、[highestDeg] は最も高い稜線、
 * [bottomDeg] は画像の下端の角度(°)。眺望が無ければ NaN にする(上下には動かさない)。
 * [initialFovDeg] は、ピンチするまでの方位の幅([PanoramaScreen.initialFov])。これより狭いときを拡大中とする。
 */
data class PanoramaFrame(
    val widthPx: Double,
    val heightPx: Double,
    val bottomInsetPx: Double,
    val skylineDeg: Double,
    val highestDeg: Double,
    val bottomDeg: Double,
    val initialFovDeg: Double,
    val skylineRatio: Double = PanoramaScreen.SKYLINE_RATIO,
    val verticalScale: Double = 1.0,
) {
    /** ピンチするまでと比べた倍率。1 より大きければ拡大中。 */
    fun zoom(fovDeg: Double): Double = initialFovDeg / fovDeg

    private fun verticalPxPerDeg(fovDeg: Double) = PanoramaScreen.pxPerDeg(widthPx, fovDeg) * verticalScale

    private fun baseHorizonY(fovDeg: Double) =
        PanoramaScreen.horizonY(heightPx, verticalPxPerDeg(fovDeg), skylineDeg, skylineRatio)

    /**
     * 上下にずらせる角度の範囲。見下ろす側は、画像の下端がふだんの高さ([bottomInsetPx])に来るまで、見上げる側は、最も高い稜線が
     * ふだんの稜線の高さに来るまで。拡大していなければずらせず、倍率が [FULL_RANGE_ZOOM] になるまで少しずつ広げる
     * (縮小して元の倍率に戻すとき、景色が跳ばずに元の高さへ戻るように)。
     */
    fun tiltRange(fovDeg: Double): ClosedFloatingPointRange<Double> {
        val zoom = zoom(fovDeg)
        if (widthPx <= 0 || zoom <= 1 || skylineDeg.isNaN() || highestDeg.isNaN() || bottomDeg.isNaN()) return 0.0..0.0
        val vertical = verticalPxPerDeg(fovDeg)
        val base = baseHorizonY(fovDeg)
        val opened = min(1.0, ln(zoom) / ln(FULL_RANGE_ZOOM))
        val down = min(0.0, (heightPx - bottomInsetPx - base) / vertical + bottomDeg)
        val up = max(0.0, (heightPx * skylineRatio - base) / vertical + highestDeg)
        return down * opened..up * opened
    }

    /** [aim] のずれを、ずらせる範囲に収めたもの。 */
    fun fit(aim: PanoramaAim): PanoramaAim = aim.copy(tiltDeg = aim.tiltDeg.coerceIn(tiltRange(aim.fovDeg)))

    /** [aim] を画面に出すときの位置。 */
    fun screen(aim: PanoramaAim): PanoramaScreen {
        val shown = fit(aim)
        return PanoramaScreen(
            widthPx, shown.headingDeg, PanoramaScreen.pxPerDeg(widthPx, shown.fovDeg),
            baseHorizonY(shown.fovDeg) + shown.tiltDeg * verticalPxPerDeg(shown.fovDeg), verticalScale,
        )
    }

    /** 今の位置から上下に動かせる距離。境界を越えた分は描画のときだけ加える。 */
    fun travel(aim: PanoramaAim): ClosedFloatingPointRange<Double> {
        val range = tiltRange(aim.fovDeg)
        if (range.start == range.endInclusive) return 0.0..0.0
        val y = aim.tiltDeg.coerceIn(range)
        val scale = verticalPxPerDeg(aim.fovDeg)
        return (range.start - y) * scale..(range.endInclusive - y) * scale
    }

    fun displayTilt(aim: PanoramaAim, pull: EdgePull): Double =
        if (pull.distance == 0.0 || widthPx <= 0 || zoom(aim.fovDeg) <= 1) aim.tiltDeg
        else aim.tiltDeg + pull.offset(heightPx * 0.16) / verticalPxPerDeg(aim.fovDeg)

    /** 一本指で ([dxPx], [dyPx]) 画素動かしたあとに見る所。向きは [turns](手動モード)のときだけ変える。 */
    fun swiped(aim: PanoramaAim, dxPx: Double, dyPx: Double, turns: Boolean): PanoramaAim {
        if (widthPx <= 0 || !dxPx.isFinite() || !dyPx.isFinite()) return aim
        val shown = fit(aim)
        return fit(shown.copy(
            headingDeg = if (turns) PanoramaScreen.swipedHeading(aim.headingDeg, dxPx, widthPx, aim.fovDeg) else aim.headingDeg,
            tiltDeg = shown.tiltDeg + dyPx / verticalPxPerDeg(aim.fovDeg),
        ))
    }

    /**
     * 二本指で [zoom] 倍し、指の中点が ([fromX], [fromY]) から ([toX], [toY]) へ動いたあとに見る所。中点にあった景色が中点に
     * 残るようにする。上下はずらせる範囲で合わせ、左右は [turns](手動モード)のときだけ合わせる(方位モードの向きは端末で決まる)。
     */
    fun pinched(aim: PanoramaAim, zoom: Double, fromX: Double, fromY: Double, toX: Double, toY: Double, turns: Boolean): PanoramaAim {
        if (widthPx <= 0 || !fromX.isFinite() || !fromY.isFinite() || !toX.isFinite() || !toY.isFinite()) return aim
        val before = screen(aim)
        val elevation = (before.horizonY - fromY) / (before.pxPerDeg * verticalScale)
        val fov = PanoramaScreen.zoomedFov(aim.fovDeg, zoom.toFloat())
        val vertical = verticalPxPerDeg(fov)
        val heading = if (!turns) aim.headingDeg else Heading.normalize(
            aim.headingDeg + (fromX - widthPx / 2) / before.pxPerDeg - (toX - widthPx / 2) / PanoramaScreen.pxPerDeg(widthPx, fov),
        )
        return fit(PanoramaAim(heading, fov, elevation + (toY - baseHorizonY(fov)) / vertical))
    }

    companion object {
        /** 上下にずらせる範囲を、いっぱいまで広げる倍率。 */
        const val FULL_RANGE_ZOOM = 1.5
    }
}

/** 眺望を拡大しているとき、画面の中央に近い山の名前を先に出すための並べ方。 */
object PanoramaFocus {
    /** 中央から画面の幅の半分だけ離れた山の順を、倍率が 2 倍になるごとに下げる量(°。[PanoramaPeak.priority] と同じ尺度)。 */
    const val CENTER_WEIGHT_DEG = 4.0

    /** もう出ている山の順を、倍率が 2 倍になるごとに上げる量(°)。中央からの距離が同じくらいの山が、向きの揺れで入れ替わり続けるのを防ぐ。 */
    const val KEEP_BONUS_DEG = 0.5

    /** 山 1 つ。[priority] はふだんの順、[distance] は中央から山頂までの距離(画面の幅の半分を 1 とする)、[shown] は山名が出ているか。 */
    data class Peak(val priority: Double, val distance: Double, val shown: Boolean)

    /**
     * [peaks](ふだんの順)を、山名を出す順に並べた番号。[zoom]([PanoramaFrame.zoom])が大きいほど中央に近い山を先にし、
     * 拡大していなければ([zoom] が 1 以下)、ふだんの順のまま返す。
     */
    fun order(peaks: List<Peak>, zoom: Double): List<Int> {
        if (!(zoom > 1)) return peaks.indices.toList()
        val strength = ln(zoom) / ln(2.0)
        return peaks.indices.sortedByDescending { i ->
            val p = peaks[i]
            p.priority + strength * ((if (p.shown) KEEP_BONUS_DEG else 0.0) - CENTER_WEIGHT_DEG * p.distance)
        }
    }
}

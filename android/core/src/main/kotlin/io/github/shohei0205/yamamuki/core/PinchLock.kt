// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/** 二本指の 1 回分の動き。拡大の倍率 [zoom] と、回した角度 [rotationDeg]。 */
data class PinchStep(val zoom: Double, val rotationDeg: Double)

/**
 * 二本指で拡大・縮小を始めたら、地図を回さないようにする(設定の「別々」)。回転を始めたときは、拡大・縮小も一緒にできる。
 * 指が [SLOP] だけ動くまではどちらもせず、そこまでの動きが大きかった方に決める。拡縮の限界付近では、回転中の小さな倍率の変化を無視する。
 */
class PinchLock {
    private enum class Mode { ZOOM, ROTATE, BOTH }

    private var mode: Mode? = null
    private var logZoom = 0.0
    private var rotationRad = 0.0

    /** 触れている指の数が [from] から [to] になった。二本指を置き直したら、どちらにするかを決め直す。 */
    fun fingersChanged(from: Int, to: Int) {
        if (from >= 2 || to < 2) return
        mode = null
        logZoom = 0.0
        rotationRad = 0.0
    }

    /** 直前からの倍率 [zoom] と角度 [rotationDeg] のうち、使うものだけを返す。[span] は二本の指の間隔(dp)。 */
    fun filter(zoom: Double, rotationDeg: Double, span: Double, rangeKm: Double? = null, separate: Boolean = true): PinchStep {
        if (!zoom.isFinite() || zoom <= 0 || !rotationDeg.isFinite() || !span.isFinite()) return NONE
        // 限界から 1 割以内で始めたときは「同時」でも、指の間隔のぶれでバネが回転を止めないようにする。
        val nearLimit = rangeKm != null && (rangeKm <= DialGeometry.MIN_RANGE_KM * 1.1 || rangeKm >= DialGeometry.MAX_RANGE_KM / 1.1)
        if (mode == null && !separate && !nearLimit) mode = Mode.BOTH
        if (mode == Mode.BOTH) return PinchStep(zoom, rotationDeg)
        if (mode == Mode.ZOOM) return PinchStep(zoom, 0.0)
        logZoom += ln(zoom)
        rotationRad += Math.toRadians(rotationDeg)
        // どちらも間隔を掛けると指の動いた長さになるので、そのまま比べられる。
        if (max(abs(logZoom), abs(rotationRad)) * span >= SLOP) {
            val rotating = abs(rotationRad) > abs(logZoom)
            // 回転中も指の動きを区切って比べ、間隔の変化が勝ったら拡縮も受け付ける。
            mode = when {
                rotating && nearLimit -> Mode.ROTATE
                !rotating && separate && mode == null -> Mode.ZOOM
                else -> Mode.BOTH
            }
            logZoom = 0.0
            rotationRad = 0.0
            if (nearLimit && mode == Mode.BOTH) return PinchStep(zoom, rotationDeg)
        }
        if (mode == Mode.ROTATE) return PinchStep(1.0, rotationDeg)
        // 決めるまでの動きは捨てる。まとめて動かすと、決めた瞬間に地図が飛んで見えるため。
        return NONE
    }

    companion object {
        /** どちらにするかを決めるまでに指を動かす長さ(dp)。一本指のドラッグの動き始めと同じくらい。 */
        const val SLOP = 8.0

        private val NONE = PinchStep(1.0, 0.0)
    }
}

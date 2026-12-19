// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 前に計算した眺望の格子の段([PanoramaRing])の値(標高・地表の濃さ)を、近くへ動いた視点の同じ段に写して使い回す。
 * 外側の粗い段は、視点が少し動いても中身がほとんど変わらないので、作り直す時間(格子の計算と地表の読み込み)を省ける。
 * 新しい点の値は、前の格子の周りの 4 点から直線で求める。前の格子の外になる点([missing])は、計算し直す。
 *
 * 写したものをさらに写すと少しずつぼやけるので、写すもとは、いつもその場で計算した段にする。
 */
class PanoramaRingShift private constructor(
    val ring: PanoramaRing,
    /** 新しい点の、前の格子での位置のずれ(列・行、点の間隔が 1)。 */
    private val shiftA: Double,
    private val shiftB: Double,
) {
    /** 前の格子の外になり、計算し直す点の番号(小さい順)。 */
    val missing: IntArray

    init {
        val n = ring.samples
        val out = ArrayList<Int>()
        for (b in 0 until n) {
            for (a in 0 until n) {
                if (!inside(a + shiftA, n) || !inside(b + shiftB, n)) out += b * n + a
            }
        }
        missing = out.toIntArray()
    }

    /** 前の格子の標高 [old] を写す。前の格子の外の点([missing])は NaN。周りにデータの無い点(NaN)があれば、いちばん近い点の値にする。 */
    fun heights(old: FloatArray): FloatArray {
        val n = ring.samples
        require(old.size == n * n) { "標高の数が段と合わない" }
        val out = FloatArray(n * n) { Float.NaN }
        forEachInside { i, a0, b0, fa, fb ->
            val v00 = old[b0 * n + a0]
            val v10 = old[b0 * n + a0 + 1]
            val v01 = old[(b0 + 1) * n + a0]
            val v11 = old[(b0 + 1) * n + a0 + 1]
            out[i] = if (v00.isNaN() || v10.isNaN() || v01.isNaN() || v11.isNaN()) {
                old[(b0 + fb.roundToInt()) * n + a0 + fa.roundToInt()]
            } else {
                ((v00 * (1 - fa) + v10 * fa) * (1 - fb) + (v01 * (1 - fa) + v11 * fa) * fb).toFloat()
            }
        }
        return out
    }

    /** 前の格子の地表の濃さ [old](0〜255)を写す。前の格子の外の点([missing])は 0。 */
    fun bytes(old: ByteArray): ByteArray {
        val n = ring.samples
        require(old.size == n * n) { "地表の数が段と合わない" }
        val out = ByteArray(n * n)
        forEachInside { i, a0, b0, fa, fb ->
            fun v(a: Int, b: Int) = (old[b * n + a].toInt() and 0xFF).toDouble()
            val value = (v(a0, b0) * (1 - fa) + v(a0 + 1, b0) * fa) * (1 - fb) + (v(a0, b0 + 1) * (1 - fa) + v(a0 + 1, b0 + 1) * fa) * fb
            out[i] = value.roundToInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    /** 前の格子の内側の新しい点ごとに、番号と、前の格子の左上の点(列 [a0]・行 [b0])と、その点からのずれを渡す。 */
    private inline fun forEachInside(block: (i: Int, a0: Int, b0: Int, fa: Double, fb: Double) -> Unit) {
        val n = ring.samples
        for (b in 0 until n) {
            val y = b + shiftB
            if (!inside(y, n)) continue
            val b0 = floor(y).toInt().coerceAtMost(n - 2)
            val fb = y - b0
            for (a in 0 until n) {
                val x = a + shiftA
                if (!inside(x, n)) continue
                val a0 = floor(x).toInt().coerceAtMost(n - 2)
                block(b * n + a, a0, b0, x - a0, fb)
            }
        }
    }

    companion object {
        /** 使い回す段の、点の間隔の下限(km)。これより細かい内側の段は、写すとぼやけるので毎回計算する。 */
        const val MIN_STEP_KM = 0.25

        /** 使い回せる視点の動きの上限(段の半径に対する割合)。 */
        const val MAX_SHIFT_RATIO = 0.1

        /**
         * 緯度 [fromLat]・経度 [fromLon] を視点に計算した段 [ring] を、視点 [toLat]・[toLon] で使い回すときの写し方。
         * 段が細かすぎる([MIN_STEP_KM] 未満)か、動きが大きすぎる(半径の [MAX_SHIFT_RATIO] 倍を超える)ときは null(計算し直す)。
         */
        fun of(ring: PanoramaRing, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): PanoramaRingShift? {
            if (ring.stepKm < MIN_STEP_KM) return null
            val distance = GeoMath.distanceKm(fromLat, fromLon, toLat, toLon)
            if (distance > ring.halfKm * MAX_SHIFT_RATIO) return null
            val bearing = Math.toRadians(GeoMath.bearingDeg(fromLat, fromLon, toLat, toLon))
            // 新しい点は、前の視点から見て東へ distance·sin・北へ distance·cos ずれた所にある。行は北が上(番号が小さい)。
            return PanoramaRingShift(ring, distance * sin(bearing) / ring.stepKm, -distance * cos(bearing) / ring.stepKm)
        }

        private fun inside(x: Double, n: Int): Boolean = x >= 0 && x <= n - 1
    }
}

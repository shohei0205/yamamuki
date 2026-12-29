// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 眺望で、足もとの地形が景色を遮らないように下げる量。視点([eyeM] m)は動かさず、視点から [RADIUS_M] m 以内で [targetM] m より
 * 高い所をそこまで下げ、[RADIUS_M] の 2 倍の距離までで元の高さへ戻す。もともと低い所は変えない。視点と足もとの両方よりはっきり高い所
 * (目の前の岩峰や、見上げる斜面)は景色そのものなので、高いほど下げる量を減らし、[KEEP_FULL_M] m 以上高ければ下げない。
 *
 * [targetM] は、視点を囲む円周の 8 方向の標高の中央値を、視点の [DEPTH_M]〜[CLEARANCE_M] m 下に収めた高さ。中央値を使うのは、
 * 一方向だけの深い谷や高い岩に引っ張られないため。標高の分かる方向が 4 つに満たなければ null にし、地点ごとの標高から
 * 半径の 2 割を引いた高さを中央値の代わりに使う。
 */
class PanoramaFoot(val eyeM: Double, val targetM: Double?, private val keepBaseM: Double = eyeM) {
    /** 視点から [distanceKm] km の地点の標高 [heightM] m を、下げたあとの標高。もとの標高が正なら 0 m までは下げない。 */
    fun lower(heightM: Double, distanceKm: Double): Double {
        val t = ((distanceKm * 1000 - RADIUS_M) / RADIUS_M).coerceIn(0.0, 1.0)
        val rise = ((heightM - keepBaseM - KEEP_START_M) / (KEEP_FULL_M - KEEP_START_M)).coerceIn(0.0, 1.0)
        val weight = (1 - t * t * (3 - 2 * t)) * (1 - rise * rise * (3 - 2 * rise))
        val target = targetM ?: clampTarget(eyeM, heightM - RADIUS_M * FALLBACK_RATIO)
        // 標高が分からない所(NaN)は、比べても成り立たないのでそのまま返る。
        if (weight <= 0 || !(heightM > target)) return heightM
        val lowered = heightM - (heightM - target) * weight
        return if (heightM > 0) max(lowered, min(heightM, MIN_LAND_M)) else lowered
    }

    companion object {
        /** 下げる深さの上限(視点からの高さの差、m)と、下げ切る半径(m)。 */
        const val DEPTH_M = 10.0
        const val RADIUS_M = 100.0

        /** 周りが視点より高くても、視点の下に確保する空間(m)。 */
        const val CLEARANCE_M = 2.0

        /** 下げる量を減らし始める、視点と足もとの高い方からの高さ(m)と、まったく下げなくなる高さ(m)。 */
        const val KEEP_START_M = 10.0
        const val KEEP_FULL_M = 30.0

        private const val DIRECTIONS = 8
        private const val MIN_DIRECTIONS = 4
        private const val FALLBACK_RATIO = 0.2

        /** 標高が正の地点で、足もとを下げるときに残す高さ(m)。 */
        private const val MIN_LAND_M = 0.1

        private fun clampTarget(eyeM: Double, referenceM: Double) = referenceM.coerceIn(eyeM - DEPTH_M, eyeM - CLEARANCE_M)

        /** [grid] の視点のまわりの標高から、視点の高さ [eyeM] m のときの下げ方を決める。 */
        fun of(grid: PanoramaGrid, eyeM: Double): PanoramaFoot {
            // 地形の補間で足もとが視点より高くても、そこから突き出た岩峰だけを残す。
            val center = grid.heightAt(0.0, 0.0)
            val keepBaseM = if (center.isFinite()) max(eyeM, center) else eyeM
            val around = (0 until DIRECTIONS)
                .map { it * 2 * PI / DIRECTIONS }
                .map { grid.heightAt(RADIUS_M / 1000 * sin(it), RADIUS_M / 1000 * cos(it)) }
                .filter { !it.isNaN() }
                .sorted()
            if (around.size < MIN_DIRECTIONS) return PanoramaFoot(eyeM, null, keepBaseM)
            val median = (around[(around.size - 1) / 2] + around[around.size / 2]) / 2
            return PanoramaFoot(eyeM, clampTarget(eyeM, median), keepBaseM)
        }

        /** [grid] の足もとを下げた格子。もとの格子は変えない(標高の配列は、次の眺望に使い回すことがあるため)。 */
        fun lowered(grid: PanoramaGrid, eyeM: Double): PanoramaGrid {
            val foot = of(grid, eyeM)
            val heights = grid.rings.mapIndexed { k, ring ->
                val out = grid.heights[k].copyOf()
                val n = ring.samples
                for (b in 0 until n) {
                    val north = ring.halfKm - b * ring.stepKm
                    if (north > REACH_KM || north < -REACH_KM) continue
                    for (a in 0 until n) {
                        val east = a * ring.stepKm - ring.halfKm
                        if (east > REACH_KM || east < -REACH_KM) continue
                        val i = b * n + a
                        out[i] = foot.lower(out[i].toDouble(), hypot(east, north)).toFloat()
                    }
                }
                out
            }
            return PanoramaGrid(grid.rings, heights, foot, grid, grid.limitKm)
        }

        /** 下げる範囲の端(km)。 */
        internal const val REACH_KM = RADIUS_M * 2 / 1000
    }
}

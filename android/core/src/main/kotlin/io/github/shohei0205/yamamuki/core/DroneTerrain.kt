// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 飛行ベンチマーク([BenchmarkFlight])で描く地形。眺望の格子([PanoramaGrid])を、GPU で立体として描けるように、
 * 標高の無い所を 0 m にし、段の境目の高さをそろえて持つ。渡した標高の配列は変えない。
 * iOS の DroneTerrain と同じ(動画の書き出しだけで使うものは iOS にしか無い)。
 */
class DroneTerrain(rings: List<PanoramaRing>, heights: List<FloatArray>) {
    /** 眺望の格子 [grid] から作る。 */
    constructor(grid: PanoramaGrid) : this(grid.rings, grid.heights)

    val grid: PanoramaGrid

    init {
        val joined = heights.map { h -> FloatArray(h.size) { TerrainPanorama.surfaceM(h[it].toDouble()).toFloat() } }
        for (k in rings.size - 2 downTo 0) join(joined[k], rings[k], joined[k + 1], rings[k + 1])
        grid = PanoramaGrid(rings, joined, limitKm = rings.last().halfKm)
    }

    fun heights(level: Int): FloatArray = grid.heights[level]

    /** 段の端の高さを外側の段にそろえ、端から [JOIN_CELLS] 点のあいだで、もとの高さへ少しずつ戻す。 */
    private fun join(inner: FloatArray, ring: PanoramaRing, outer: FloatArray, outerRing: PanoramaRing) {
        val n = ring.samples
        val m = outerRing.samples
        fun outside(a: Int, b: Int): Float {
            val gx = (a * ring.stepKm - ring.halfKm + outerRing.halfKm) / outerRing.stepKm
            val gy = (b * ring.stepKm - ring.halfKm + outerRing.halfKm) / outerRing.stepKm
            val i = min((gx + 1e-6).toInt(), m - 2)
            val j = min((gy + 1e-6).toInt(), m - 2)
            val fx = max(0.0, gx - i).toFloat()
            val fy = max(0.0, gy - j).toFloat()
            val top = outer[j * m + i] * (1 - fx) + outer[j * m + i + 1] * fx
            val bottom = outer[(j + 1) * m + i] * (1 - fx) + outer[(j + 1) * m + i + 1] * fx
            return top * (1 - fy) + bottom * fy
        }
        for (b in 0 until n) {
            for (a in 0 until n) {
                val edge = minOf(minOf(a, b), minOf(n - 1 - a, n - 1 - b))
                if (edge >= JOIN_CELLS) continue
                val own = edge / JOIN_CELLS.toFloat()
                inner[b * n + a] = inner[b * n + a] * own + outside(a, b) * (1 - own)
            }
        }
    }

    /**
     * 段 [level] の三角形の頂点の番号。内側の段が四角形の全体を覆う所は除く(内側の段の端が外側の段の点の上に無いときも、
     * 境目にすき間を作らない)。稜線がのこぎりの歯のように見えないよう、四角形ごとに、高さの近い方の角を結ぶ対角線で分ける。
     */
    fun triangles(level: Int): IntArray {
        val ring = grid.rings[level]
        val n = ring.samples
        val h = grid.heights[level]
        val hole = if (level == 0) -1.0 else grid.rings[level - 1].halfKm - ring.stepKm / 2 + 1e-6
        val out = IntArray((n - 1) * (n - 1) * 6)
        var count = 0
        for (b in 0 until n - 1) {
            val y = abs((b + 0.5) * ring.stepKm - ring.halfKm)
            for (a in 0 until n - 1) {
                if (y <= hole && abs((a + 0.5) * ring.stepKm - ring.halfKm) <= hole) continue
                val p = b * n + a
                val q = p + 1
                val r = p + n
                val s = r + 1
                val falling = abs(h[p] - h[s]) < abs(h[q] - h[r])
                out[count++] = p
                out[count++] = r
                out[count++] = if (falling) s else q
                out[count++] = if (falling) p else q
                out[count++] = if (falling) s else r
                out[count++] = if (falling) q else s
            }
        }
        return out.copyOf(count)
    }

    /** 段 [level] の点の、東と北への傾き(1 m 進むと何 m 上がるか)を交互に並べたもの。陰影に使う。iOS ではシェーダーで求める。 */
    fun slopes(level: Int): FloatArray {
        val ring = grid.rings[level]
        val n = ring.samples
        val stepM = (ring.stepKm * 1000).toFloat()
        val h = grid.heights[level]
        val out = FloatArray(n * n * 2)
        for (b in 0 until n) {
            val top = max(b - 1, 0)
            val bottom = min(b + 1, n - 1)
            for (a in 0 until n) {
                val left = max(a - 1, 0)
                val right = min(a + 1, n - 1)
                val i = (b * n + a) * 2
                out[i] = (h[b * n + right] - h[b * n + left]) / ((right - left) * stepM)
                out[i + 1] = (h[top * n + a] - h[bottom * n + a]) / ((bottom - top) * stepM)
            }
        }
        return out
    }

    /** 地面の標高(m)。 */
    fun groundM(east: Double, north: Double): Double = TerrainPanorama.surfaceM(grid.heightAt(east / 1000, north / 1000))

    /** 描くのに使う色と光。眺望([TerrainPanorama.render])と同じ見た目にするため、同じ値から作る。 */
    object Look {
        const val LUT_SIZE = 512
        const val LUT_STEP_M = 8.0

        /**
         * 標高 [LUT_STEP_M] ごとの地面の色(0xAARRGGBB)。地表データが無いとき・森林でない所・森林の順に [LUT_SIZE] 個ずつ。
         */
        val colors: IntArray = doubleArrayOf(Double.NaN, 0.0, 1.0).flatMap { forest ->
            (0 until LUT_SIZE).map { PanoramaPalette.VIEW.ground(it * LUT_STEP_M, sea = false, shade = 1.0, haze = 0.0, forest = forest) }
        }.toIntArray()
        val sea: Int = PanoramaPalette.VIEW.sea
        val sky: Int = PanoramaPalette.VIEW.skyHorizon
        val haze: Int = PanoramaPalette.VIEW.haze
        const val GAP: Int = PanoramaCover.DIAL_GROUND_RGB

        /** 光の来る向き(東、北、上)。 */
        val light: DoubleArray = TerrainPanorama.lightVector()
        val shadeStrength: Double = PanoramaPalette.VIEW.shadeStrength
        const val HAZE_KM: Double = TerrainPanorama.HAZE_KM
    }

    companion object {
        private const val JOIN_CELLS = 16

        /** 段 [level] の点の森林・水域・データの無い所の濃さ(0〜255)を、下位のバイトから順に詰めたもの。 */
        fun covers(cover: PanoramaCover, level: Int): IntArray {
            val f = cover.forest[level]
            val w = cover.water[level]
            val g = cover.gaps[level]
            return IntArray(f.size) { (f[it].toInt() and 0xFF) or ((w[it].toInt() and 0xFF) shl 8) or ((g[it].toInt() and 0xFF) shl 16) }
        }
    }
}

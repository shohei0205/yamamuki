// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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

    /** 中心から東・北へ何 m かと、標高(m)。 */
    data class Spot(val east: Double, val north: Double, val altitudeM: Double)

    /** 山の札を付ける地点。山データの位置と標高は、地形の山頂と少しずれるので、まわりのいちばん高い所にする。 */
    fun summit(east: Double, north: Double): Spot {
        var best = Spot(east, north, groundM(east, north))
        val step = grid.stepAt(east / 1000, north / 1000) * 1000
        // 遠くの粗い段では、隣の山まで移らないよう 1 点の間隔まで。
        val reach = max(80.0, min(step, 250.0))
        for (i in -4..4) {
            for (j in -4..4) {
                val e = east + i / 4.0 * reach
                val n = north + j / 4.0 * reach
                val z = groundM(e, n)
                if (z > best.altitudeM) best = Spot(e, n, z)
            }
        }
        return best
    }

    /** 山頂 [summit] が、まわり 1.5km の地面の平均より何 m 高いか。山名を出す順に使う。 */
    fun reliefM(summit: Spot): Double {
        val around = (0 until 16).sumOf { i -> groundM(summit.east + 1500 * sin(i * PI / 8), summit.north + 1500 * cos(i * PI / 8)) }
        return max(0.0, summit.altitudeM - around / 16)
    }

    /** [camera] から [target] が、手前の地形に隠れずに見えるか。[slack] は、隠れても見えていることにする角度(ラジアン)。 */
    fun isVisible(target: Spot, camera: DroneCamera, slack: Double = 0.0015): Boolean {
        val dx = target.east - camera.east
        val dy = target.north - camera.north
        val flat = hypot(dx, dy)
        if (flat < 1) return true
        val slope = (target.altitudeM - camera.altitudeM - flat * flat * DroneCamera.DROP_PER_M2) / flat
        // 山頂のまわりの格子の粗さで隠れたことにならないよう、手前で調べるのをやめる。
        val end = flat - max(60.0, grid.stepAt(target.east / 1000, target.north / 1000) * 1500)
        var d = 20.0
        while (d < end) {
            val ground = groundM(camera.east + dx * d / flat, camera.north + dy * d / flat)
            if ((ground - camera.altitudeM - d * d * DroneCamera.DROP_PER_M2) / d > slope + slack) return false
            d += max(20.0, d * 0.01)
        }
        return true
    }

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

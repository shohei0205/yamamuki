// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * 眺望の格子の点の地表(森林と水域の濃さ、0〜255)。[PanoramaGrid] と同じ段([rings])・同じ並びで持つ。
 * 地形の色を、標高だけでなく森林・水域で塗り分けるのに使う([TerrainPanorama.render])。
 */
class PanoramaCover(val rings: List<PanoramaRing>, internal val forest: List<ByteArray>, internal val water: List<ByteArray>) {
    init {
        require(rings.isNotEmpty() && rings.size == forest.size && rings.size == water.size) { "格子の段と地表の数が合わない" }
        for (k in rings.indices) {
            val count = rings[k].samples * rings[k].samples
            require(forest[k].size == count && water[k].size == count) { "${k} 段目の地表の数が合わない" }
        }
    }

    /** 視点から東へ [eastKm]・北へ [northKm] の地点の森林の割合(0〜1)。格子の外は NaN。 */
    fun forestAt(eastKm: Double, northKm: Double): Double = withCover(eastKm, northKm) { f, _ -> f }

    /**
     * 視点から東へ [eastKm]・北へ [northKm] の地点を水面として塗る割合(0〜1)。格子の外は 0。
     * データの水域の濃さは、川のように細いものほど薄いので、[WATER_LOW] から [WATER_HIGH] の間で 0 から 1 に立ち上げる。
     */
    fun waterAt(eastKm: Double, northKm: Double): Double {
        return withCover(eastKm, northKm) { _, w -> w }
    }

    private fun waterRatio(v: Double): Double {
        if (v.isNaN()) return 0.0
        val t = ((v - WATER_LOW) / (WATER_HIGH - WATER_LOW)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    /** その地点を含む最も細かい段の、周りの 4 点から直線で求めた濃さ(0〜1)。格子の外は NaN。 */
    internal inline fun <T> withCover(eastKm: Double, northKm: Double, use: (Double, Double) -> T): T {
        val r = max(abs(eastKm), abs(northKm))
        val k = rings.indexOfFirst { r <= it.halfKm }
        if (k < 0) return use(Double.NaN, 0.0)
        val ring = rings[k]
        val n = ring.samples
        val gx = (eastKm + ring.halfKm) / ring.stepKm
        val gy = (ring.halfKm - northKm) / ring.stepKm
        val a = floor(gx).toInt().coerceIn(0, n - 2)
        val b = floor(gy).toInt().coerceIn(0, n - 2)
        val fx = (gx - a).coerceIn(0.0, 1.0)
        val fy = (gy - b).coerceIn(0.0, 1.0)
        val i = b * n + a
        // 森林と水域は同じ 4 点の重みを使う。画素ごとに結果の組を作らずに渡す。
        return use(valueAt(forest[k], i, n, fx, fy), waterRatio(valueAt(water[k], i, n, fx, fy)))
    }

    private fun valueAt(v: ByteArray, i: Int, n: Int, fx: Double, fy: Double): Double {
        fun at(index: Int) = (v[index].toInt() and 0xFF) / 255.0
        return (at(i) * (1 - fx) + at(i + 1) * fx) * (1 - fy) + (at(i + n) * (1 - fx) + at(i + n + 1) * fx) * fy
    }

    companion object {
        /** 岸の薄い水色が広がらないよう、水面色に切り替える濃さの幅を絞る。 */
        const val WATER_LOW = 0.27
        const val WATER_HIGH = 0.33

        /**
         * 段 [ring] の地表を読むズームの段。画素の間隔が段の点の間隔以下の段のうち最も粗い段(どの段も粗いときは最も細かい段)。
         * 段が無ければ null。
         */
        fun level(levels: List<SurfaceLevel>, ring: PanoramaRing, lat: Double): SurfaceLevel? {
            val coarseFirst = levels.sortedByDescending { SurfaceTiles.metersPerPixel(it, lat) }
            return coarseFirst.firstOrNull { SurfaceTiles.metersPerPixel(it, lat) <= ring.stepKm * 1000 } ?: coarseFirst.lastOrNull()
        }

        /**
         * [points]([TerrainPanorama.ringPoints] の緯度経度の並び)の森林と水域の濃さ(0〜255)を、[level] のタイルの周りの
         * 4 画素から直線で求める。データの無いタイルの画素は 0 とみなす。[tile] は 1 枚のタイルにつき 1 回だけ呼ぶ。
         *
         * @return 森林と水域の濃さの組。
         */
        fun sample(points: DoubleArray, level: SurfaceLevel, tile: (SurfaceTile) -> SurfaceRaster.TileLayers?): Pair<ByteArray, ByteArray> {
            val count = points.size / 2
            val forest = ByteArray(count)
            val water = ByteArray(count)
            val tilePixels = level.tilePixels
            val tileCount = 1L shl level.z
            val worldPixels = tileCount * tilePixels
            val loaded = HashMap<SurfaceTile, SurfaceRaster.TileLayers?>()
            val f = IntArray(4)
            val w = IntArray(4)
            // 隣り合う格子点では同じタイルを使うことが多い。欠損したタイルも覚える。
            var left = -1L
            var top = -1L
            var current: SurfaceRaster.TileLayers? = null
            fun read(k: Int, gx: Long, gy: Long) {
                f[k] = 0
                w[k] = 0
                if (gy < 0 || gy >= worldPixels) return
                // 経度 180° をまたぐときは反対側から読む。
                val x = if (gx in 0 until worldPixels) gx else Math.floorMod(gx, worldPixels)
                if (left < 0 || x - left !in 0 until tilePixels.toLong() || gy - top !in 0 until tilePixels.toLong()) {
                    val key = SurfaceTile(level.z, (x / tilePixels).toInt(), (gy / tilePixels).toInt())
                    current = if (loaded.containsKey(key)) loaded[key] else tile(key).also { loaded[key] = it }
                    left = key.x.toLong() * tilePixels
                    top = key.y.toLong() * tilePixels
                }
                val layers = current ?: return
                val index = ((gy - top) * tilePixels + x - left).toInt()
                layers.forest?.takeIf { it.size == tilePixels * tilePixels }?.let { f[k] = it[index].toInt() and 0xFF }
                layers.water?.takeIf { it.size == tilePixels * tilePixels }?.let { w[k] = it[index].toInt() and 0xFF }
            }
            for (i in 0 until count) {
                val gx = SurfaceTiles.worldU(points[i * 2 + 1]) * worldPixels - 0.5
                val gy = SurfaceTiles.worldV(points[i * 2]) * worldPixels - 0.5
                val x0 = floor(gx).toLong()
                val y0 = floor(gy).toLong()
                val fx = gx - x0
                val fy = gy - y0
                read(0, x0, y0)
                read(1, x0 + 1, y0)
                read(2, x0, y0 + 1)
                read(3, x0 + 1, y0 + 1)
                fun mix(v: IntArray) = ((v[0] * (1 - fx) + v[1] * fx) * (1 - fy) + (v[2] * (1 - fx) + v[3] * fx) * fy)
                forest[i] = Math.round(mix(f)).toInt().coerceIn(0, 255).toByte()
                water[i] = Math.round(mix(w)).toInt().coerceIn(0, 255).toByte()
            }
            return forest to water
        }
    }
}

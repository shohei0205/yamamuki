// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * 眺望の地面に貼る地図(地理院タイル)の画像。視点を中心にした北が上の正方形の画像([SurfaceRaster.renderImage])を、
 * 狭い範囲から順に重ねて持つ。近くほど細かく見えるので、狭い範囲ほど 1 画素を細かくする。
 * 画像の中の位置は視点からの距離と方位で決まり、[PanoramaGrid] の格子と同じなので、地形とずれない。
 *
 * @param shadeStrength 地図に掛ける地形の陰影の強さ(0 で陰影なし)。もとから陰影のある地図では弱くする([shadeStrength])。
 * @param ridgeShade 稜線の線の濃さ(色に掛ける倍率。1 で線なし)。地図を貼ると地図の色で山の形が分かるので、線を薄くする([ridgeShade])。
 */
class PanoramaTexture(val layers: List<Layer>, val shadeStrength: Double, val ridgeShade: Double = PanoramaPalette.VIEW.ridgeShade) {
    /** 中心から東西南北へ [halfKm] の正方形の画像。一辺 [size] 画素で、左上から行ごとに 0xAARRGGBB(透明度を掛けていない色)。 */
    class Layer(val halfKm: Double, val size: Int, val pixels: IntArray) {
        internal val perKm = size / (2 * halfKm)

        init {
            require(size >= 2 && pixels.size == size * size) { "画像の大きさ ${pixels.size} が一辺 $size と合わない" }
        }
    }

    init {
        require(layers.isNotEmpty() && layers.zipWithNext().all { (a, b) -> a.halfKm < b.halfKm }) { "画像は狭い範囲から順に並べる" }
    }

    /**
     * 視点から東へ [eastKm]・北へ [northKm] の地点の色(0xAARRGGBB)。その地点を含む最も狭い画像の、周りの 4 画素から求める。
     * 取れなかったタイルなどで透明なら、次に広い画像で求め直す。どの画像でも透明なら 0。
     */
    fun colorAt(eastKm: Double, northKm: Double): Int = colorAt(eastKm, northKm, 0)

    internal fun colorAt(eastKm: Double, northKm: Double, first: Int): Int {
        val r = max(abs(eastKm), abs(northKm))
        for (index in first until layers.size) {
            val layer = layers[index]
            if (r > layer.halfKm) continue
            val n = layer.size
            val perKm = layer.perKm
            val gx = (eastKm + layer.halfKm) * perKm - 0.5
            val gy = (layer.halfKm - northKm) * perKm - 0.5
            val a = floor(gx).toInt().coerceIn(0, n - 2)
            val b = floor(gy).toInt().coerceIn(0, n - 2)
            val fx = (gx - a).coerceIn(0.0, 1.0)
            val fy = (gy - b).coerceIn(0.0, 1.0)
            val i = b * n + a
            val p0 = layer.pixels[i]
            val p1 = layer.pixels[i + 1]
            val p2 = layer.pixels[i + n]
            val p3 = layer.pixels[i + n + 1]
            // 4 点とも不透明なら透明度による重み付けと除算を省ける。
            if ((p0 and p1 and p2 and p3) ushr 24 == 255) {
                if (p0 == p1 && p0 == p2 && p0 == p3) return p0
                val w0 = (1 - fx) * (1 - fy)
                val w1 = fx * (1 - fy)
                val w2 = (1 - fx) * fy
                val w3 = fx * fy
                fun channel(shift: Int) = ((p0 ushr shift and 255) * w0 + (p1 ushr shift and 255) * w1 +
                    (p2 ushr shift and 255) * w2 + (p3 ushr shift and 255) * w3 + 0.5).toInt()
                return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            }
            var alpha = 0.0
            var red = 0.0
            var green = 0.0
            var blue = 0.0
            for (k in 0 until 4) {
                val p = layer.pixels[(b + (k shr 1)) * n + a + (k and 1)]
                // 透明な画素の色が混ざらないよう、透明度を掛けて足す。
                val w = (if (k and 1 == 0) 1 - fx else fx) * (if (k shr 1 == 0) 1 - fy else fy) * (p ushr 24)
                alpha += w
                red += w * (p shr 16 and 0xFF)
                green += w * (p shr 8 and 0xFF)
                blue += w * (p and 0xFF)
            }
            val outAlpha = (alpha + 0.5).toInt()
            if (outAlpha == 0) continue
            fun c(sum: Double) = (sum / alpha + 0.5).toInt().coerceIn(0, 255)
            return (outAlpha shl 24) or (c(red) shl 16) or (c(green) shl 8) or c(blue)
        }
        return 0
    }

    companion object {
        /** 1 枚の画像の一辺の画素数。 */
        const val SIZE = 1024

        /** 画像の半径(km)。1 画素は 2 m・8 m・31 m・125 m ほど。いちばん外側は、眺望を描く最も遠い距離に合わせる。 */
        private val HALF_KMS = listOf(1.0, 4.0, 16.0, 64.0)

        /** 地図の 1 画素が、画像の 1 画素よりこの倍まで粗くてもよい。タイルの枚数を、細かい段の 1/4 に抑える。 */
        private const val COARSER = 1.25

        /** [reachKm] km 先まで描く眺望に要る画像の半径(狭い順)。 */
        fun halfKms(reachKm: Double): List<Double> = HALF_KMS.filter { it < reachKm } + reachKm

        /** [frame] の画像を作るのに読むズーム。画像の 1 画素と同じくらいの細かさの段のうち、最も粗い段。段が無ければ null。 */
        fun level(levels: List<SurfaceLevel>, frame: SurfaceFrame): SurfaceLevel? {
            val target = SurfaceRaster.metersPerPixel(frame, SIZE) * COARSER
            val coarseFirst = levels.sortedByDescending { SurfaceTiles.metersPerPixel(it, frame.centerLat) }
            return coarseFirst.firstOrNull { SurfaceTiles.metersPerPixel(it, frame.centerLat) <= target } ?: coarseFirst.lastOrNull()
        }

        /** 地図 [surface] に掛ける地形の陰影の強さ。陰影起伏図・色別標高図はもとから陰影があるので掛けず、写真には弱く掛ける。 */
        fun shadeStrength(surface: OnlineSurface): Double = when (surface) {
            OnlineSurface.GSI_PALE, OnlineSurface.GSI_STD -> 0.55
            OnlineSurface.GSI_PHOTO -> 0.25
            OnlineSurface.GSI_HILLSHADE, OnlineSurface.GSI_RELIEF -> 0.0
        }

        /** 地図 [surface] を貼ったときの稜線の線の濃さ。写真では、実際の風景に近づくよう特に薄くする。 */
        fun ridgeShade(surface: OnlineSurface): Double = if (surface == OnlineSurface.GSI_PHOTO) 0.8 else 0.7
    }
}

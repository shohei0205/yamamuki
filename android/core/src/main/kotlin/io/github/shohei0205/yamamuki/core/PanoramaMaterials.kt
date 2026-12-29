// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

/** 視点の補正後の格子から作る陰影と地表色。水面の境界と反射は画素ごとに求める。 */
internal class PanoramaMaterials private constructor(private val levels: Array<Level>) {
    private class Level(val ring: PanoramaRing, val innerKm: Double, val shade: FloatArray, val land: IntArray?,
                        val cover: PanoramaCover?) {
        val perKm = 1.0 / ring.stepKm
    }

    companion object {
        suspend fun build(grid: PanoramaGrid, cover: PanoramaCover?, prepareLand: Boolean = true): PanoramaMaterials = coroutineScope {
            require(cover == null || grid.rings == cover.rings)
            val light = TerrainPanorama.lightVector()
            val levels = grid.rings.mapIndexed { k, ring ->
                async {
                    val n = ring.samples
                    val h = grid.heights[k]
                    val shade = FloatArray(h.size) { Float.NaN }
                    val land = if (prepareLand) IntArray(h.size) else null
                    val scale = 2000 * ring.stepKm
                    val forest = cover?.forest?.get(k)
                    val water = cover?.water?.get(k)
                    val gaps = cover?.gaps?.get(k)
                    for (y in 1 until n - 1) {
                        ensureActive()
                        for (x in 1 until n - 1) {
                            val i = y * n + x
                            val dx = (h[i + 1].toDouble() - h[i - 1]) / scale
                            val dy = (h[i - n].toDouble() - h[i + n]) / scale
                            if (h[i].isNaN() || dx.isNaN() || dy.isNaN()) continue
                            val value = grid.lighting(dx, dy, light)
                            shade[i] = value.toFloat()
                            if (land == null) continue
                            val trees = if (forest == null) Double.NaN else (forest[i].toInt() and 255) / 255.0
                            val rgb = PanoramaPalette.VIEW.surface(TerrainPanorama.surfaceM(h[i].toDouble()), false, value, trees, 0.0, 0.0)
                            // 上位に水域と欠損の有無を記録し、欠損の周りだけ画素ごとに地色を混ぜる。
                            val wet = if (water == null || water[i].toInt() == 0) 0 else 1
                            val gap = if (gaps == null || gaps[i].toInt() == 0) 0 else 2
                            land[i] = (rgb and 0xffffff) or ((wet or gap) shl 24)
                        }
                    }
                    Level(ring, grid.rings.getOrNull(k - 1)?.halfKm ?: -1.0, shade, land, cover)
                }
            }.awaitAll()
            PanoramaMaterials(levels.toTypedArray())
        }
    }

    /** 段の境界や欠測点の周りは 0 を返し、従来の標高補間と陰影計算を使う。 */
    fun color(east: Double, north: Double, angle: Double, map: Int, texture: PanoramaTexture?, first: Int = 0): Int {
        val r = max(abs(east), abs(north))
        for (index in first until levels.size) {
            val level = levels[index]
            val ring = level.ring
            if (r > ring.halfKm) continue
            val s = ring.stepKm
            if (r + s >= ring.halfKm || (level.innerKm >= 0 && r - s <= level.innerKm)) return 0
            val n = ring.samples
            val x = (east + ring.halfKm) * level.perKm
            val y = (ring.halfKm - north) * level.perKm
            val i = y.toInt() * n + x.toInt()
            val fx = x - x.toInt()
            val fy = y - y.toInt()
            val w0 = (1 - fx) * (1 - fy)
            val w1 = fx * (1 - fy)
            val w2 = (1 - fx) * fy
            val w3 = fx * fy
            val h = level.shade
            val shade = h[i] * w0 + h[i + 1] * w1 + h[i + n] * w2 + h[i + n + 1] * w3
            if (shade.isNaN()) return 0
            val palette = PanoramaPalette.VIEW
            if (texture != null && map ushr 24 == 255) return palette.draped(0, map, false, shade, texture.shadeStrength)
            // 地図の抜けや半透明部分だけ、描画時に地表の色を求める。
            val land = level.land ?: return 0
            val a = land[i]
            val b = land[i + 1]
            val c = land[i + n]
            val d = land[i + n + 1]
            val flags = (a or b or c or d) ushr 24
            if (flags and 2 != 0) return 0
            fun channel(shift: Int) = ((a ushr shift and 255) * w0 + (b ushr shift and 255) * w1 +
                (c ushr shift and 255) * w2 + (d ushr shift and 255) * w3).roundToInt()
            var base = (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            if (flags != 0 && level.cover != null) {
                val water = level.cover.waterAt(east, north)
                if (water > 0) {
                    val reflected = palette.blend(palette.sea, palette.skyHorizon, TerrainPanorama.reflection(angle))
                    base = palette.blend(base, reflected, water)
                }
            }
            return if (texture == null) base else palette.draped(base, map, false, shade, texture.shadeStrength)
        }
        return 0
    }
}

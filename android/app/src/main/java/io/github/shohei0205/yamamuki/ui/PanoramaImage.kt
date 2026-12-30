// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.PanoramaCover
import io.github.shohei0205.yamamuki.core.PanoramaGrid
import io.github.shohei0205.yamamuki.core.PanoramaPalette
import io.github.shohei0205.yamamuki.core.PanoramaSequence
import io.github.shohei0205.yamamuki.core.PanoramaTexture
import io.github.shohei0205.yamamuki.core.PanoramaView
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 視点から見た 360° の眺望の画像。端末が一度に描ける幅を超えないよう、横に [PanoramaBuilder.CHUNK_WIDTH] 画素ずつに分けて持つ。
 * 山が見えるかを確かめるため、作るのに使った格子([grid])と目の高さ([eyeM])、視点の位置も残す。
 * [skylineDeg] は稜線の見上げる角度の目安([TerrainPanorama.skylineDeg])で、画面の地平線の高さを決めるのに使う。
 * [highestDeg] は最も高い稜線を見上げる角度で、拡大中に見上げられる範囲を決めるのに使う(地形が無ければ NaN)。
 * [footColor] は画像のいちばん下の行の平均の色([TerrainPanorama.footColor])で、画像より下の足もとを塗るのに使う。
 * [preview] は、本番の眺望ができるまで先に見せる粗い下書きか。[mapOnly] は、地面をすべて通信して取った地図([PanoramaMap])で
 * 描けたか(地表データの色が見えないので、出典も地図だけにする)。[map] は貼った地図の種類(貼っていなければ null)。[cover] と [texture] は地面の塗り分けと貼った地図で、
 * 拡大したときに細かく描き直す([PanoramaBuilder.renderDetail])のに使う。
 */
class PanoramaImage(
    val chunks: List<ImageBitmap>,
    val view: PanoramaView,
    val grid: PanoramaGrid,
    val eyeM: Double,
    val latitude: Double,
    val longitude: Double,
    val skylineDeg: Double,
    val highestDeg: Double,
    val footColor: Int,
    val cover: PanoramaCover?,
    val texture: PanoramaTexture?,
    val preview: Boolean = false,
    val mapOnly: Boolean = false,
    val map: OnlineSurface? = null,
    val strokes: PanoramaStrokes? = null,
)

/** 線の座標だけを事前に作る。表示時には見えている区間を地形画像の 2 行分の太さで描く。 */
class PanoramaStrokes(val lines: PanoramaSequence.Lines, texture: PanoramaTexture?) {
    private val starts = IntArray(lines.width + 1)
    private val points: FloatArray
    // 実画素のマスクを再利用する。全周や深いズームでも画面外をまとめて確保しない。
    private val masks = object : android.util.LruCache<Long, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount
    }
    private var scaleX = 0f
    private var scaleY = 0f
    private var cachedThickness = 0f
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
        alpha = ((1 - (texture?.ridgeShade ?: PanoramaPalette.VIEW.ridgeShade)) * 255).roundToInt()
    }

    init {
        val joined = lines.joinedRidges()
        for (x in 0 until lines.width) starts[x + 1] = starts[x] + joined[x].size * 4
        points = FloatArray(starts.last())
        for (x in 0 until lines.width) {
            var p = starts[x]
            for (item in joined[x]) {
                val row = item shr 6
                points[p++] = side(joined, x - 1, row)
                points[p++] = row / 64f
                points[p++] = side(joined, x + 1, row)
                points[p++] = (item and 63) * (255f / 45f)
            }
        }
    }

    // 隣の列で 1 行以内の線だけ、列の境で高さをそろえる。
    private fun side(joined: Array<IntArray>, x: Int, row: Int): Float {
        var closest = row
        var distance = 65
        if (x in 0 until lines.width) for (item in joined[x]) {
            val other = item shr 6
            val delta = kotlin.math.abs(other - row)
            if (delta < distance) {
                closest = other
                distance = delta
            }
        }
        return (row + closest) / 128f
    }

    private fun mask(left: Int, top: Int, sx: Float, sy: Float, thickness: Float): Bitmap {
        val key = (left.toLong() shl 32) or top.toLong()
        masks.get(key)?.let { return it }
        // 詳細画像を待つ間は、引き伸ばした地形の境目に線の中心を寄せる。
        val lift = (sy - thickness / 2).coerceIn(0f, thickness / 2)
        var alpha: ByteArray? = null
        for (x in 0 until SIDE) {
            val source = (left + x + 0.5f) / sx
            val col = source.toInt()
            if (col >= lines.width) break
            // 地形の色と同じく、列の中心を通るように左右を補間する。
            val f = (source - col) * 2
            val side = if (f < 1) 0 else 2
            val weight = kotlin.math.abs(f - 1)
            var i = starts[col]
            while (i < starts[col + 1]) {
                val center = points[i + 1]
                val y = (center + (points[i + side] - center) * weight) * sy - top - lift
                val strength = points[i + 3]
                i += 4
                val end = y + thickness
                if (end <= 0 || y >= SIDE) continue
                val data = alpha ?: ByteArray(SIDE * SIDE).also { alpha = it }
                // タイルの境をまたぐ線も、各行と重なる部分の長さで濃さを決める。
                for (r in max(0, y.toInt()) until min(SIDE, kotlin.math.ceil(end).toInt())) {
                    val coverage = ((min(end, r + 1f) - max(y, r.toFloat())) * strength).roundToInt()
                    val p = r * SIDE + x
                    if (coverage > (data[p].toInt() and 255)) data[p] = coverage.toByte()
                }
            }
        }
        val result = alpha?.let {
            Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ALPHA_8).apply {
                copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(it))
                prepareToDraw()
            }
        } ?: empty
        masks.put(key, result)
        return result
    }

    fun draw(canvas: android.graphics.Canvas, left: Float, top: Float, sx: Float, sy: Float, width: Float, thickness: Float) {
        tiles(left, top, sx, sy, width, canvas.height, thickness) { bitmap, x, y, _ ->
            canvas.drawBitmap(bitmap, x, y, paint)
        }
    }

    /** 画面内の稜線を、通常の描画と OpenGL ES で共用する。 */
    @Synchronized
    internal fun tiles(
        left: Float, top: Float, sx: Float, sy: Float, width: Float, height: Int, thickness: Float,
        draw: (Bitmap, Float, Float, Int) -> Unit,
    ) {
        if (sx <= 0 || sy <= 0 || left >= width || left + lines.width * sx <= 0) return
        if (scaleX != sx || scaleY != sy || cachedThickness != thickness) {
            masks.evictAll()
            scaleX = sx
            scaleY = sy
            cachedThickness = thickness
        }
        val right = min(width - left, lines.width * sx)
        val bottom = min(height - top, lines.height * sy)
        for (x in max(0, (-left / SIDE).toInt()) * SIDE until kotlin.math.ceil(right).toInt() step SIDE) {
            for (y in max(0, (-top / SIDE).toInt()) * SIDE until kotlin.math.ceil(bottom).toInt() step SIDE) {
                val bitmap = mask(x, y, sx, sy, thickness)
                if (bitmap !== empty) draw(bitmap, x + left, y + top, paint.alpha)
            }
        }
    }

    private companion object {
        const val SIDE = 256
        val empty by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8) }
    }
}

/** 横移動で残した部分。画像を切り出さず、元の画像のどこを描くかだけを変える。 */
class PanoramaChunk(val bitmap: ImageBitmap, val left: Int = 0, val width: Int = bitmap.width) {
    fun slice(start: Int, end: Int): PanoramaChunk =
        if (start == 0 && end == width) this else PanoramaChunk(bitmap, left + start, end - start)
}

/** 拡大したときに、画面に見えている範囲([view])だけを細かく描き直した画像。360° の画像([PanoramaImage])に重ね、同じ幅ずつに分けて持つ。 */
class PanoramaDetailImage(val chunks: List<PanoramaChunk>, val view: PanoramaView, val strokes: PanoramaStrokes? = null)

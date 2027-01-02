// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import io.github.shohei0205.yamamuki.core.DroneCamera
import io.github.shohei0205.yamamuki.core.DroneLabels
import io.github.shohei0205.yamamuki.core.DronePeaks
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.PanoramaLabels
import io.github.shohei0205.yamamuki.core.displayTags
import kotlin.math.ceil
import kotlin.math.max

/**
 * 飛行ベンチマークに重ねる山名の札。地形と同じコマの中で描き、速く回しても札が遅れないようにする。見た目は眺望に合わせる。
 * [density] は 1 dp の画素数、[textPx]・[taggedPx] はタグの無い山・ある山の文字の大きさ(画素)。描画のスレッドだけで使う。
 * iOS の BenchmarkLabels と同じ。
 */
class BenchmarkLabels(
    private val peaks: DronePeaks,
    private val dark: Boolean,
    private val density: Float,
    textPx: Float,
    taggedPx: Float,
    private val maxCount: Int,
) {
    /** 札を重ねない所(dp)。 */
    @Volatile
    var avoid: List<PanoramaLabels.Area> = emptyList()

    /** 描く絵。位置は画素。色は、絵に掛ける、透明度を掛けた赤・緑・青・透明度。 */
    class Sprite(val texture: Int, val left: Float, val top: Float, val right: Float, val bottom: Float, val color: FloatArray)

    private class Label(val name: String, val tagged: Boolean, val textWidth: Float, val textHeight: Float, val markSpace: Float) {
        var texture = 0
    }

    private val tracker = DroneLabels(DroneLabels.Timing.LIVE)
    private val labels = HashMap<Int, Label>()
    private val plain = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = textPx
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
    }
    private val bold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = taggedPx
        typeface = Typeface.DEFAULT_BOLD
    }
    private val rowHeight = bold.fontMetrics.let { it.descent - it.ascent }
    private var dot = 0
    private var white = 0

    /** GPU の側が作り直されたら、絵も作り直す。 */
    fun reset() {
        dot = 0
        white = 0
        labels.values.forEach { it.texture = 0 }
    }

    private fun label(mountain: Mountain): Label {
        val tagged = mountain.displayTags.isNotEmpty()
        val paint = if (tagged) bold else plain
        val height = paint.fontMetrics.let { it.descent - it.ascent }
        return Label(mountain.name, tagged, paint.measureText(mountain.name), height, if (tagged) height * (TAG_MARK_WIDTH + TAG_MARK_GAP) else 0f)
    }

    private fun Label.width() = ceil(textWidth + markSpace + PAD_X * 2 * density)
    private fun Label.height() = ceil(max(textHeight, rowHeight) + PAD_Y * 2 * density)

    /** 時刻 [time](秒)に描く札の絵を、描く順に並べる。[width]・[height] は画面の大きさ(画素)。 */
    fun sprites(camera: DroneCamera, width: Int, height: Int, time: Double): List<Sprite> {
        val w = width / density.toDouble()
        val h = height / density.toDouble()
        val spots = peaks.spots(camera, w, h, time, tracker)
        val found = spots.map { s -> labels.getOrPut(s.peak) { label(peaks.peaks[s.peak].mountain) } }
        val candidates = spots.mapIndexed { i, s ->
            DroneLabels.Candidate(
                peaks.peaks[s.peak].mountain.id, s.x, s.y, found[i].width() / density.toDouble(), found[i].height() / density.toDouble(), s.priority, s.visible,
            )
        }
        val shown = tracker.update(time, candidates, w, h, maxCount, avoid)
        if (dot == 0) dot = upload(dotBitmap())
        if (white == 0) white = upload(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) })
        val out = ArrayList<Sprite>(shown.size * 3)
        // 線と山頂の点は、山名より先にまとめて描く。
        for (s in shown) {
            val c = candidates[s.index]
            val x = (c.x * density).toFloat()
            val y = (c.y * density).toFloat()
            val line = tint(ink, 0.8f * s.alpha.toFloat())
            out += Sprite(white, x - density / 2, (s.bottom * density).toFloat(), x + density / 2, y, line)
            out += Sprite(dot, x - DOT * density, y - DOT * density, x + DOT * density, y + DOT * density, line)
        }
        for (s in shown) {
            val c = candidates[s.index]
            val label = found[s.index]
            if (label.texture == 0) label.texture = upload(bitmap(label))
            val left = ((c.x - c.width / 2) * density).toFloat()
            val bottom = (s.bottom * density).toFloat()
            out += Sprite(label.texture, left, bottom - label.height(), left + label.width(), bottom, tint(Color.WHITE, s.alpha.toFloat()))
        }
        return out
    }

    private val ink = if (dark) 0xFFF2F5FA.toInt() else 0xFF2E3A40.toInt()
    private val halo = if (dark) 0xFF0B1533.toInt() else Color.WHITE

    private fun tint(color: Int, alpha: Float) =
        floatArrayOf(Color.red(color) / 255f * alpha, Color.green(color) / 255f * alpha, Color.blue(color) / 255f * alpha, alpha)

    private fun dotBitmap(): Bitmap {
        val size = ceil(DOT * 2 * density).toInt()
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawCircle(size / 2f, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        }
    }

    /** 山名を縁取り、タグのある山は左に三角の印を付ける。眺望の drawLabel と同じ見た目にする。 */
    private fun bitmap(label: Label): Bitmap {
        val out = Bitmap.createBitmap(label.width().toInt(), label.height().toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val middle = out.height / 2f
        val left = PAD_X * density
        fun outline(paint: Paint) = Paint(paint).apply {
            style = Paint.Style.STROKE
            strokeWidth = HALO * 2 * density
            strokeJoin = Paint.Join.ROUND
            color = halo
        }
        if (label.tagged) {
            val w = label.textHeight * TAG_MARK_WIDTH
            val half = w * 0.43f
            val mark = Path().apply {
                moveTo(left, middle + half)
                lineTo(left + w / 2, middle - half)
                lineTo(left + w, middle + half)
                close()
            }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TAG_MARK }
            canvas.drawPath(mark, outline(fill))
            canvas.drawPath(mark, fill)
        }
        val paint = Paint(if (label.tagged) bold else plain).apply { color = ink }
        val baseline = middle - label.textHeight / 2 - paint.fontMetrics.ascent
        canvas.drawText(label.name, left + label.markSpace, baseline, outline(paint))
        canvas.drawText(label.name, left + label.markSpace, baseline, paint)
        return out
    }

    private fun upload(bitmap: Bitmap): Int {
        val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        for ((name, value) in listOf(
            GLES30.GL_TEXTURE_MIN_FILTER to GLES30.GL_LINEAR, GLES30.GL_TEXTURE_MAG_FILTER to GLES30.GL_LINEAR,
            GLES30.GL_TEXTURE_WRAP_S to GLES30.GL_CLAMP_TO_EDGE, GLES30.GL_TEXTURE_WRAP_T to GLES30.GL_CLAMP_TO_EDGE,
        )) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, name, value)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
        return id
    }

    private companion object {
        /** 大きさは眺望の札(PanoramaLayer)と同じ。単位は dp。 */
        const val PAD_X = 3f
        const val PAD_Y = 1f
        const val HALO = 1.6f
        const val DOT = 2.5f
        const val TAG_MARK_WIDTH = 0.65f
        const val TAG_MARK_GAP = 0.12f
        const val TAG_MARK = 0xFFE08A00.toInt()
    }
}

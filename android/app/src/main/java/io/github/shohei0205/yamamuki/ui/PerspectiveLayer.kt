// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import io.github.shohei0205.yamamuki.core.PanoramaPerspective
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import kotlin.math.ceil
import kotlin.math.roundToInt

/** 地形、拡大画像、稜線を重ねてからまとめて投影する。 */
internal class PerspectiveLayer(private val useShader: Boolean = false) {
    private var shader: ShaderLayer? = null
    private var shaderFailed = false
    private val scope = CanvasDrawScope()
    private var buffer: Bitmap? = null
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private var vertices = FloatArray(0)

    fun draw(
        target: DrawScope,
        camera: PanoramaPerspective,
        outputHeight: Float = target.size.height,
        terrain: DrawScope.(PanoramaScreen) -> Unit,
    ) {
        val source = camera.source
        if (!camera.enabled) {
            target.terrain(source)
            return
        }
        val width = source.widthPx.roundToInt()
        val height = ceil(camera.sourceHeight).toInt()
        if (width <= 0 || height <= 0) return
        val output = target.drawContext.canvas.nativeCanvas
        if (useShader && !shaderFailed && Build.VERSION.SDK_INT >= 33 && output.isHardwareAccelerated) {
            try {
                val layer = shader ?: ShaderLayer().also { shader = it }
                layer.draw(target, camera, width, height, ceil(outputHeight).toInt(), terrain)
                return
            } catch (e: RuntimeException) {
                android.util.Log.w("PanoramaShader", "眺望を通常の描画に切り替えます", e)
                shaderFailed = true
            }
        }
        // GPU 描画をオフにした場合や GPU が使えない場合は格子で変形する。
        val bitmap = buffer?.takeIf { it.width == width && it.height >= height }
            ?: Bitmap.createBitmap(width, (height + 127) / 128 * 128, Bitmap.Config.ARGB_8888).also { buffer = it }
        bitmap.eraseColor(0)
        val canvas = Canvas(android.graphics.Canvas(bitmap))
        scope.draw(target, target.layoutDirection, canvas, Size(width.toFloat(), bitmap.height.toFloat())) {
            terrain(source)
        }
        // 格子の頂点番号が 16 ビットに収まるようにする。
        val columns = ((width + 11) / 12).coerceIn(2, 254)
        val rows = ((bitmap.height + 11) / 12).coerceIn(2, 254)
        val count = (columns + 1) * (rows + 1) * 2
        if (vertices.size < count) vertices = FloatArray(count)
        val horizon = camera.y(0.0, 0.0)
        for (col in 0..columns) {
            val delta = source.fovDeg * (col.toDouble() / columns - 0.5)
            val x = camera.x(delta).toFloat()
            val factor = 1 / kotlin.math.cos(Math.toRadians(delta))
            vertices[col * 2] = x
            vertices[col * 2 + 1] = factor.toFloat()
        }
        // 下から順に書き、先頭行に仮置きした列ごとの倍率を最後まで使う。
        for (row in rows downTo 0) {
            val y = bitmap.height.toDouble() * row / rows
            val angle = (source.horizonY - y) / (source.pxPerDeg * source.verticalScale)
            val dy = camera.y(0.0, angle.coerceAtLeast(-89.9)) - horizon
            for (col in 0..columns) {
                val index = (row * (columns + 1) + col) * 2
                vertices[index] = vertices[col * 2]
                vertices[index + 1] = (horizon + dy * vertices[col * 2 + 1]).toFloat()
            }
        }
        output.drawBitmapMesh(bitmap, columns, rows, vertices, 0, null, 0, paint)
    }
}

/** 地形だけに透視投影をかけ、山名と同じ描画先に重ねる。 */
@RequiresApi(33)
private class ShaderLayer {
    private val scope = CanvasDrawScope()
    private val node = RenderNode("Panorama")
    private val shader = RuntimeShader("""
        uniform shader terrain;
        uniform float2 origin;
        uniform float horizon;
        uniform float focal;
        uniform float pixels;
        uniform float vertical;
        half4 main(float2 p) {
            float2 d = p - origin;
            float az = atan(d.x / focal);
            float el = atan(d.y / (length(float2(focal, d.x)) * vertical));
            return terrain.eval(float2(origin.x, horizon) + float2(az, el * vertical) * pixels);
        }
    """)

    fun draw(
        target: DrawScope, camera: PanoramaPerspective, width: Int, height: Int, outputHeight: Int,
        terrain: DrawScope.(PanoramaScreen) -> Unit,
    ) {
        val source = camera.source
        shader.setFloatUniform("origin", width / 2f, camera.y(0.0, 0.0).toFloat())
        shader.setFloatUniform("horizon", source.horizonY.toFloat())
        shader.setFloatUniform("focal", camera.focal.toFloat())
        shader.setFloatUniform("pixels", Math.toDegrees(source.pxPerDeg).toFloat())
        shader.setFloatUniform("vertical", source.verticalScale.toFloat())
        node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "terrain"))
        // 投影前の画像が画面より高い場合も、読み出す範囲が欠けないようにする。
        node.setPosition(0, 0, width, maxOf(height, outputHeight))
        val canvas = Canvas(node.beginRecording())
        try {
            scope.draw(target, target.layoutDirection, canvas, Size(width.toFloat(), height.toFloat())) {
                terrain(source)
            }
        } finally {
            node.endRecording()
        }
        val output = target.drawContext.canvas.nativeCanvas
        val saved = output.save()
        try {
            output.clipRect(0, 0, width, outputHeight)
            output.drawRenderNode(node)
        } finally {
            output.restoreToCount(saved)
        }
    }
}

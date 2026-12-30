// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.opengl.GLES20.*
import android.os.Bundle
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.shohei0205.yamamuki.settings.Settings
import io.github.shohei0205.yamamuki.Features
import io.github.shohei0205.yamamuki.core.*
import java.nio.ByteBuffer

/** 実機の GPU で北をまたぐ画像と拡大画像を描き、山頂の色と空の透明度を確かめる。 */
class PanoramaGlCheck : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = runCatching {
            check(Features.PANORAMA_RENDER_SWITCHES)
            if (android.os.Build.VERSION.SDK_INT >= 33) checkShader()
            val surface = SurfaceTexture(false)
            try {
                surface.setDefaultBufferSize(900, 600)
                PanoramaEgl().use { egl ->
                    egl.open(surface)
                    checkScene(PanoramaGlRenderer())
                    egl.swap()
                    glGetString(GL_RENDERER)
                }
            } finally {
                surface.release()
            }
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("result", result.getOrElse { it.stackTraceToString() })
        })
    }

    @androidx.annotation.RequiresApi(33)
    private fun checkShader() {
        val root = android.graphics.RenderNode("test")
        root.setPosition(0, 0, 900, 600)
        val layer = PerspectiveLayer(useShader = true)
        val renderer = android.graphics.HardwareRenderer()
        android.media.ImageReader.newInstance(900, 600, android.graphics.PixelFormat.RGBA_8888, 3).use { reader ->
            try {
                renderer.setSurface(reader.surface)
                renderer.setContentRoot(root)
                for (heading in listOf(350.0, 10.0)) {
                    val screen = PanoramaScreen(900.0, heading, 10.0, 300.0)
                    val camera = PanoramaPerspective(screen, 600.0)
                    val canvas = Canvas(root.beginRecording())
                    try {
                        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(900f, 600f)) {
                            drawRect(androidx.compose.ui.graphics.Color.Black)
                            layer.draw(this, camera) { source ->
                                check(drawContext.canvas.nativeCanvas.isHardwareAccelerated)
                                drawRect(androidx.compose.ui.graphics.Color.Red,
                                    Offset(source.x(20.0).toFloat() - 6, source.y(20.0).toFloat() - 6), Size(12f, 12f))
                            }
                        }
                    } finally {
                        root.endRecording()
                    }
                    renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                    checkNotNull(reader.acquireNextImage()).use { image ->
                        val plane = image.planes[0]
                        fun red(x: Int, y: Int) = plane.buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 255
                        val delta = Heading.delta(heading, 20.0)
                        check(red(camera.x(delta).toInt(), camera.y(delta, 20.0).toInt()) > 240)
                        check(red(screen.x(20.0).toInt(), screen.y(20.0).toInt()) < 10)
                    }
                }
            } finally {
                renderer.destroy()
            }
        }
    }

    private fun checkScene(renderer: PanoramaGlRenderer) {
        val view = PanoramaView(0.5, 30.0, -30.0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint().apply { color = Color.RED }
        android.graphics.Canvas(bitmap).drawRect(36f, 16f, 44f, 24f, paint)
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 3)), listOf(FloatArray(9)))
        val image = PanoramaImage(listOf(bitmap.asImageBitmap()), view, grid, 0.0, 0.0, 0.0, 0.0, 0.0,
            Color.GREEN, null, null)
        val frame = GlFrame(image, null, PanoramaScreen(900.0, 350.0, 10.0, 300.0),
            600, PanoramaTone.of(TimeOfDay.DAY), 2f, 48f)
        val camera = PanoramaPerspective(frame.screen, 600.0)
        val x = camera.x(30.0).toInt()
        val y = camera.y(30.0, 20.0).toInt()
        fun pixel(x: Int, y: Int): Int {
            val data = ByteBuffer.allocateDirect(4)
            glReadPixels(x, 599 - y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, data)
            fun c(i: Int) = data[i].toInt() and 255
            return Color.argb(c(3), c(0), c(1), c(2))
        }
        renderer.draw(frame)
        check(pixel(x, y) == Color.RED)
        check(pixel(450, 50) == Color.TRANSPARENT)
        // 北をまたいで半画素ずつ動かし、山頂、引き出し線、半透明の札を同じフレームで読む。
        val marker = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val label = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        for (step in -10..10) {
            val heading = (360.0 + step * 0.05) % 360.0
            val screen = frame.screen.copy(headingDeg = heading)
            val moving = PanoramaPerspective(screen, 600.0)
            val delta = Heading.delta(heading, 20.0)
            val sx = moving.x(delta).toInt()
            val sy = moving.y(delta, 20.0).toInt()
            val center = Offset(sx.toFloat(), sy.toFloat())
            renderer.draw(frame.copy(screen = screen,
                pointers = listOf(GlSprite(marker, Rect(center.x - 1, center.y - 6, center.x + 1, center.y + 7), 1f)),
                labels = listOf(GlSprite(label, Rect(center, 4f), 0.5f))))
            check(pixel(sx + 5, sy) == Color.RED)
            check(pixel(sx, sy + 5) == Color.GREEN)
            val mixed = pixel(sx, sy)
            check(Color.red(mixed) in 126..129 && Color.blue(mixed) in 126..129 && Color.green(mixed) == 0)
        }
        // GPU 描画の選択を残したまま正距円筒に切り替えると、元の座標に直接描く。
        val flatSettings = Settings(panoramaPerspective = false, panoramaGpu = true)
        check(!flatSettings.usePanoramaGpu)
        val output = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(android.graphics.Canvas(output))
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(900f, 600f)) {
            PerspectiveLayer().draw(this, PanoramaPerspective(frame.screen, 600.0, flatSettings.panoramaPerspective)) { source ->
                drawRect(androidx.compose.ui.graphics.Color.Red, Offset(source.x(20.0).toFloat(), source.y(20.0).toFloat()), Size(1f, 1f))
            }
        }
        check(output.getPixel(750, 100) == Color.RED)
        check(output.getPixel(x, y) == Color.TRANSPARENT)
        check(flatSettings.copy(panoramaPerspective = true).usePanoramaGpu)
        renderer.draw(frame)
        check(pixel(x, y) == Color.RED)
        check(pixel(750, 100) == Color.TRANSPARENT)
        renderer.draw(frame.copy(screen = frame.screen.copy(headingDeg = 20.0)))
        check(pixel(450, camera.y(0.0, 20.0).toInt()) == Color.RED)
        val detail = PanoramaView(0.25, 25.0, 15.0, 15.0, 10.0)
        val blue = Bitmap.createBitmap(detail.width, detail.height, Bitmap.Config.ARGB_8888)
        blue.eraseColor(Color.BLUE)
        renderer.draw(frame.copy(detail = PanoramaDetailImage(listOf(PanoramaChunk(blue.asImageBitmap())), detail)))
        check(pixel(x, y) == Color.BLUE)

        // 白い地形に稜線だけを重ね、マスクの透明度が GPU に渡ることを確かめる。
        val flat = PanoramaGrid(listOf(PanoramaRing(4.0, 81)), listOf(FloatArray(81 * 81) { 600f }))
        val lines = PanoramaSequence.Lines(view.width, view.height)
        val colors = PanoramaSequence(flat, 610.0).colors(view)
        lines.terrain(colors, IntArray(view.width * view.height), 0, view.width)
        check(lines.rows(0).isNotEmpty())
        val white = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        white.eraseColor(Color.WHITE)
        val withLines = PanoramaImage(listOf(white.asImageBitmap()), view, flat, 610.0, 0.0, 0.0, 0.0, 0.0,
            Color.WHITE, null, null, strokes = PanoramaStrokes(lines, null))
        renderer.draw(frame.copy(image = withLines, ridgeWidth = 5f))
        val column = ByteBuffer.allocateDirect(4 * 100)
        glReadPixels(450, 250, 1, 100, GL_RGBA, GL_UNSIGNED_BYTE, column)
        val levels = (0 until 100).map { column.get(it * 4).toInt() and 255 }
        check(levels.min() in 100..250 && levels.max() == 255) { "稜線の濃さが不正です $levels" }
    }
}

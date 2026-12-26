// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES31 as GL
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.shohei0205.yamamuki.core.Heading
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.hypot
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import java.nio.ByteBuffer
import java.nio.ByteOrder

// 縮尺を保った移動では、次の画面合成が長く待たされないよう補間を小分けにする。
// 拡縮時は描画の遅れで元の画像が引き伸ばされるため、一度に仕上げる。
internal fun splitMapDraw(ratio: Double, contour: Boolean) = contour || abs(ratio - 1.0) < 0.001

/** 画面の四辺に余白を足し、その内側の移動は山名と同じ Canvas の座標変換だけで追う。 */
internal data class MapPatch(
    val view: SurfaceRaster.GpuView, val heading: Double, val width: Int, val height: Int, val bottom: Float,
) {
    val margin = minOf(width, height) / 4
    val scale = hypot(view.cosine, view.sine)
    val originX = width / 2f + margin
    val originY = height - bottom + margin

    // 元画像上での移動と、拡縮・回転で画面の隅が動く距離の上限を足す。
    fun covers(next: MapPatch): Boolean {
        if (width != next.width || height != next.height || bottom != next.bottom) return false
        val shift = hypot(view.u - next.view.u, view.v - next.view.v)
        val change = hypot(view.cosine - next.view.cosine, view.sine - next.view.sine)
        return (shift + change * hypot(width / 2f, height.toFloat())) / scale < margin * 0.65f
    }

    // 元タイルの範囲ではなく、描画済みのバッファの 1 画素が表す距離で完成画像と比べる。
    fun coarserThanDetail(radiusKm: Double, detailRadiusKm: Double): Boolean =
        radiusKm * scale > detailRadiusKm * 1.5

    // 前回の描画中に縮小した割合だけ外側まで描く。Canvas 側の配置で現在の倍率に戻す。
    fun anticipateZoomOut(ratio: Double): MapPatch {
        if (ratio <= 1.04) return this
        val factor = ratio.coerceAtMost(1.8).toFloat()
        return copy(view = view.copy(cosine = view.cosine * factor, sine = view.sine * factor))
    }

    fun placement(next: MapPatch): Placement {
        val u = (view.u - next.view.u) / next.scale
        val v = (view.v - next.view.v) / next.scale
        return Placement(
            (next.view.cosine * u + next.view.sine * v) / next.scale,
            (next.view.cosine * v - next.view.sine * u) / next.scale,
            scale / next.scale, Heading.delta(next.heading, heading).toFloat(),
        )
    }

    // 等倍の平行移動なら前回と画素の中心をそろえる。端数は Canvas の移動で反映する。
    fun reuse(next: MapPatch): Shift? {
        if (width != next.width || height != next.height || bottom != next.bottom ||
            abs(scale - next.scale) > scale * 1e-6f || abs(Heading.delta(heading, next.heading)) > 0.1) return null
        // 真北の補正で角度がわずかに変わっても、元の画像の軸でコピーし、角度差は Canvas で反映する。
        val delta = placement(copy(view = view.copy(u = next.view.u, v = next.view.v)))
        val dx = delta.x.roundToInt()
        val dy = delta.y.roundToInt()
        if (abs(dx) >= width || abs(dy) >= height) return null
        val aligned = view.copy(
            u = view.u - view.cosine * dx + view.sine * dy,
            v = view.v - view.sine * dx - view.cosine * dy,
        )
        return Shift(copy(view = aligned), dx, dy)
    }

    data class Shift(val patch: MapPatch, val dx: Int, val dy: Int) {
        // OpenGL の原点は左下なので、画面の下向きの移動は符号が反転する。
        val w = patch.width + 2 * patch.margin
        val h = patch.height + 2 * patch.margin
        val left = maxOf(dx, 0)
        val bottom = maxOf(-dy, 0)
        val right = w + minOf(dx, 0)
        val top = h + minOf(-dy, 0)

        fun exposed(draw: (Int, Int, Int, Int) -> Unit) {
            if (dx != 0) draw(if (dx > 0) 0 else right, 0, abs(dx), h)
            if (dy != 0) draw(left, if (dy < 0) 0 else top, right - left, abs(dy))
        }
    }

    data class Placement(val x: Float, val y: Float, val zoom: Float, val degrees: Float)
}

internal class MapSnapshot(val patch: MapPatch, val layer: SurfaceImage, val bitmap: ImageBitmap)

/** EGL で描いたバッファをそのまま Canvas に渡す。表示中のバッファには書き込まない。 */
@RequiresApi(29)
internal class SurfaceMapRenderer(private val context: Context) {
    private val thread = HandlerThread("SurfacePixels").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val renderer = MapRenderer()
    private var closed = false
    @Volatile private var failed = false
    private var last: MapSnapshot? = null
    private var lastPixelSpan = 0.0
    private var lastRequestMs = 0L
    private var requestedLayer: SurfaceImage? = null
    private var requestedPatch: MapPatch? = null

    fun request(layer: SurfaceImage, patch: MapPatch, publish: (MapSnapshot?) -> Unit) {
        if (closed || failed || (requestedLayer === layer && requestedPatch == patch)) return
        // 縮小の開始直後は前の描画との差が小さいので、直近の操作速度から約 100 ms 先を見積もる。
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = now - lastRequestMs
        val span = patch.scale * layer.frame.radiusKm
        val previous = (requestedLayer?.frame?.radiusKm ?: 0.0) * (requestedPatch?.scale ?: 0f)
        val lead = if (previous > 0 && span > previous * 1.005 && elapsed in 1..100)
            Math.pow(span / previous, 100.0 / elapsed) else 1.0
        lastRequestMs = now
        requestedLayer = layer
        requestedPatch = patch
        handler.removeCallbacksAndMessages(null)
        handler.post {
            if (failed) return@post
            // 半径を掛けてタイルの段の違いを除き、画面上の縮小率だけを見る。
            val ratio = if (lastPixelSpan > 0) span / lastPixelSpan else 1.0
            val next = patch.anticipateZoomOut(maxOf(lead, ratio))
            if (last?.let { it.layer === layer && it.patch.covers(next) } == true) return@post
            lastPixelSpan = span
            val made = try {
                val shift = last?.takeIf { it.layer === layer }?.patch?.reuse(next)
                val target = shift?.patch ?: next
                val input = requireNotNull(layer.gpu)
                val bitmap = renderer.draw(input, target, shift, splitMapDraw(ratio, input.usesContour))
                MapSnapshot(target, layer, bitmap)
            } catch (e: Exception) {
                failed = true
                Log.w("SurfaceGpu", "地図の描画に失敗したので CPU で描きます", e)
                null
            }
            last = made
            main.post { if (!closed) publish(made) }
        }
    }

    fun close() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        handler.post {
            renderer.close()
            thread.quitSafely()
        }
    }

    private inner class MapRenderer {
        private var display = EGL14.EGL_NO_DISPLAY
        private var eglContext = EGL14.EGL_NO_CONTEXT
        private lateinit var config: EGLConfig
        private var program = 0
        private var atlas = 0
        private var grid = 0
        private var uploaded: SurfaceRaster.GpuInput? = null

        private fun prepare() {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1))
            val configs = arrayOfNulls<EGLConfig>(1)
            val attrs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
            )
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0)
            eglContext = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            config = requireNotNull(configs[0])
        }

        private fun compile(contour: Boolean) {
            val status = IntArray(1)
            program = GL.glCreateProgram()
            fun attach(type: Int, source: String) {
                val shader = GL.glCreateShader(type)
                GL.glShaderSource(shader, "#version 310 es\n" + source)
                GL.glCompileShader(shader)
                GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, status, 0)
                try {
                    check(status[0] != 0) { GL.glGetShaderInfoLog(shader) }
                    GL.glAttachShader(program, shader)
                } finally {
                    GL.glDeleteShader(shader)
                }
            }
            attach(GL.GL_VERTEX_SHADER,
                "void main(){gl_Position=vec4(gl_VertexID==1?3.:-1.,gl_VertexID==2?3.:-1.,0.,1.);}")
            val prefix = if (contour) "" else "#define OMIT_CONTOUR\n"
            attach(GL.GL_FRAGMENT_SHADER, prefix + context.assets.open("Surface2D.txt").bufferedReader().use { it.readText() })
            GL.glLinkProgram(program)
            GL.glGetProgramiv(program, GL.GL_LINK_STATUS, status, 0)
            check(status[0] != 0) { GL.glGetProgramInfoLog(program) }
            GL.glUseProgram(program)
            GL.glGenBuffers(1, status, 0)
            grid = status[0]
            GL.glGenTextures(1, status, 0)
            atlas = status[0]
            GL.glBindTexture(GL.GL_TEXTURE_2D, atlas)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR_MIPMAP_LINEAR)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        }

        private fun upload(data: SurfaceRaster.GpuInput) {
            val meta = data.meta
            val side = meta[1]
            val cols = meta[2]
            val rows = meta[3]
            val buffer = ByteBuffer.allocateDirect(maxOf(side * side, meta.size) * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
            buffer.put(meta).rewind()
            GL.glBindBuffer(GL.GL_SHADER_STORAGE_BUFFER, grid)
            GL.glBufferData(GL.GL_SHADER_STORAGE_BUFFER, meta.size * 4, buffer, GL.GL_STATIC_DRAW)
            GL.glBindBufferBase(GL.GL_SHADER_STORAGE_BUFFER, 0, grid)
            GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA8, cols * side, rows * side, 0, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, null)
            for (i in 0 until cols * rows) {
                buffer.clear()
                buffer.put(data.pixels, i * side * side, side * side).rewind()
                GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, i % cols * side, i / cols * side, side, side,
                    GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, buffer)
            }
            GL.glGenerateMipmap(GL.GL_TEXTURE_2D)
            uploaded = data
        }

        private var previous = 0
        private var framebuffer = 0
        private var cacheWidth = 0
        private var cacheHeight = 0

        // 前の地図と重なる部分は再補間せず、そのまま新しい表示用バッファへ転送する。
        private fun copyOverlap(shift: MapPatch.Shift) = with(shift) {
            GL.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, framebuffer)
            GL.glBlitFramebuffer(left - dx, bottom + dy, right - dx, top + dy,
                left, bottom, right, top, GL.GL_COLOR_BUFFER_BIT, GL.GL_NEAREST)
            GL.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, 0)
        }

        private fun saveMap(w: Int, h: Int) {
            val id = IntArray(1)
            if (previous == 0) {
                GL.glGenTextures(1, id, 0)
                previous = id[0]
                GL.glGenFramebuffers(1, id, 0)
                framebuffer = id[0]
            }
            GL.glBindTexture(GL.GL_TEXTURE_2D, previous)
            if (cacheWidth != w || cacheHeight != h) {
                GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA8, w, h, 0, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, null)
                GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_NEAREST)
                GL.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, framebuffer)
                GL.glFramebufferTexture2D(GL.GL_READ_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, previous, 0)
                check(GL.glCheckFramebufferStatus(GL.GL_READ_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE)
                GL.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, 0)
                cacheWidth = w
                cacheHeight = h
            }
            GL.glCopyTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h)
            GL.glBindTexture(GL.GL_TEXTURE_2D, atlas)
        }

        private fun shade(x: Int, y: Int, width: Int, height: Int, split: Boolean) {
            if (!split) {
                GL.glScissor(x, y, width, height)
                GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
                return
            }
            val rows = (196608 / width).coerceAtLeast(1)
            for (offset in 0 until height step rows) {
                GL.glScissor(x, y + offset, width, minOf(rows, height - offset))
                GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
                GL.glFinish()
            }
        }

        fun draw(input: SurfaceRaster.GpuInput, patch: MapPatch, shift: MapPatch.Shift?, split: Boolean): ImageBitmap {
            if (display == EGL14.EGL_NO_DISPLAY) prepare()
            val w = patch.width + 2 * patch.margin
            val h = patch.height + 2 * patch.margin
            val usage = HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT
            // 画像を返したらキューごと閉じる。Bitmap が持つ参照だけが残り、次の描画で上書きされない。
            ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 1, usage).use { reader ->
                val window = EGL14.eglCreateWindowSurface(display, config, reader.surface, intArrayOf(EGL14.EGL_NONE), 0)
                check(window != EGL14.EGL_NO_SURFACE)
                try {
                    check(EGL14.eglMakeCurrent(display, window, window, eglContext))
                    if (program == 0) {
                        // 6 × 6 の輪郭優先補間はオンライン地図専用。地表や写真では組み込まない。
                        val contour = input.usesContour
                        try {
                            compile(contour)
                        } catch (e: IllegalStateException) {
                            if (!contour) throw e
                            // 一部の Adreno ではレジスターが足りずリンクに失敗する。
                            Log.w("SurfaceGpu", "操作中の地図をバイリニア補間で描きます", e)
                            GL.glDeleteProgram(program)
                            compile(false)
                        }
                    }
                    if (uploaded !== input) upload(input)
                    val view = patch.view
                    GL.glViewport(0, 0, w, h)
                    GL.glUniform4f(GL.glGetUniformLocation(program, "placement"), patch.originX, patch.originY, view.u, view.v)
                    GL.glUniform4f(GL.glGetUniformLocation(program, "transform"), view.cosine, view.sine, 0f, 0f)
                    GL.glUniform1f(GL.glGetUniformLocation(program, "screenHeight"), h.toFloat())
                    if (shift != null) copyOverlap(shift)
                    GL.glEnable(GL.GL_SCISSOR_TEST)
                    if (shift == null) shade(0, 0, w, h, split)
                    else shift.exposed { x, y, width, height -> shade(x, y, width, height, split) }
                    GL.glDisable(GL.GL_SCISSOR_TEST)
                    saveMap(w, h)
                    val error = GL.glGetError()
                    check(error == GL.GL_NO_ERROR) { "OpenGL ES: $error" }
                    // Canvas に渡す前にこの専用スレッドで書き込みの完了を待つ。
                    GL.glFinish()
                    check(EGL14.eglSwapBuffers(display, window))
                    checkNotNull(reader.acquireNextImage()).use { image ->
                        checkNotNull(image.hardwareBuffer).use { buffer ->
                            val bitmap = checkNotNull(Bitmap.wrapHardwareBuffer(buffer, null))
                            if (last == null) Log.i("SurfaceGpu", "地図の描画結果を保持 $w × $h")
                            return bitmap.asImageBitmap()
                        }
                    }
                } finally {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(display, window)
                }
            }
        }

        fun close() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
    }
}

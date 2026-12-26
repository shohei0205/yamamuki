// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.content.res.AssetManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLES31
import android.util.Log
import io.github.shohei0205.yamamuki.core.PanoramaGpuInput
import io.github.shohei0205.yamamuki.core.PanoramaGpuShader
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 眺望の画像を GPU(OpenGL ES 3.1 のコンピュートシェーダー、[PanoramaGpuShader])で描く。
 * EGL の文脈は、最初に描くときに専用のスレッドで作り、そのスレッドだけで使う。OpenGL ES 3.1 を使えない端末や、
 * 準備・描画に失敗したときは描かずに false を返す(呼び出し側は CPU で描く)。一度失敗したら、それからは GPU を使わない。
 */
class PanoramaGpuRenderer : AutoCloseable {
    private val gpu = ComputeRenderer("PanoramaGpu") { PanoramaGpuShader.GLSL }

    /** [input] の眺望を [out](幅 × 高さ、0xAARRGGBB)に描く。描けたら true。 */
    fun render(input: PanoramaGpuInput, out: IntArray): Boolean {
        if (out.size != input.width * input.height) {
            Log.w("PanoramaGpu", "画像の大きさが合わないので、GPU で描きません")
            return false
        }
        val groups = (input.width + PanoramaGpuShader.LOCAL_SIZE - 1) / PanoramaGpuShader.LOCAL_SIZE
        return gpu.render(out, PanoramaGpuShader.BINDING_PIXELS, groups, 1) {
            upload(PanoramaGpuShader.BINDING_INTS, input.ints.size * 4) { it.asIntBuffer().put(input.ints) }
            upload(PanoramaGpuShader.BINDING_FLOATS, input.floats.size * 4) { it.asFloatBuffer().put(input.floats) }
            upload(PanoramaGpuShader.BINDING_HEIGHTS, input.heights.size * 4) { it.asFloatBuffer().put(input.heights) }
            upload(PanoramaGpuShader.BINDING_COVER, input.coverAndTextureSize * 4) { data ->
                val ints = data.asIntBuffer().put(input.cover)
                input.texture?.layers?.forEach { ints.put(it.pixels) }
            }
        }
    }

    override fun close() = gpu.close()
}

/** 方位盤用。失敗したら以降のフレームはタイルの詰め直しも省く。 */
internal class SurfaceGpuRenderer(assets: AssetManager) : AutoCloseable {
    private val gpu = ComputeRenderer("SurfaceGpu") {
        "#version 310 es\n" + assets.open("Surface2D.txt").bufferedReader().use { it.readText() }
    }
    private var failed = false

    fun render(prepare: () -> SurfaceRaster.GpuInput?): IntArray? {
        if (failed) return null
        val input = prepare() ?: return null
        val size = SurfaceRaster.SIZE
        val out = IntArray(size * size)
        val groups = (size + 7) / 8
        failed = !gpu.render(out, 2, groups, groups) {
            upload(0, input.meta.size * 4) { it.asIntBuffer().put(input.meta) }
            upload(1, input.pixels.size * 4) { it.asIntBuffer().put(input.pixels) }
        }
        return if (failed) null else out
    }

    override fun close() = gpu.close()
}

/** 眺望と方位盤で共通の EGL 初期化・転送処理。文脈と専用スレッドは描画器ごとに持つ。 */
private class ComputeRenderer(private val tag: String, private val source: () -> String) : AutoCloseable {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, tag) }
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private val buffers = IntArray(5)

    /** 準備できたら true、できなかった・描画に失敗したら false。まだ準備していなければ null。専用のスレッドだけが読み書きする。 */
    private var ready: Boolean? = null

    fun render(out: IntArray, output: Int, groupsX: Int, groupsY: Int, inputs: ComputeRenderer.() -> Unit): Boolean {
        return executor.submit<Boolean> {
            try {
                if (ready == null) ready = setUp()
                if (ready != true) return@submit false
                GLES31.glUseProgram(program)
                inputs()
                val drawn = draw(out, output, groupsX, groupsY)
                if (!drawn) ready = false
                drawn
            } catch (e: Exception) {
                Log.w(tag, "GPU を使えないので CPU で描きます", e)
                ready = false
                false
            }
        }.get()
    }

    override fun close() {
        executor.submit { release() }
        executor.shutdown()
    }

    private fun setUp(): Boolean {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, version, 0, version, 1)) {
            Log.w(tag, "GPU を使えないので、CPU で描きます: EGL を初期化できません")
            return fail()
        }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attributes = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            Log.w(tag, "GPU を使えないので、CPU で描きます: OpenGL ES 3 の設定がありません")
            return fail()
        }
        val config = configs[0]
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        if (context == EGL14.EGL_NO_CONTEXT) {
            Log.w(tag, "GPU を使えないので、CPU で描きます: OpenGL ES 3 の文脈を作れません")
            return fail()
        }
        // 画面には描かないので、1 画素の画面外の面を使う。
        surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (surface == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surface, surface, context)) {
            Log.w(tag, "GPU を使えないので、CPU で描きます: EGL の文脈を使えません")
            return fail()
        }
        val major = IntArray(1)
        val minor = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
        GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
        if (major[0] < 3 || (major[0] == 3 && minor[0] < 1)) {
            Log.w(tag, "GPU を使えないので、CPU で描きます: OpenGL ES ${major[0]}.${minor[0]} ではコンピュートシェーダーを使えません")
            return fail()
        }
        val shader = GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GLES31.glShaderSource(shader, source())
        GLES31.glCompileShader(shader)
        val status = IntArray(1)
        GLES31.glGetShaderiv(shader, GLES31.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES31.glGetShaderInfoLog(shader)
            GLES31.glDeleteShader(shader)
            Log.w(tag, "GPU を使えないので、CPU で描きます: シェーダーを作れません: $log")
            return fail()
        }
        program = GLES31.glCreateProgram()
        GLES31.glAttachShader(program, shader)
        GLES31.glLinkProgram(program)
        GLES31.glDeleteShader(shader)
        GLES31.glGetProgramiv(program, GLES31.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.w(tag, "GPU を使えないので、CPU で描きます: シェーダーをつなげません: ${GLES31.glGetProgramInfoLog(program)}")
            return fail()
        }
        GLES31.glGenBuffers(buffers.size, buffers, 0)
        Log.i(tag, "GPU で描きます: ${GLES31.glGetString(GLES31.GL_RENDERER)} / OpenGL ES ${major[0]}.${minor[0]}")
        return true
    }

    private fun draw(out: IntArray, output: Int, groupsX: Int, groupsY: Int): Boolean {
        val size = out.size * 4
        val pixels = buffers[output]
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, pixels)
        GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, size, null, GLES31.GL_DYNAMIC_READ)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, output, pixels)
        // 転送に失敗したときは、前のフレームのバッファを参照しない。
        if (GLES31.glGetError() != GLES31.GL_NO_ERROR) {
            Log.w(tag, "GPU にデータを転送できませんでした")
            return false
        }
        GLES31.glDispatchCompute(groupsX, groupsY, 1)
        GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
        val mapped = GLES31.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0, size, GLES31.GL_MAP_READ_BIT) as? ByteBuffer
        if (mapped == null) {
            Log.w(tag, "GPU で描いた画像を読めません: GL のエラー ${GLES31.glGetError()}")
            return false
        }
        mapped.order(ByteOrder.nativeOrder()).asIntBuffer().get(out)
        if (!GLES31.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)) return false
        val error = GLES31.glGetError()
        if (error != GLES31.GL_NO_ERROR) {
            Log.w(tag, "GPU で描けませんでした: GL のエラー $error")
            return false
        }
        return true
    }

    fun upload(binding: Int, bytes: Int, fill: (ByteBuffer) -> Unit) {
        val data = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
        fill(data)
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffers[binding])
        GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, data, GLES31.GL_STATIC_DRAW)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, binding, buffers[binding])
    }

    private fun fail(): Boolean {
        release()
        return false
    }

    private fun release() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        if (context != EGL14.EGL_NO_CONTEXT && EGL14.eglMakeCurrent(display, surface, surface, context)) {
            if (program != 0) GLES31.glDeleteProgram(program)
            if (buffers[0] != 0) GLES31.glDeleteBuffers(buffers.size, buffers, 0)
        }
        program = 0
        buffers.fill(0)
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
        surface = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
        display = EGL14.EGL_NO_DISPLAY
    }
}

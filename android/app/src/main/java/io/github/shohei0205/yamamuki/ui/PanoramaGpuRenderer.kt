// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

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
import io.github.shohei0205.yamamuki.core.PanoramaSequence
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
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "PanoramaGpu") }
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var ridgeCount = -1
    private val buffers = IntArray(5)
    private var uploaded: FloatArray? = null
    private var pixelBytes = 0

    /** 準備できたら true、できなかった・描画に失敗したら false。まだ準備していなければ null。専用のスレッドだけが読み書きする。 */
    private var ready: Boolean? = null

    /** 標高の計算中に専用スレッドで初期化する。描画は同じキューで初期化の完了を待つ。 */
    fun prepare() {
        executor.submit { ensureReady() }
    }

    private fun ensureReady(): Boolean {
        if (ready == null) {
            ready = try {
                setUp()
            } catch (e: RuntimeException) {
                Log.w(TAG, "GPU の準備ができないので、CPU で描きます", e)
                fail()
            }
        }
        return ready == true
    }

    /** [input] の眺望を [out](幅 × 高さ、0xAARRGGBB)に描く。描けたら true。 */
    fun render(input: PanoramaGpuInput, out: IntArray, ridges: List<PanoramaSequence.Ridges>? = null): Boolean {
        if (out.size != input.width * input.height) {
            Log.w(TAG, "画像の大きさが合わないので、GPU で描きません")
            return false
        }
        val count = ridges?.sumOf { it.size } ?: 0
        if (ridges != null && count == 0) return true
        return executor.submit<Boolean> {
            if (!ensureReady()) return@submit false
            val drawn = try {
                draw(input, out, ridges, count)
            } catch (e: RuntimeException) {
                Log.w(TAG, "GPU で眺望を描けませんでした\n${e.stackTraceToString()}")
                false
            }
            if (!drawn) ready = false
            drawn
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
            Log.w(TAG, "GPU を使えないので、眺望は CPU で描きます: EGL を初期化できません")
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
            Log.w(TAG, "GPU を使えないので、眺望は CPU で描きます: OpenGL ES 3 の設定がありません")
            return fail()
        }
        val config = configs[0]
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        if (context == EGL14.EGL_NO_CONTEXT) {
            Log.w(TAG, "GPU を使えないので、眺望は CPU で描きます: OpenGL ES 3 の文脈を作れません")
            return fail()
        }
        // 画面には描かないので、1 画素の画面外の面を使う。
        surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (surface == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surface, surface, context)) {
            Log.w(TAG, "GPU を使えないので、眺望は CPU で描きます: EGL の文脈を使えません")
            return fail()
        }
        val major = IntArray(1)
        val minor = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
        GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
        if (major[0] < 3 || (major[0] == 3 && minor[0] < 1)) {
            Log.w(TAG, "GPU を使えないので、眺望は CPU で描きます: OpenGL ES ${major[0]}.${minor[0]} ではコンピュートシェーダーを使えません")
            return fail()
        }
        val shader = GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GLES31.glShaderSource(shader, PanoramaGpuShader.GLSL)
        GLES31.glCompileShader(shader)
        val status = IntArray(1)
        GLES31.glGetShaderiv(shader, GLES31.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES31.glGetShaderInfoLog(shader)
            GLES31.glDeleteShader(shader)
            Log.w(TAG, "GPU を使えないので、眺望は CPU で描きます: シェーダーを作れません: $log")
            return fail()
        }
        program = GLES31.glCreateProgram()
        GLES31.glAttachShader(program, shader)
        GLES31.glLinkProgram(program)
        GLES31.glDeleteShader(shader)
        GLES31.glGetProgramiv(program, GLES31.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.w(TAG, "GPU を使えないので、眺望は CPU で描きます: シェーダーをつなげません: ${GLES31.glGetProgramInfoLog(program)}")
            return fail()
        }
        ridgeCount = GLES31.glGetUniformLocation(program, "ridgeCount")
        if (ridgeCount < 0) return fail()
        GLES31.glGenBuffers(buffers.size, buffers, 0)
        Log.i(TAG, "GPU で眺望を描きます: ${GLES31.glGetString(GLES31.GL_RENDERER)} / OpenGL ES ${major[0]}.${minor[0]}")
        return true
    }

    private fun draw(input: PanoramaGpuInput, out: IntArray, ridges: List<PanoramaSequence.Ridges>?, count: Int): Boolean {
        GLES31.glUseProgram(program)
        upload(PanoramaGpuShader.BINDING_INTS, input.ints.size * 4) { it.asIntBuffer().put(input.ints) }
        GLES31.glUniform1i(ridgeCount, count)
        upload(PanoramaGpuShader.BINDING_FLOATS, (input.floats.size + count) * 4) {
            val buffer = it.asFloatBuffer().put(input.floats)
            ridges?.forEach { part -> buffer.put(part.codes, 0, part.size) }
        }
        // 標高の配列は眺望ごとに作り、同じ眺望の範囲を変えたときだけ共有する。
        if (uploaded !== input.heights) {
            upload(PanoramaGpuShader.BINDING_HEIGHTS, input.heights.size * 4) { it.asFloatBuffer().put(input.heights) }
            upload(PanoramaGpuShader.BINDING_COVER, input.coverAndTextureSize * 4) { data ->
                val ints = data.asIntBuffer().put(input.cover)
                input.texture?.layers?.forEach { ints.put(it.pixels) }
            }
            uploaded = input.heights
        }
        val size = (if (ridges == null) out.size else count) * 4
        val pixels = buffers[PanoramaGpuShader.BINDING_PIXELS]
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, pixels)
        if (pixelBytes < size) {
            GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, size, null, GLES31.GL_DYNAMIC_READ)
            pixelBytes = size
        }
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, PanoramaGpuShader.BINDING_PIXELS, pixels)
        val threads = if (ridges == null) input.width else count
        GLES31.glDispatchCompute((threads + PanoramaGpuShader.LOCAL_SIZE - 1) / PanoramaGpuShader.LOCAL_SIZE, 1, 1)
        GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
        val mapped = GLES31.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0, size, GLES31.GL_MAP_READ_BIT) as? ByteBuffer
        if (mapped == null) {
            Log.w(TAG, "GPU で描いた眺望を読めません: GL のエラー ${GLES31.glGetError()}")
            return false
        }
        val result = if (ridges == null) out else IntArray(count)
        mapped.order(ByteOrder.nativeOrder()).asIntBuffer().get(result)
        if (!GLES31.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)) return false
        var offset = 0
        ridges?.forEach { part ->
            part.applyTo(out, result, offset)
            offset += part.size
        }
        val error = GLES31.glGetError()
        if (error != GLES31.GL_NO_ERROR) {
            Log.w(TAG, "GPU で眺望を描けませんでした: GL のエラー $error")
            return false
        }
        return true
    }

    private fun upload(binding: Int, bytes: Int, fill: (ByteBuffer) -> Unit) {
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
        uploaded = null
        pixelBytes = 0
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
        surface = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
        display = EGL14.EGL_NO_DISPLAY
    }

    private companion object {
        const val TAG = "PanoramaGpuRenderer"
    }
}

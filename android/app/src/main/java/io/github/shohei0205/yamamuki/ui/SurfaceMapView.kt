// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES31 as GL
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.TextureView
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 画面と同じ解像度の背景。山名や目盛りは手前の Canvas が描く。 */
internal class SurfaceMapView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    data class State(
        val input: SurfaceRaster.GpuInput, val view: SurfaceRaster.GpuView, val originBottom: Float, val top: Float,
    )

    private var worker: Worker? = null
    private var latest: State? = null
    var onFailure: () -> Unit = {}
    var onReady: (Boolean) -> Unit = {}
    private var ready = false

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun update(state: State) {
        if (state == latest) return
        latest = state
        worker?.request(state, width, height)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val next = Worker(texture)
        worker = next
        latest?.let { next.request(it, width, height) }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        latest?.let { worker?.request(it, width, height) }
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (!ready) {
            ready = true
            onReady(true)
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val old = worker ?: return true
        worker = null
        ready = false
        onReady(false)
        old.stop()
        return false
    }

    // EGL は専用スレッドに閉じ込める。入力が続く間は待ち行列に最新の位置だけを残す。
    private inner class Worker(private val texture: SurfaceTexture) {
        private val thread = HandlerThread("SurfacePixels").apply { start() }
        private val handler = Handler(thread.looper)
        private val renderer = MapRenderer()
        @Volatile private var failed = false

        fun request(state: State, w: Int, h: Int) {
            if (failed || w <= 0 || h <= 0) return
            handler.removeCallbacksAndMessages(null)
            handler.post { draw(state, w, h) }
        }

        private fun draw(state: State, w: Int, h: Int) {
            if (failed) return
            try {
                renderer.draw(texture, state, w, h)
            } catch (e: Exception) {
                failed = true
                Log.w("SurfaceGpu", "地図の直接描画に失敗したので CPU で描きます", e)
                this@SurfaceMapView.post { if (worker === this) onFailure() }
            }
        }

        fun stop() {
            handler.removeCallbacksAndMessages(null)
            handler.post {
                renderer.close()
                texture.release()
                thread.quitSafely()
            }
        }
    }

    private inner class MapRenderer {
        private var display = EGL14.EGL_NO_DISPLAY
        private var eglContext = EGL14.EGL_NO_CONTEXT
        private var window = EGL14.EGL_NO_SURFACE
        private var program = 0
        private var atlas = 0
        private var grid = 0
        private var uploaded: SurfaceRaster.GpuInput? = null

        private fun prepare(texture: SurfaceTexture) {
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
            window = EGL14.eglCreateWindowSurface(display, configs[0], texture, intArrayOf(EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, window, window, eglContext))
            val status = IntArray(1)
            program = GL.glCreateProgram()
            fun attach(type: Int, source: String) {
                val shader = GL.glCreateShader(type)
                GL.glShaderSource(shader, "#version 310 es\n" + source)
                GL.glCompileShader(shader)
                GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, status, 0)
                check(status[0] != 0) { GL.glGetShaderInfoLog(shader) }
                GL.glAttachShader(program, shader)
                GL.glDeleteShader(shader)
            }
            attach(GL.GL_VERTEX_SHADER,
                "void main(){gl_Position=vec4(gl_VertexID==1?3.:-1.,gl_VertexID==2?3.:-1.,0.,1.);}")
            attach(GL.GL_FRAGMENT_SHADER, context.assets.open("Surface2D.txt").bufferedReader().use { it.readText() })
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

        fun draw(texture: SurfaceTexture, state: State, w: Int, h: Int) {
            val first = program == 0
            if (first) prepare(texture)
            if (uploaded !== state.input) upload(state.input)
            val view = state.view
            GL.glViewport(0, 0, w, h)
            GL.glUniform4f(GL.glGetUniformLocation(program, "placement"), w / 2f, h - state.originBottom, view.u, view.v)
            GL.glUniform4f(GL.glGetUniformLocation(program, "transform"), view.cosine, view.sine, state.top, 0f)
            GL.glUniform1f(GL.glGetUniformLocation(program, "screenHeight"), h.toFloat())
            GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
            val error = GL.glGetError()
            check(error == GL.GL_NO_ERROR) { "OpenGL ES: $error" }
            check(EGL14.eglSwapBuffers(display, window))
            if (first) Log.i("SurfaceGpu", "地図を画面に直接描画 $w × $h")
        }

        fun close() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
    }
}

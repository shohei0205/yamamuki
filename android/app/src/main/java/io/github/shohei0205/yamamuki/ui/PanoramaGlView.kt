// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.TextureView
import java.util.concurrent.atomic.AtomicReference

/** 画面の更新に描画が追いつかない間は、中間の向きをためずに最新の向きだけを渡す。 */
internal class PanoramaGlView(context: Context, private val onFailure: () -> Unit) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private var worker: Worker? = null
    private var latest: GlFrame? = null

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun submit(frame: GlFrame) {
        if (frame == latest) return
        latest = frame
        worker?.submit(frame)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        worker = Worker(surface).also { it.submit(latest) }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        worker?.submit(latest)
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        worker?.close()
        worker = null
        // 描画中に解放しないよう、GL スレッドが最後に解放する。
        return false
    }

    private inner class Worker(private val surface: SurfaceTexture) {
        private val thread = HandlerThread("PanoramaGL").apply { start() }
        private val handler = Handler(thread.looper)
        private val pending = AtomicReference<GlFrame?>()
        private val egl = PanoramaEgl()
        private var renderer: PanoramaGlRenderer? = null

        fun submit(frame: GlFrame?) {
            if (frame == null || pending.getAndSet(frame) != null) return
            handler.post {
                val next = pending.getAndSet(null) ?: return@post
                try {
                    val gl = renderer ?: run {
                        egl.open(surface)
                        PanoramaGlRenderer().also { renderer = it }
                    }
                    gl.draw(next)
                    egl.swap()
                } catch (e: RuntimeException) {
                    Log.w("PanoramaGL", "眺望を通常の描画に切り替えます", e)
                    this@PanoramaGlView.post { if (worker === this) onFailure() }
                }
            }
        }

        fun close() {
            pending.set(null)
            handler.post {
                egl.close()
                renderer = null
                surface.release()
                thread.quitSafely()
            }
        }
    }
}

/** 透過する描画面を用意し、背面にある空と星を見せる。 */
internal class PanoramaEgl : AutoCloseable {
    private var display = EGL_NO_DISPLAY
    private var context = EGL_NO_CONTEXT
    private var window = EGL_NO_SURFACE

    fun open(surface: SurfaceTexture) {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(display != EGL_NO_DISPLAY && eglInitialize(display, null, 0, null, 0))
        val attrs = intArrayOf(
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_STENCIL_SIZE, 8, EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        check(eglChooseConfig(display, attrs, 0, configs, 0, 1, IntArray(1), 0))
        val config = checkNotNull(configs[0])
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE), 0)
        check(context != EGL_NO_CONTEXT)
        window = eglCreateWindowSurface(display, config, surface, intArrayOf(EGL_NONE), 0)
        check(window != EGL_NO_SURFACE && eglMakeCurrent(display, window, window, context))
    }

    fun swap() {
        check(eglSwapBuffers(display, window)) { "eglSwapBuffers: ${eglGetError()}" }
    }

    override fun close() {
        if (display == EGL_NO_DISPLAY) return
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
        if (window != EGL_NO_SURFACE) eglDestroySurface(display, window)
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
        eglTerminate(display)
        eglReleaseThread()
    }
}

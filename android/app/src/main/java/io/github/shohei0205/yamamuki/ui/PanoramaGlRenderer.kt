// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.opengl.GLES20.*
import android.opengl.GLUtils
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.shohei0205.yamamuki.core.PanoramaPerspective
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import io.github.shohei0205.yamamuki.core.PanoramaTone
import io.github.shohei0205.yamamuki.core.PanoramaView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class GlSprite(val bitmap: Bitmap, val bounds: Rect, val alpha: Float)

/** 表示する向きと、その向きでの山名の位置をまとめて描画スレッドに渡す。 */
internal data class GlFrame(
    val image: PanoramaImage,
    val detail: PanoramaDetailImage?,
    val screen: PanoramaScreen,
    val height: Int,
    val tone: PanoramaTone,
    val ridgeWidth: Float,
    val fade: Float,
    val pointers: List<GlSprite> = emptyList(),
    val labels: List<GlSprite> = emptyList(),
)

/** 画面に必要な範囲だけを正距円筒で合成し、最後に透視投影する。GL の資源は EGL コンテキストと同時に破棄する。 */
internal class PanoramaGlRenderer {
    private val layer = program("""
        uniform sampler2D image;
        uniform vec4 uv;
        uniform vec4 tint;
        uniform float opacity;
        varying vec2 coord;
        void main() {
            vec4 c = texture2D(image, uv.xy + coord * uv.zw);
            if (opacity >= 0.0) {
                gl_FragColor = vec4(0.0, 0.0, 0.0, c.a * opacity);
            } else {
                gl_FragColor = vec4(mix(c.rgb, tint.rgb * c.a, tint.a), c.a);
            }
        }
    """)
    private val overlay = program("""
        uniform sampler2D image;
        uniform float alpha;
        varying vec2 coord;
        void main() {
            gl_FragColor = texture2D(image, coord) * alpha;
        }
    """)
    private val overlayRect = glGetUniformLocation(overlay, "rect")
    private val overlayAlpha = glGetUniformLocation(overlay, "alpha")
    private val projection = program("""
        uniform sampler2D image;
        uniform vec2 origin;
        uniform vec2 sourceSize;
        uniform vec2 scale;
        uniform float horizon;
        uniform float shift;
        uniform float focal;
        uniform float pixels;
        uniform vec2 fade;
        uniform vec3 foot;
        varying vec2 coord;
        void main() {
            vec2 d = vec2(gl_FragCoord.x, scale.y - gl_FragCoord.y) - origin;
            float az = atan(d.x / focal);
            float el = atan(d.y / (length(vec2(focal, d.x)) * scale.x));
            vec2 p = vec2(origin.x + shift, horizon) + vec2(az, el * scale.x) * pixels;
            vec4 c = texture2D(image, p / sourceSize);
            gl_FragColor = mix(c, vec4(foot, 1.0), clamp((p.y - fade.x) / fade.y, 0.0, 1.0));
        }
    """)
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
        rewind()
    }
    private val framebuffer = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
    private val composite = texture()
    private var width = 0
    private var height = 0
    private var allocatedHeight = 0
    private var currentImage: PanoramaImage? = null
    private val textures = object : android.util.LruCache<Bitmap, Int>(48 * 1024 * 1024) {
        override fun sizeOf(key: Bitmap, value: Int) = key.byteCount
        override fun entryRemoved(evicted: Boolean, key: Bitmap, oldValue: Int, newValue: Int?) {
            glDeleteTextures(1, intArrayOf(oldValue), 0)
        }
    }
    private val layerRect = glGetUniformLocation(layer, "rect")
    private val uv = glGetUniformLocation(layer, "uv")
    private val opacity = glGetUniformLocation(layer, "opacity")

    fun draw(frame: GlFrame) {
        val camera = PanoramaPerspective(frame.screen, frame.height.toDouble())
        val source = camera.source
        val image = frame.image
        // 下書きや前に見ていた地点のテクスチャを残さない。
        if (currentImage !== image) {
            textures.evictAll()
            currentImage = image
        }
        val view = image.view
        val px = source.pxPerDeg
        // 中間画像では地形と稜線を同じ画素に固定し、端数の移動は最後の投影で一度だけ行う。
        val anchor = source.x(view.leftDeg)
        val shift = kotlin.math.round(anchor) - anchor
        val scale = px * view.degPerPx
        val top = source.y(view.topDeg).roundToInt()
        fun rows(v: PanoramaView) = ((v.topDeg - v.bottomDeg) * px * source.verticalScale).roundToInt()
        val bottom = top + rows(view)
        begin(source.widthPx.roundToInt(), ceil(camera.sourceHeight).toInt().coerceAtLeast(1))
        val tint = frame.tone.groundTint
        glUniform4f(glGetUniformLocation(layer, "tint"), red(tint), green(tint), blue(tint), frame.tone.groundTintAlpha.toFloat())
        var start = 0
        for (chunk in image.chunks) {
            val x = source.x(view.leftDeg + start * view.degPerPx)
            start += chunk.width
            for (turn in -1..1) {
                val left = x + shift + turn * 360 * px
                val right = left + chunk.width * scale
                if (right <= 0 || left >= width) continue
                val bitmap = chunk.asAndroidBitmap()
                tile(bitmap, left.toFloat(), top, right.toFloat(), bottom)
                if (bottom < height) {
                    tile(bitmap, left.toFloat(), bottom, right.toFloat(), height, lastRow = true)
                }
            }
        }
        image.strokes?.let { strokes ->
            for (turn in -1..1) {
                val left = anchor + shift + turn * 360 * px
                ridges(strokes, left.toFloat(), top, bottom, scale.toFloat(), frame.ridgeWidth)
            }
        }
        // 拡大画像は透明な空も含めて上書きし、下の粗い稜線を消す。
        frame.detail?.let { detail ->
            val v = detail.view
            val left = shift + source.x(v.leftDeg + v.spanDeg / 2) - v.spanDeg / 2 * px
            val y = source.y(v.topDeg).roundToInt()
            val end = y + rows(v)
            val step = v.degPerPx * px
            var col = 0
            for (chunk in detail.chunks) {
                val l = left + col * step
                col += chunk.width
                val r = left + col * step
                if (r <= 0 || l >= width) continue
                tile(chunk.bitmap.asAndroidBitmap(), l.toFloat(), y, r.toFloat(), end, chunk.left, chunk.width)
            }
            detail.strokes?.let { ridges(it, left.toFloat(), y, end, step.toFloat(), frame.ridgeWidth) }
        }

        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, width, frame.height)
        glUseProgram(projection)
        glBindTexture(GL_TEXTURE_2D, composite)
        fun uniform(name: String) = glGetUniformLocation(projection, name)
        glUniform4f(uniform("rect"), -1f, -1f, 1f, 1f)
        glUniform1f(uniform("shift"), shift.toFloat())
        glUniform2f(uniform("origin"), width / 2f, frame.screen.horizonY.toFloat())
        glUniform2f(uniform("sourceSize"), width.toFloat(), allocatedHeight.toFloat())
        glUniform2f(uniform("scale"), source.verticalScale.toFloat(), frame.height.toFloat())
        glUniform1f(uniform("pixels"), Math.toDegrees(px).toFloat())
        glUniform1f(uniform("horizon"), source.horizonY.toFloat())
        glUniform1f(uniform("focal"), camera.focal.toFloat())
        glUniform2f(uniform("fade"), bottom.toFloat(), frame.fade)
        val foot = frame.tone.ground(image.footColor)
        glUniform3f(uniform("foot"), red(foot), green(foot), blue(foot))
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        if (frame.labels.isNotEmpty()) drawLabels(frame)
        val error = glGetError()
        check(error == GL_NO_ERROR) { "glGetError() = $error" }
    }

    private fun drawLabels(frame: GlFrame) {
        glUseProgram(overlay)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        fun draw(sprite: GlSprite) {
            val b = sprite.bounds
            bind(sprite.bitmap)
            glUniform1f(overlayAlpha, sprite.alpha)
            glUniform4f(overlayRect, 2 * b.left / width - 1, 1 - 2 * b.top / frame.height,
                2 * b.right / width - 1, 1 - 2 * b.bottom / frame.height)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
        if (frame.pointers.isNotEmpty()) {
            // 山名と重なる部分には引き出し線や点を描かない。
            glEnable(GL_STENCIL_TEST)
            glClearStencil(0)
            glClear(GL_STENCIL_BUFFER_BIT)
            glEnable(GL_SCISSOR_TEST)
            glClearStencil(1)
            for (label in frame.labels) {
                val b = label.bounds
                glScissor(b.left.roundToInt(), frame.height - b.bottom.roundToInt(),
                    b.width.roundToInt(), b.height.roundToInt())
                glClear(GL_STENCIL_BUFFER_BIT)
            }
            glDisable(GL_SCISSOR_TEST)
            glStencilFunc(GL_EQUAL, 0, 1)
            frame.pointers.forEach { draw(it) }
            glDisable(GL_STENCIL_TEST)
        }
        frame.labels.forEach { draw(it) }
        glDisable(GL_BLEND)
    }

    private fun begin(w: Int, h: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        if (width != w || allocatedHeight < h) {
            width = w
            allocatedHeight = (h + 63) / 64 * 64
            glBindTexture(GL_TEXTURE_2D, composite)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, allocatedHeight, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, composite, 0)
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
        }
        height = h
        glViewport(0, 0, width, height)
        glClear(GL_COLOR_BUFFER_BIT)
        glUseProgram(layer)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, quad)
        glUniform1f(opacity, -1f)
    }

    private fun tile(bitmap: Bitmap, left: Float, top: Int, right: Float, bottom: Int,
                     x: Int = 0, span: Int = bitmap.width, lastRow: Boolean = false) {
        if (bottom <= 0 || top >= height) return
        glUniform4f(uv, x.toFloat() / bitmap.width, if (lastRow) 1f else 0f,
            span.toFloat() / bitmap.width, if (lastRow) 0f else 1f)
        drawBitmap(bitmap, left, top.toFloat(), right, bottom.toFloat())
    }

    private fun ridges(strokes: PanoramaStrokes, left: Float, top: Int, bottom: Int, step: Float, thickness: Float) {
        val x = left.roundToInt()
        val w = (strokes.lines.width * step).roundToInt()
        if (x >= width || x + w <= 0 || top >= height || bottom <= 0) return
        glEnable(GL_SCISSOR_TEST)
        glScissor(x, top, w, bottom - top)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUniform4f(uv, 0f, 0f, 1f, 1f)
        strokes.tiles(left, top.toFloat(), step, (bottom - top).toFloat() / strokes.lines.height,
            width.toFloat(), height, thickness) { mask, l, t, alpha ->
            glUniform1f(opacity, alpha / 255f)
            drawBitmap(mask, l, t, l + mask.width, t + mask.height)
        }
        glUniform1f(opacity, -1f)
        glDisable(GL_BLEND)
        glDisable(GL_SCISSOR_TEST)
    }

    private fun drawBitmap(bitmap: Bitmap, l: Float, t: Float, r: Float, b: Float) {
        bind(bitmap)
        glUniform4f(layerRect, 2 * l / width - 1, 2 * t / height - 1, 2 * r / width - 1, 2 * b / height - 1)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun bind(bitmap: Bitmap) {
        val id = textures.get(bitmap)
        if (id == null) {
            val created = texture()
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
            textures.put(bitmap, created)
        } else glBindTexture(GL_TEXTURE_2D, id)
    }

    private fun texture(): Int {
        val id = IntArray(1)
        glGenTextures(1, id, 0)
        glBindTexture(GL_TEXTURE_2D, id[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return id[0]
    }

    private fun red(rgb: Int) = (rgb shr 16 and 255) / 255f
    private fun green(rgb: Int) = (rgb shr 8 and 255) / 255f
    private fun blue(rgb: Int) = (rgb and 255) / 255f

    private fun program(fragment: String): Int {
        val program = glCreateProgram()
        fun attach(type: Int, code: String) {
            val shader = glCreateShader(type)
            glShaderSource(shader, code)
            glCompileShader(shader)
            val ok = IntArray(1)
            glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { glGetShaderInfoLog(shader) }
            glAttachShader(program, shader)
            glDeleteShader(shader)
        }
        attach(GL_VERTEX_SHADER, """
            attribute vec2 vertex;
            uniform vec4 rect;
            varying vec2 coord;
            void main() {
                coord = vertex;
                gl_Position = vec4(mix(rect.xy, rect.zw, vertex), 0.0, 1.0);
            }
        """)
        attach(GL_FRAGMENT_SHADER, "precision highp float;\n" + fragment)
        glBindAttribLocation(program, 0, "vertex")
        glLinkProgram(program)
        val ok = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { glGetProgramInfoLog(program) }
        return program
    }
}

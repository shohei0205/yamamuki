// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Debug
import android.util.Log
import io.github.shohei0205.yamamuki.core.BenchmarkFlight
import io.github.shohei0205.yamamuki.core.BenchmarkPilot
import io.github.shohei0205.yamamuki.core.DroneCamera
import io.github.shohei0205.yamamuki.core.DroneTerrain
import io.github.shohei0205.yamamuki.core.FrameMeter
import io.github.shohei0205.yamamuki.core.PanoramaCover
import io.github.shohei0205.yamamuki.core.PanoramaPalette
import io.github.shohei0205.yamamuki.core.PanoramaTexture
import io.github.shohei0205.yamamuki.core.PanoramaTone
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** 飛行ベンチマークで描くもの。眺望の画像([PanoramaImage])を作ったときの格子と地表・地図を、GPU に渡す形にする。 */
class BenchmarkScene(image: PanoramaImage, headingDeg: Double, val tone: PanoramaTone) {
    /** 1 段の頂点(標高・傾き・地表)と、三角形の頂点の番号。 */
    class Level(val heights: Buffer, val slopes: Buffer, val covers: Buffer, val indices: Buffer, val count: Int, val samples: Int, val halfM: Float, val stepM: Float)

    /** 地面に貼る地図 1 枚。透明度を掛けた色。 */
    class Map(val pixels: Buffer, val size: Int, val halfM: Float)

    val terrain: DroneTerrain
    val flight: BenchmarkFlight
    val levels: List<Level>
    val maps: List<Map>
    val colors: Buffer = buffer(DroneTerrain.Look.colors.size) { b -> DroneTerrain.Look.colors.forEach { b.putInt(rgba(it)) } }
    val triangles: Int
    val mapShade: Float
    val ridgeShade: Float

    init {
        terrain = DroneTerrain(image.grid)
        val cover: PanoramaCover? = image.cover
        val texture: PanoramaTexture? = image.texture
        flight = BenchmarkFlight(headingDeg, terrain::groundM)
        levels = terrain.grid.rings.mapIndexed { k, ring ->
            val indices = terrain.triangles(k)
            val heights = terrain.heights(k)
            val slopes = terrain.slopes(k)
            // 地表データが無ければ、森林の濃さが分からない印(最上位のバイト)を入れ、標高だけで塗る。
            val covers = cover?.let { DroneTerrain.covers(it, k) } ?: IntArray(heights.size) { 0xFF shl 24 }
            Level(
                buffer(heights.size) { b -> b.asFloatBuffer().put(heights) },
                buffer(slopes.size) { b -> b.asFloatBuffer().put(slopes) },
                buffer(covers.size) { b -> b.asIntBuffer().put(covers) },
                buffer(indices.size) { b -> b.asIntBuffer().put(indices) },
                indices.size, ring.samples, (ring.halfKm * 1000).toFloat(), (ring.stepKm * 1000).toFloat(),
            )
        }
        triangles = levels.sumOf { it.count } / 3
        // 上空からは足もとの細かい地図は要らないので、広い方から 4 枚だけ使う。iOS と同じ。
        maps = texture?.layers.orEmpty().takeLast(MAX_MAPS).map { layer ->
            Map(buffer(layer.pixels.size) { b -> layer.pixels.forEach { b.putInt(rgba(it)) } }, layer.size, (layer.halfKm * 1000).toFloat())
        }
        mapShade = (texture?.shadeStrength ?: 0.0).toFloat()
        ridgeShade = (texture?.ridgeShade ?: PanoramaPalette.VIEW.ridgeShade).toFloat()
    }

    private companion object {
        const val MAX_MAPS = 4

        /** 4 バイトの値を [count] 個入れるバッファー。 */
        fun buffer(count: Int, fill: (ByteBuffer) -> Unit): Buffer =
            ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).also(fill).rewind()

        /** 0xAARRGGBB を、透明度を掛けた赤・緑・青・透明度のバイトの並びにする。縮めた画像で、欠けた所の色がにじまないようにするため。 */
        fun rgba(color: Int): Int {
            val a = color ushr 24
            fun c(shift: Int) = (color shr shift and 0xFF) * a / 255
            return (a shl 24) or (c(0) shl 16) or (c(8) shl 8) or c(16)
        }
    }
}

/**
 * 飛行ベンチマークの地形と空を、OpenGL ES 3.0 で毎コマ描き、かかった時間を測る。色・陰影・かすみ・稜線の線は眺望に合わせる。
 * iOS の DroneRenderer と同じ見た目。[onSnapshot] には 1 秒ごとの計測を、[onFailure] には描けなかったことを、描画のスレッドから渡す。
 */
class BenchmarkRenderer(
    private val scene: BenchmarkScene,
    private val onSnapshot: (Snapshot) -> Unit,
    private val onFailure: () -> Unit,
) : GLSurfaceView.Renderer {
    /** 1 秒ごとの計測と、描いている大きさ(画素)、始めてからの時間(秒)、飛行の何周目か、出している山名の数と、その計算にかかった 1 コマの時間(ミリ秒)。 */
    data class Snapshot(val meter: FrameMeter.Snapshot, val width: Int, val height: Int, val seconds: Double, val lap: Int, val labels: Int, val labelMs: Double)

    private class Mesh(val vao: Int, val level: BenchmarkScene.Level)

    /** スワイプとタップの操作。描画のスレッドから呼ぶ。 */
    val pilot = BenchmarkPilot()

    /** 重ねる山名。用意ができるまでは null。 */
    @Volatile
    var labels: BenchmarkLabels? = null
    private var labelNanos = 0L
    private var labelFrames = 0
    private var labelCount = 0

    private val meter = FrameMeter()
    private var failed = false
    private var width = 1
    private var height = 1
    private var terrain = Program(0)
    private var sky = Program(0)
    private var finish = Program(0)
    private var sprite = Program(0)
    private var meshes = emptyList<Mesh>()
    private var lut = 0
    private var maps = IntArray(0)
    private val target = IntArray(3)
    private var empty = 0

    /** GPU の時間を測る問い合わせ。結果は数コマ遅れて届くので、順に使い回す。対応していない端末では空。 */
    private var queries = IntArray(0)
    private var asked = 0
    private var answered = 0

    private var lastNanos = 0L
    private var seconds = 0.0
    private var reportedAt = 0.0

    private class Program(val id: Int) {
        private val locations = HashMap<String, Int>()
        fun at(name: String) = locations.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded {
        val extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty().split(' ')
        terrain = program(TERRAIN_VERTEX, TERRAIN_FRAGMENT)
        sky = program(SCREEN_VERTEX, SKY_FRAGMENT)
        finish = program(SCREEN_VERTEX, FINISH_FRAGMENT)
        sprite = program(SPRITE_VERTEX, SPRITE_FRAGMENT)
        labels?.reset()
        meshes = scene.levels.map(::mesh)
        empty = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
        lut = texture(DroneTerrain.Look.LUT_SIZE, 3, scene.colors, mips = false, anisotropic = false)
        val anisotropic = "GL_EXT_texture_filter_anisotropic" in extensions
        maps = scene.maps.map { texture(it.size, it.size, it.pixels, mips = true, anisotropic) }.toIntArray()
        queries = IntArray(if ("GL_EXT_disjoint_timer_query" in extensions) QUERY_COUNT else 0)
        if (queries.isNotEmpty()) GLES30.glGenQueries(queries.size, queries, 0)
        asked = 0
        answered = 0
        // 作り直しの前の描画先は、古いコンテキストと一緒に消えている。
        target.fill(0)
        lastNanos = 0
        check("setup")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = guarded {
        this.width = width
        this.height = height
        if (target[0] != 0) {
            GLES30.glDeleteFramebuffers(1, target, 0)
            GLES30.glDeleteTextures(2, target, 1)
        }
        GLES30.glGenFramebuffers(1, target, 0)
        GLES30.glGenTextures(2, target, 1)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target[0])
        for ((i, format) in listOf(GLES30.GL_RGBA8, GLES30.GL_DEPTH_COMPONENT24).withIndex()) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target[i + 1])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, width, height)
            filter(GLES30.GL_NEAREST, GLES30.GL_NEAREST)
            val attachment = if (i == 0) GLES30.GL_COLOR_ATTACHMENT0 else GLES30.GL_DEPTH_ATTACHMENT
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, attachment, GLES30.GL_TEXTURE_2D, target[i + 1], 0)
        }
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "framebuffer 0x${status.toString(16)}" }
        check("target")
    }

    override fun onDrawFrame(gl: GL10?) = guarded {
        val began = System.nanoTime()
        // 画面や GPU が空くのを待つ時間を数えないよう、このスレッドが CPU を使った時間で測る。
        val cpuBegan = Debug.threadCpuTimeNanos()
        val interval = if (lastNanos == 0L) 0.0 else (began - lastNanos) / 1e9
        lastNanos = began
        // 裏に回っていたあいだは進めない。
        if (interval <= 1) {
            seconds += interval
            pilot.advance(interval)
        }
        readQueries()
        // 結果の届いていない問い合わせは使い回さない。
        val measured = asked - answered < queries.size
        if (measured) GLES30.glBeginQuery(TIME_ELAPSED, queries[asked % queries.size])
        val camera = scene.flight.camera(pilot.time, width.toDouble() / height, pilot.turnDeg)
        draw(camera)
        drawLabels(camera)
        if (measured) {
            GLES30.glEndQuery(TIME_ELAPSED)
            asked++
        }
        meter.add(interval, (Debug.threadCpuTimeNanos() - cpuBegan) / 1e6)
        if (seconds - reportedAt >= 1) {
            reportedAt = seconds
            check("draw")
            meter.take()?.let {
                onSnapshot(Snapshot(it, width, height, seconds, (pilot.time / BenchmarkFlight.SECONDS).toInt() + 1,
                    labelCount, labelNanos / 1e6 / max(1, labelFrames)))
                labelNanos = 0
                labelFrames = 0
            }
        }
    }

    private fun readQueries() {
        if (queries.isEmpty()) return
        val value = IntArray(1)
        // 省電力の切り替えなどで時計が乱れたあいだの結果は捨てる。
        GLES30.glGetIntegerv(GPU_DISJOINT, value, 0)
        val valid = value[0] == 0
        while (answered < asked) {
            val query = queries[answered % queries.size]
            GLES30.glGetQueryObjectuiv(query, GLES30.GL_QUERY_RESULT_AVAILABLE, value, 0)
            if (value[0] == 0) break
            GLES30.glGetQueryObjectuiv(query, GLES30.GL_QUERY_RESULT, value, 0)
            if (valid) meter.addGpu((value[0].toLong() and 0xFFFFFFFFL) / 1e6)
            answered++
        }
    }

    private fun draw(camera: DroneCamera) {
        val look = DroneTerrain.Look
        val axes = camera.axes
        val tanX = tan(Math.toRadians(camera.fovDeg / 2))
        val tanY = tanX * height / width
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target[0])
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)

        GLES30.glUseProgram(sky.id)
        GLES30.glBindVertexArray(empty)
        sky.vector("uForward", axes.forward)
        sky.vector("uRight", axes.right, tanX)
        sky.vector("uUp", axes.up, tanY)
        val stops = scene.tone.skyStops.take(SKY_STOPS)
        for (i in 0 until SKY_STOPS) {
            val (angle, rgb) = stops[min(i, stops.size - 1)]
            sky.color("uSky[$i]", rgb, angle.toFloat())
        }
        GLES30.glUniform1i(sky.at("uSkyCount"), stops.size)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glUseProgram(terrain.id)
        GLES30.glUniform3f(terrain.at("uCamera"), camera.east.toFloat(), camera.north.toFloat(), camera.altitudeM.toFloat())
        terrain.vector("uForward", axes.forward)
        terrain.vector("uRight", axes.right, 1 / tanX)
        terrain.vector("uUp", axes.up, 1 / tanY)
        terrain.vector("uLight", look.light)
        terrain.color("uSea", look.sea, 0f)
        terrain.color("uSkyLow", look.sky, 0f)
        terrain.color("uHaze", look.haze, (DroneTerrain.Look.HAZE_KM * 1000).toFloat())
        terrain.color("uGap", DroneTerrain.Look.GAP, 0f)
        terrain.color("uTint", scene.tone.groundTint, scene.tone.groundTintAlpha.toFloat())
        GLES30.glUniform3f(terrain.at("uStrength"), look.shadeStrength.toFloat(), scene.mapShade, DroneCamera.DROP_PER_M2.toFloat())
        fun half(i: Int) = scene.maps.getOrNull(i)?.halfM ?: 0f
        GLES30.glUniform4f(terrain.at("uMapHalf"), half(0), half(1), half(2), half(3))
        bind(0, lut, terrain.at("uLut"))
        for (i in 0 until MAP_UNITS) bind(i + 1, maps.getOrElse(i) { lut }, terrain.at("uMap$i"))
        for (mesh in meshes) {
            GLES30.glUniform3f(terrain.at("uGrid"), mesh.level.halfM, mesh.level.stepM, mesh.level.samples.toFloat())
            GLES30.glBindVertexArray(mesh.vao)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.level.count, GLES30.GL_UNSIGNED_INT, 0)
        }

        // 画面へ。稜線の線を引きながら写す。
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(finish.id)
        GLES30.glBindVertexArray(empty)
        bind(0, target[1], finish.at("uColor"))
        bind(1, target[2], finish.at("uDepth"))
        GLES30.glUniform1f(finish.at("uRidgeShade"), scene.ridgeShade)
        GLES30.glUniform1i(finish.at("uLine"), max(1, (min(width, height) / 600f).toInt()))
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /** 山名の札を、仕上げた画面に重ねる。 */
    private fun drawLabels(camera: DroneCamera) {
        val labels = labels ?: return
        val began = Debug.threadCpuTimeNanos()
        val sprites = labels.sprites(camera, width, height, seconds)
        labelNanos += Debug.threadCpuTimeNanos() - began
        labelFrames++
        labelCount = sprites.size / 3
        if (sprites.isEmpty()) return
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(sprite.id)
        GLES30.glBindVertexArray(empty)
        for (s in sprites) {
            bind(0, s.texture, sprite.at("uImage"))
            GLES30.glUniform4f(sprite.at("uRect"), s.left / width * 2 - 1, 1 - s.top / height * 2, s.right / width * 2 - 1, 1 - s.bottom / height * 2)
            GLES30.glUniform4fv(sprite.at("uTint"), 1, s.color, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun Program.vector(name: String, v: DoubleArray, scale: Double = 1.0) =
        GLES30.glUniform3f(at(name), (v[0] * scale).toFloat(), (v[1] * scale).toFloat(), (v[2] * scale).toFloat())

    private fun Program.color(name: String, rgb: Int, w: Float) =
        GLES30.glUniform4f(at(name), (rgb shr 16 and 0xFF) / 255f, (rgb shr 8 and 0xFF) / 255f, (rgb and 0xFF) / 255f, w)

    private fun bind(unit: Int, texture: Int, location: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(location, unit)
    }

    private fun mesh(level: BenchmarkScene.Level): Mesh {
        val vao = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
        val buffers = IntArray(4).also { GLES30.glGenBuffers(4, it, 0) }
        GLES30.glBindVertexArray(vao)
        fun attribute(index: Int, data: Buffer, size: Int, type: Int, normalized: Boolean) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[index])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.capacity(), data, GLES30.GL_STATIC_DRAW)
            GLES30.glEnableVertexAttribArray(index)
            GLES30.glVertexAttribPointer(index, size, type, normalized, 0, 0)
        }
        attribute(0, level.heights, 1, GLES30.GL_FLOAT, false)
        attribute(1, level.slopes, 2, GLES30.GL_FLOAT, false)
        attribute(2, level.covers, 4, GLES30.GL_UNSIGNED_BYTE, true)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[3])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, level.indices.capacity(), level.indices, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)
        return Mesh(vao, level)
    }

    private fun texture(width: Int, height: Int, pixels: Buffer, mips: Boolean, anisotropic: Boolean): Int {
        val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        filter(if (mips) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR, GLES30.GL_LINEAR)
        if (mips) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        if (anisotropic) GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, TEXTURE_MAX_ANISOTROPY, 8f)
        return id
    }

    private fun filter(shrink: Int, grow: Int) {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, shrink)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, grow)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun program(vertex: String, fragment: String): Program {
        val id = GLES30.glCreateProgram()
        for ((type, source) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val ok = IntArray(1).also { GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, it, 0) }[0]
            check(ok != 0) { "shader: ${GLES30.glGetShaderInfoLog(shader)}" }
            GLES30.glAttachShader(id, shader)
            GLES30.glDeleteShader(shader)
        }
        GLES30.glLinkProgram(id)
        val ok = IntArray(1).also { GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, it, 0) }[0]
        check(ok != 0) { "program: ${GLES30.glGetProgramInfoLog(id)}" }
        return Program(id)
    }

    private fun check(step: String) {
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "$step: 0x${error.toString(16)}" }
    }

    /** 描けない端末では、アプリを落とさずに知らせる。 */
    private inline fun guarded(block: () -> Unit) {
        if (failed) return
        try {
            block()
        } catch (e: IllegalStateException) {
            failed = true
            Log.e("Yamamuki", "飛行ベンチマークを描けません", e)
            onFailure()
        }
    }

    private companion object {
        const val QUERY_COUNT = 6
        const val SKY_STOPS = 4
        const val MAP_UNITS = 4
        const val TIME_ELAPSED = 0x88BF
        const val GPU_DISJOINT = 0x8FBB
        const val TEXTURE_MAX_ANISOTROPY = 0x84FE

        /** 描き始める距離(m)。地面とは 200 m 以上離れて飛ぶ。奥行きの値は 1 - NEAR_M / 距離 になる。 */
        const val NEAR_M = "50.0"

        const val SCREEN_VERTEX = """#version 300 es
            out vec2 at;
            void main() {
                at = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
                gl_Position = vec4(at, 0.0, 1.0);
            }"""

        // 札の絵。uRect は左・上・右・下。
        const val SPRITE_VERTEX = """#version 300 es
            uniform vec4 uRect;
            out vec2 at;
            void main() {
                at = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
                gl_Position = vec4(mix(uRect.xy, uRect.zw, at), 0.0, 1.0);
            }"""

        const val SPRITE_FRAGMENT = """#version 300 es
            precision mediump float;
            in vec2 at;
            uniform sampler2D uImage;
            uniform vec4 uTint;
            out vec4 color;
            void main() { color = texture(uImage, at) * uTint; }"""

        // 空。地平線より下は、いちばん低い所の色にする。
        const val SKY_FRAGMENT = """#version 300 es
            precision highp float;
            in vec2 at;
            uniform vec3 uForward, uRight, uUp;
            uniform vec4 uSky[4];
            uniform int uSkyCount;
            out vec4 color;
            void main() {
                vec3 ray = uForward + uRight * at.x + uUp * at.y;
                float angle = degrees(atan(ray.z, length(ray.xy)));
                vec3 c = uSky[0].rgb;
                for (int i = 1; i < uSkyCount; i++) {
                    c = mix(c, uSky[i].rgb, clamp((angle - uSky[i - 1].w) / (uSky[i].w - uSky[i - 1].w), 0.0, 1.0));
                }
                color = vec4(c, 1.0);
            }"""

        const val TERRAIN_VERTEX = """#version 300 es
            precision highp float;
            layout(location = 0) in float aHeight;
            layout(location = 1) in vec2 aSlope;
            layout(location = 2) in vec4 aCover;
            uniform vec3 uCamera, uForward, uRight, uUp, uGrid, uStrength;
            out vec3 vRay;
            out vec2 vAt;
            out vec2 vSlope;
            out float vHeight;
            out vec4 vCover;
            void main() {
                int n = int(uGrid.z);
                vAt = vec2(float(gl_VertexID % n) * uGrid.y - uGrid.x, uGrid.x - float(gl_VertexID / n) * uGrid.y);
                vHeight = aHeight;
                vSlope = aSlope;
                vCover = aCover;
                vec2 flat_ = vAt - uCamera.xy;
                vRay = vec3(flat_, aHeight - uCamera.z - dot(flat_, flat_) * uStrength.z);
                float depth = dot(uForward, vRay);
                gl_Position = vec4(dot(uRight, vRay), dot(uUp, vRay), depth - 2.0 * $NEAR_M, depth);
            }"""

        const val TERRAIN_FRAGMENT = """#version 300 es
            precision highp float;
            precision highp sampler2D;
            in vec3 vRay;
            in vec2 vAt;
            in vec2 vSlope;
            in float vHeight;
            in vec4 vCover;
            uniform vec3 uLight, uStrength;
            uniform vec4 uSea, uSkyLow, uHaze, uGap, uTint, uMapHalf;
            uniform sampler2D uLut, uMap0, uMap1, uMap2, uMap3;
            out vec4 color;

            // 地図を 1 枚重ねる。left は、まだ塗られていない割合。
            void drape(sampler2D map, float half_, vec2 dx, vec2 dy, inout vec3 sum, inout float left) {
                float edge = max(abs(vAt.x), abs(vAt.y)) / max(half_, 1.0);
                if (half_ <= 0.0 || edge >= 1.0 || left <= 0.004) return;
                vec2 scale = vec2(1.0, -1.0) / (2.0 * half_);
                vec4 m = textureGrad(map, vAt * scale + 0.5, dx * scale, dy * scale) * left * clamp((1.0 - edge) * 12.0, 0.0, 1.0);
                sum += m.rgb;
                left -= m.a;
            }

            void main() {
                // 陰影。平らな所で 1。日陰の中にも傾きの差を残す。
                float shade = min(dot(vec3(-vSlope, 1.0), uLight) / sqrt(dot(vSlope, vSlope) + 1.0) / uLight.z, 1.6);
                if (shade < 0.3) shade = 0.3 * exp((shade - 0.3) / 0.6);
                float x = clamp(vHeight / ${DroneTerrain.Look.LUT_STEP_M} + 0.5, 0.5, ${DroneTerrain.Look.LUT_SIZE}.0 - 0.5) / ${DroneTerrain.Look.LUT_SIZE}.0;
                vec3 base = vCover.w > 0.5 ? textureLod(uLut, vec2(x, 0.5 / 3.0), 0.0).rgb
                    : mix(textureLod(uLut, vec2(x, 1.5 / 3.0), 0.0).rgb, textureLod(uLut, vec2(x, 2.5 / 3.0), 0.0).rgb, vCover.x);
                float lit = 1.0 + (shade - 1.0) * uStrength.x;
                float angle = degrees(atan(vRay.z, length(vRay.xy)));
                vec3 water = mix(uSea.rgb, uSkyLow.rgb, 0.5 * exp(-max(0.0, -angle) / 2.0));
                vec3 c = mix(clamp(base * lit, 0.0, 1.0), water, smoothstep(${PanoramaCover.WATER_LOW}, ${PanoramaCover.WATER_HIGH}, vCover.y));
                c = mix(c, clamp(uGap.rgb * lit, 0.0, 1.0), vCover.z);
                // 細かい地図で欠けた所は、次に広い地図で補う。
                vec2 dx = dFdx(vAt), dy = dFdy(vAt);
                vec3 map = vec3(0.0);
                float left = 1.0;
                drape(uMap0, uMapHalf.x, dx, dy, map, left);
                drape(uMap1, uMapHalf.y, dx, dy, map, left);
                drape(uMap2, uMapHalf.z, dx, dy, map, left);
                drape(uMap3, uMapHalf.w, dx, dy, map, left);
                c = c * left + clamp(map * (1.0 + (shade - 1.0) * uStrength.y), 0.0, 1.0);
                c = mix(c, uHaze.rgb, 1.0 - exp(-length(vRay) / uHaze.w));
                color = vec4(mix(c, uTint.rgb, uTint.a), 1.0);
            }"""

        // 奥の地面や空との距離が大きく離れている縁に、手前の側だけ線を引く。
        const val FINISH_FRAGMENT = """#version 300 es
            precision highp float;
            precision highp sampler2D;
            uniform sampler2D uColor, uDepth;
            uniform float uRidgeShade;
            uniform int uLine;
            out vec4 color;

            float distanceAt(ivec2 p) {
                float z = texelFetch(uDepth, clamp(p, ivec2(0), textureSize(uDepth, 0) - 1), 0).r;
                return z >= 1.0 ? 1e9 : $NEAR_M / (1.0 - z);
            }

            // 稜線の線の濃さ(手前で 1)。眺望の TerrainPanorama と同じ。
            float ridgeLevel(float km) {
                float v = km <= 1.0 ? 45.0 : km <= 10.0 ? 45.0 - (km - 1.0) * 5.0 / 9.0 : km <= 30.0 ? 40.0 - (km - 10.0) / 2.0
                    : km <= 50.0 ? 30.0 - (km - 30.0) * 0.4 : km <= 100.0 ? 22.0 - (km - 50.0) * 0.2
                    : km <= 140.0 ? 12.0 - (km - 100.0) * 0.1 : 8.0;
                return v / 45.0;
            }

            bool edge(float d, float far, float back) {
                // 斜面をかすめて見る所では、隣の画素でも距離が離れるので、反対側の変わり方を差し引く。
                return far - d - 3.0 * max(0.0, d - back) > max(80.0, d * 0.03);
            }

            void main() {
                ivec2 p = ivec2(gl_FragCoord.xy);
                vec3 c = texelFetch(uColor, p, 0).rgb;
                float d = distanceAt(p);
                if (d < 1e8) {
                    float l = distanceAt(p - ivec2(uLine, 0)), r = distanceAt(p + ivec2(uLine, 0));
                    float b = distanceAt(p - ivec2(0, uLine)), t = distanceAt(p + ivec2(0, uLine));
                    if (edge(d, l, r) || edge(d, r, l) || edge(d, b, t) || edge(d, t, b)) c *= 1.0 - (1.0 - uRidgeShade) * ridgeLevel(d / 1000.0);
                }
                color = vec4(c, 1.0);
            }"""
    }
}

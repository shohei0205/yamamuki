// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** 眺望の地面に貼る地図。iOS の PanoramaTextureTests と同じ確認。 */
class PanoramaTextureTest {
    private val red = 0xFFFF0000.toInt()
    private val blue = 0xFF0000FF.toInt()

    private fun layer(halfKm: Double, size: Int, color: (Int, Int) -> Int) =
        PanoramaTexture.Layer(halfKm, size, IntArray(size * size) { color(it % size, it / size) })

    @Test
    fun colorComesFromTheNarrowestLayerThatHasTheMap() {
        // 狭い画像の北東の 1/4 は、タイルが取れずに透明。
        val near = layer(1.0, 4) { x, y -> if (x >= 2 && y < 2) 0 else red }
        val far = layer(4.0, 4) { x, _ -> if (x == 3) 0 else blue }
        val texture = PanoramaTexture(listOf(near, far), 0.0)
        assertEquals(red, texture.colorAt(-0.5, -0.5))
        assertEquals(blue, texture.colorAt(0.75, 0.75))
        assertEquals(blue, texture.colorAt(-2.0, 2.0))
        // 広い画像でも透明な所と、画像の外は色なし。
        assertEquals(0, texture.colorAt(3.5, 0.0))
        assertEquals(0, texture.colorAt(5.0, 0.0))
    }

    @Test
    fun colorIsInterpolatedWithoutMixingTransparentPixels() {
        // 北が上、西が左。左半分が赤、右半分が青。
        val texture = PanoramaTexture(listOf(layer(1.0, 2) { x, _ -> if (x == 0) red else blue }), 0.0)
        assertEquals(red, texture.colorAt(-0.9, 0.9))
        assertEquals(0xFF800080.toInt(), texture.colorAt(0.0, 0.0))
        // 透明な画素との間では、色は変えずに透明度だけを下げる。
        val half = PanoramaTexture(listOf(layer(1.0, 2) { x, _ -> if (x == 0) red else 0x000000FF }), 0.0)
        assertEquals(0x80FF0000.toInt(), half.colorAt(0.0, 0.0))
    }

    @Test
    fun layersReachTheFarthestDistance() {
        assertEquals(listOf(1.0, 4.0, 16.0, 30.0), PanoramaTexture.halfKms(30.0))
        assertEquals(listOf(1.0, 4.0, 16.0, 64.0, 144.0), PanoramaTexture.halfKms(144.0))
        assertEquals(listOf(1.0, 4.0), PanoramaTexture.halfKms(4.0))
    }

    @Test
    fun tilesAreLimited() {
        // どの地図でも、日本の南北のどこでも、1 枚の画像で取るタイルは 49 枚まで、全部で 180 枚まで。
        for (surface in OnlineSurface.entries) for (lat in listOf(24.3, 35.36, 45.5)) {
            val counts = PanoramaTexture.halfKms(144.0).map { halfKm ->
                val frame = SurfaceFrame(lat, 138.7, halfKm)
                SurfaceRaster.imageTiles(frame, PanoramaTexture.level(surface.levels, frame)!!, PanoramaTexture.SIZE).size
            }
            assertTrue(counts.all { it in 1..49 } && counts.sum() <= 180, "$surface $lat: $counts")
        }
    }

    @Test
    fun renderDrapesTheMapOverTheGround() {
        val rings = listOf(PanoramaRing(4.0, 41))
        val grid = PanoramaGrid(rings, listOf(FloatArray(41 * 41) { 100f }))
        val view = PanoramaView(degPerPx = 1.0, topDeg = 5.0, bottomDeg = -30.0)
        fun draw(texture: PanoramaTexture?) = IntArray(view.width * view.height).also {
            TerrainPanorama.render(grid, 103.6, view, PanoramaPalette.VIEW, it, texture = texture)
        }
        val plain = draw(null)
        // 透明な地図なら、地図が無いときと同じ絵になる。
        assertContentEquals(plain, draw(PanoramaTexture(listOf(layer(4.0, 4) { _, _ -> 0 }), 0.5)))
        val draped = draw(PanoramaTexture(listOf(layer(1.0, 200) { x, _ -> if (x < 100) red else blue }), 0.5))
        val bottom = (view.height - 1) * view.width
        // 東(方位 90°)の足もとは青、西(270°)は赤。空は変わらない。
        assertTrue((draped[bottom + 90] and 0xFF) > 200 && (draped[bottom + 270] shr 16 and 0xFF) > 200)
        assertEquals(plain[0], draped[0])
        assertNotEquals(plain[bottom + 90], draped[bottom + 90])
    }

    @Test
    fun ridgeLineIsLighterOnTheMap() {
        // 平らな地面の上端(空との境)の 2 行に線を引く。
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 41)), listOf(FloatArray(41 * 41) { 100f }))
        val view = PanoramaView(degPerPx = 1.0, topDeg = 5.0, bottomDeg = -30.0)
        fun line(ridgeShade: Double): Int {
            val white = PanoramaTexture(listOf(layer(4.0, 4) { _, _ -> 0xFFFFFFFF.toInt() }), 0.0, ridgeShade)
            val out = IntArray(view.width * view.height)
            TerrainPanorama.render(grid, 103.6, view, PanoramaPalette.VIEW, out, texture = white)
            val top = (0 until view.height).first { out[it * view.width] != TerrainPanorama.SKY }
            return out[top * view.width] and 0xFF
        }
        val none = line(1.0)
        // 約 4 km 先の稜線は通常の地表で 43%。写真でも同じ比率で薄くする。
        assertEquals(none * (1 - 0.2 * 43 / 45), line(0.8).toDouble(), 1.0)
        assertEquals(none * 0.57, line(0.55).toDouble(), 1.0)
        // 地図を貼ると薄く、写真ではさらに薄くする。
        val plain = PanoramaPalette.VIEW.ridgeShade
        assertTrue(OnlineSurface.entries.all { PanoramaTexture.ridgeShade(it) > plain })
        assertTrue(PanoramaTexture.ridgeShade(OnlineSurface.GSI_PHOTO) > PanoramaTexture.ridgeShade(OnlineSurface.GSI_PALE))
    }

    @Test
    fun footIsFadedToOneColor() {
        val view = PanoramaView(degPerPx = 1.0, topDeg = 5.0, bottomDeg = -27.0)
        val pixels = IntArray(view.width * view.height) { if (it % 2 == 0) red else blue }
        val foot = TerrainPanorama.footColor(pixels, view)
        TerrainPanorama.fadeFoot(pixels, view)
        // いちばん下の行は一様な色になり、平均の色は変わらない。下端から離れた所は変わらない。
        assertTrue((1..view.width).all { pixels[pixels.size - it] == foot })
        assertEquals(foot, TerrainPanorama.footColor(pixels, view))
        assertEquals(red, pixels[(view.height - 1 - view.height / 16) * view.width])
    }

    @Test
    fun gpuInputPutsTheMapAfterTheCover() {
        val rings = listOf(PanoramaRing(1.0, 3), PanoramaRing(4.0, 5))
        val grid = PanoramaGrid(rings, listOf(FloatArray(9), FloatArray(25)))
        val texture = PanoramaTexture(listOf(layer(1.0, 2) { _, _ -> red }, layer(4.0, 3) { _, _ -> blue }), 0.25, 0.75)
        val cover = PanoramaCover(rings, listOf(ByteArray(9), ByteArray(25)), listOf(ByteArray(9), ByteArray(25)))
        for ((c, start) in listOf(null to 1, cover to 34)) {
            val input = PanoramaGpuInput(grid, 0.0, PanoramaView(), PanoramaPalette.VIEW, c, texture)
            assertEquals(2, input.ints[10])
            assertContentEquals(intArrayOf(2, start, 3, start + 4), input.ints.copyOfRange(input.ints[11], input.ints.size))
            assertContentEquals(floatArrayOf(1f, 4f), input.floats.copyOfRange(input.ints[12], input.floats.size))
            assertEquals(0.75f, input.floats[5])
            assertEquals(0.25f, input.floats[6])
            assertEquals(start + 4 + 9, input.coverAndTextureSize)
        }
    }
}

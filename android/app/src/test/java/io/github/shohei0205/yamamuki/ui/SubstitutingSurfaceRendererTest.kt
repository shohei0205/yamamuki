// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import io.github.shohei0205.yamamuki.core.SurfaceFrame
import io.github.shohei0205.yamamuki.core.SurfaceTiles
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SubstitutingSurfaceRendererTest {
    private val frame = SurfaceFrame(36.5, 137.6, 10.0)

    private class Fixed(private val image: SurfaceImage?) : SurfaceRenderer {
        override suspend fun render(frame: SurfaceFrame): SurfaceImage? = image
    }

    private fun image(complete: Boolean = true) =
        SurfaceImage(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap(), frame, complete)

    private fun render(map: SurfaceImage?, offline: SurfaceImage?, connected: Boolean) =
        runBlocking { SubstitutingSurfaceRenderer(Fixed(map), Fixed(offline)) { connected }.render(frame) }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun transparentMapTileHidesUnderlay() {
        val transparent = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val tile = paddedTile(transparent, List(SurfaceRaster.tileBorders.size) { null })
        assertEquals(0xFFFFF4D8.toInt(), tile.getPixel(128, 128))
        assertEquals(0xFFFFF4D8.toInt(), tile.getPixel(0, 0))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun adjacentTilesInterpolateAcrossTheSharedEdge() {
        fun solid(color: Int) = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val black = solid(Color.BLACK)
        val white = solid(Color.WHITE)
        val center = SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, 14)
        val edges = SurfaceRaster.tileBorders
        val first = paddedTile(black, List(edges.size) { null })
        val left = paddedTile(first, edges.map { if (it.neighbor(center).x > center.x) white else null })
        val right = paddedTile(white, edges.map { if (it.neighbor(center).x < center.x) left else null })
        assertEquals(Color.BLACK, first.getPixel(257, 10))
        assertEquals(Color.WHITE, left.getPixel(257, 10))
        assertEquals(Color.BLACK, right.getPixel(0, 10))
        // 8 倍に拡大し、境界の両側が 1 枚の画像と同じ勾配でつながることを確かめる。
        val result = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        for ((index, bitmap) in listOf(left, right).withIndex()) {
            val mesh = SurfaceRaster.TileMesh(frame, center)
            val x = 8f + (index - 1) * 2048
            floatArrayOf(x, 0f, x + 2048, 0f, x, 2048f, x + 2048, 2048f).copyInto(mesh.vertices)
            MapTile(bitmap, mesh).draw(canvas)
        }
        for (x in 0 until 16) {
            val color = result.getPixel(x, 10)
            assertEquals(255, Color.alpha(color))
            val expected = ((x - 3.5) * 255 / 8).coerceIn(0.0, 255.0)
            assertEquals(expected, Color.red(color).toDouble(), 2.0)
        }
    }

    @Test
    fun screenUsesDetailTilesAndKeepsPreviewSeparate() {
        val bitmap = Bitmap.createBitmap(IntArray(256 * 256) { -1 }, 256, 256, Bitmap.Config.ARGB_8888)
        val mesh = SurfaceRaster.TileMesh(frame, SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, 10))
        val tiles = listOf(MapTile(bitmap, mesh))
        val base = SurfaceImage(null, frame, tiles = tiles)
        val preview = image(complete = false)
        val layers = SurfaceLayers(base, preview)
        assertNull(layers.detail?.bitmap)
        assertSame(tiles, layers.detail?.tiles)
        val direct = requireNotNull(layers.detail?.tiles).single()
        assertSame(bitmap, direct.bitmap)
        assertEquals(256, direct.bitmap.width)
        assertEquals(256, direct.bitmap.height)
        assertEquals(-1, direct.bitmap.getPixel(27, 60))
        assertSame(preview, layers.preview)
        assertSame(mesh, direct.mesh)
        assertNull(layers.preview?.tiles)
    }

    @Test
    fun partialScreenLeavesMissingTilesTransparentForPreview() {
        val tiles = emptyList<MapTile>()
        val partial = SurfaceImage(null, frame, complete = false, tiles = tiles)
        val result = requireNotNull(render(partial, null, connected = true))
        assertEquals(false, result.complete)
        assertNull(result.bitmap)
        assertSame(tiles, result.tiles)
        assertEquals(0, result.tiles?.size)
    }

    @Test
    fun keepsMapWhenAllTilesAreRemembered() {
        val map = image()
        assertSame(map, render(map, image(), connected = false))
    }

    @Test
    fun substitutesOfflineDataWhenMapIsMissingOutOfRange() {
        val offline = image()
        for (map in listOf(null, image(complete = false))) {
            val made = render(map, offline, connected = false)
            assertSame(offline.bitmap, made?.bitmap)
            assertEquals(true, made?.substitute)
        }
    }

    @Test
    fun doesNotSubstituteWhileConnected() {
        val partial = image(complete = false)
        assertSame(partial, render(partial, image(), connected = true))
        assertNull(render(null, image(), connected = true))
    }

    @Test
    fun keepsPartialMapWithoutOfflineImage() {
        val partial = image(complete = false)
        assertSame(partial, render(partial, null, connected = false))
    }
}

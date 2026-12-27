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
    fun keepsOnlyCompleteGpuImageAtRest() = runBlocking {
        val fallback = image()
        val renderer = Fixed(fallback)
        val input = SurfaceRaster.GpuInput(IntArray(12), IntArray(1))
        val moving = SurfaceImage(null, frame, gpu = input)
        val finished = renderer.finish(frame, moving, false)
        assertSame(moving, finished)
        assertSame(input, finished?.gpu)
        assertNull(finished?.bitmap)
        assertNull(finished?.tiles)
        assertSame(fallback, renderer.finish(frame, moving, true))
        assertSame(fallback, renderer.finish(frame.copy(radiusKm = 12.0), moving, false))
        assertSame(fallback, renderer.finish(frame, SurfaceImage(null, frame, complete = false, gpu = input), false))
        assertSame(fallback, renderer.finish(frame, SurfaceImage(null, frame, substitute = true, gpu = input), false))
        assertSame(fallback, renderer.finish(frame, image(), false))
        assertSame(fallback, renderer.finish(frame, null, false))
    }

    @Test
    fun ignoresMotionFromAnotherZoom() {
        val old = SurfaceImage(null, frame, zoom = 13)
        val next = SurfaceImage(null, frame.copy(radiusKm = 5.0), zoom = 14)
        val view = Viewport(frame.centerLat, frame.centerLon, 4.0)
        assertSame(old, displaySurface(old, next, next.frame, view))
        assertSame(next, displaySurface(next, old, old.frame, view))
    }

    @Test
    fun finishedImageWinsEvenWhenMotionCompletesLater() {
        val final = image()
        val moving = image()
        val view = Viewport(frame.centerLat, frame.centerLon, 4.0)
        assertSame(final, displaySurface(final, null, frame, view))
        assertSame(final, displaySurface(final, moving, frame, view))
        assertSame(moving, displaySurface(final, moving, frame, view, settled = false))
        assertSame(moving, displaySurface(final, moving, frame.copy(centerLon = 137.61), view.copy(lon = 137.61)))
        assertSame(final, displaySurface(final, null, frame.copy(centerLon = 137.61), view.copy(lon = 137.61)))
    }

    @Test
    fun rapidZoomKeepsTheGpuMapInsteadOfStretchingTheLastCpuImage() {
        val old = SurfaceImage(null, frame.copy(radiusKm = 90.5))
        val moving = SurfaceImage(null, frame.copy(radiusKm = 64.0))
        val view = Viewport(frame.centerLat, frame.centerLon, 4.0)
        val target = frame.copy(radiusKm = 8.0)
        assertSame(moving, displaySurface(old, moving, target, view, settled = false))
        assertSame(moving, displaySurface(old, moving, target, view))
        assertSame(moving, displaySurface(null, moving, target, view, settled = false))
        assertSame(old, displaySurface(old, moving, target, view.copy(lat = 39.0), settled = false))
        val finished = SurfaceImage(null, target)
        assertSame(finished, displaySurface(finished, moving, target, view))
    }

    @Test
    fun staleGpuImageDoesNotHideTheLastMapOrPreview() {
        val final = image()
        val moving = image()
        val distant = frame.copy(centerLon = 140.0)
        val view = Viewport(distant.centerLat, distant.centerLon, 4.0)
        assertSame(final, displaySurface(final, moving, distant, view))
        assertNull(displaySurface(null, moving, distant, view))
    }

    @Test
    fun keepsOverlappingDetailUntilBetterTilesArrive() {
        val moving = image()
        val target = frame.copy(centerLat = 36.56)
        val view = Viewport(target.centerLat, target.centerLon, 4.0)
        assertSame(moving, displaySurface(null, moving, target, view))
        val closer = SurfaceImage(null, frame.copy(centerLat = 36.55))
        assertSame(closer, displaySurface(closer, moving, target, view))
    }

    @Test
    @Config(sdk = [35], application = android.app.Application::class)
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
        val layers = SurfaceLayers(base, preview, null, base, null)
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

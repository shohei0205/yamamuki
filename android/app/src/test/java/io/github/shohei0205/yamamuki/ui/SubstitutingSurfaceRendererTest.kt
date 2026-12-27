// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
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

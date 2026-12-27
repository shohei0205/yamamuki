// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.shohei0205.yamamuki.core.SurfaceFrame
import io.github.shohei0205.yamamuki.core.SurfaceLevel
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
    fun screenUsesDetailTilesAndKeepsPreviewSeparate() = runBlocking {
        val tiles = OnlineTiles(SurfaceLevel(10, 16)) { IntArray(256) { -1 } }
        val base = SurfaceImage(null, frame, tiles = tiles)
        val preview = image(complete = false)
        val view = SurfaceRaster.Viewport(55, 79, 27.0, 60.0, 10.0, 37.0)
        val screen = tiles.draw(frame, view)
        val layers = SurfaceLayers(base.withScreen(screen), preview)
        assertNull(layers.detail?.bitmap)
        assertSame(tiles, layers.detail?.tiles)
        assertEquals(55, screen.bitmap.width)
        assertEquals(79, screen.bitmap.height)
        assertEquals(-1, screen.bitmap.asAndroidBitmap().getPixel(27, 60))
        assertSame(preview, layers.preview)
        assertSame(screen, layers.detail?.screen)
        assertNull(layers.preview?.screen)
    }

    @Test
    fun partialScreenLeavesMissingTilesTransparentForPreview() = runBlocking {
        val tiles = OnlineTiles(SurfaceLevel(10, 16)) { null }
        val partial = SurfaceImage(null, frame, complete = false, tiles = tiles)
        val view = SurfaceRaster.Viewport(55, 79, 27.0, 60.0, 10.0, 37.0)
        val screen = tiles.draw(frame, view)
        val result = partial.withScreen(screen)
        assertEquals(false, result.complete)
        assertNull(result.bitmap)
        assertEquals(0, screen.bitmap.asAndroidBitmap().getPixel(27, 60))
        assertSame(tiles, result.tiles)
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

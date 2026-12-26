// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.shohei0205.yamamuki.core.SurfaceFrame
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

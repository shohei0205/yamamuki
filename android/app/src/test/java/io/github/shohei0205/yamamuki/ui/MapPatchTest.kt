// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import io.github.shohei0205.yamamuki.core.SurfaceRaster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapPatchTest {
    private val initial = MapPatch(SurfaceRaster.GpuView(640f, 640f, 1f, 0f), 0.0, 1080, 2200, 200f)

    @Test
    fun scrollRotationAndZoomLimitWorkBetweenFrames() {
        assertEquals(81, mapDrawRows(2400))
        assertEquals(192, mapDrawRows(1024))
        assertEquals(1, mapDrawRows(200_000))
    }

    @Test
    fun zoomOutLooksAheadWithoutMovingTheOrigin() {
        assertEquals(initial, initial.anticipateZoomOut(0.5))
        assertEquals(initial, initial.anticipateZoomOut(1.01))
        val wider = initial.anticipateZoomOut(1.5)
        val placement = wider.placement(initial)
        assertEquals(1.5f, placement.zoom, 0.001f)
        assertEquals(0f, placement.x, 0.001f)
        assertEquals(0f, placement.y, 0.001f)
        assertEquals(1.8f, initial.anticipateZoomOut(5.0).scale, 0.001f)
    }

    @Test
    fun settledZoomUsesActualScaleEvenWhenMarginCoversTheScreen() {
        val wider = initial.anticipateZoomOut(1.05)
        assertTrue(wider.covers(initial))
        assertFalse(wider.covers(initial, settled = true))
        assertTrue(initial.covers(initial.copy(view = initial.view.copy(u = 641f)), settled = true))
    }

    @Test
    fun avoidsStretchingAnOldZoomOverFinerDetail() {
        assertFalse(initial.coarserThanDetail(8.0, 8.0))
        assertTrue(initial.coarserThanDetail(32.0, 8.0))
        // 広い範囲のタイルでも、画面に合わせて描き直した画像は細かい。
        assertFalse(initial.copy(view = initial.view.copy(cosine = 0.1f)).coarserThanDetail(32.0, 8.0))
        val small = initial.copy(view = initial.view.copy(cosine = 4f))
        assertTrue(small.coarserThanDetail(8.0, 8.0))
    }

    @Test
    fun reusesOnlyWhileThereIsRoomAroundTheViewport() {
        assertTrue(initial.covers(initial.copy(view = initial.view.copy(u = 800f))))
        assertFalse(initial.covers(initial.copy(view = initial.view.copy(u = 840f))))
        assertFalse(initial.covers(initial.copy(view = initial.view.copy(cosine = 0.9f))))
        assertFalse(initial.covers(initial.copy(width = 2200)))
    }

    @Test
    fun reuseCoversOnlyNewPixelsInEveryDirection() {
        for (dx in listOf(-180, 0, 180)) for (dy in listOf(-220, 0, 220)) {
            val next = initial.copy(view = initial.view.copy(u = 640.25f - dx, v = 639.7f - dy))
            val shift = requireNotNull(initial.reuse(next))
            assertEquals(dx, shift.dx)
            assertEquals(dy, shift.dy)
            val residual = shift.patch.placement(next)
            assertEquals(-0.25f, residual.x, 0.001f)
            assertEquals(0.3f, residual.y, 0.001f)
            var pixels = (shift.right - shift.left) * (shift.top - shift.bottom)
            shift.exposed { x, y, w, h ->
                assertTrue(x >= 0 && y >= 0 && x + w <= shift.w && y + h <= shift.h)
                assertTrue(x + w <= shift.left || x >= shift.right || y + h <= shift.bottom || y >= shift.top)
                pixels += w * h
            }
            assertEquals(shift.w * shift.h, pixels)
        }
        assertEquals(null, initial.reuse(initial.copy(view = initial.view.copy(cosine = 0.9f))))
        assertEquals(null, initial.reuse(initial.copy(view = initial.view.copy(sine = 0.1f))))
    }

    @Test
    fun smallHeadingCorrectionKeepsThePixelGrid() {
        val next = initial.copy(view = initial.view.copy(u = 820f, cosine = 0.99999994f, sine = 0.00035f), heading = 0.02)
        val shifted = requireNotNull(initial.reuse(next))
        assertEquals(-180, shifted.dx)
        assertEquals(0, shifted.dy)
        assertEquals(-0.02f, shifted.patch.placement(next).degrees, 0.00001f)
    }

    @Test
    fun panRotationAndZoomKeepTheSameMapPointAtTheOrigin() {
        val east = initial.copy(view = SurfaceRaster.GpuView(660f, 630f, 0f, 0.5f), heading = 90.0)
        val position = initial.placement(east)
        assertEquals(20f, position.x, 0.001f)
        assertEquals(40f, position.y, 0.001f)
        assertEquals(-90f, position.degrees, 0.001f)
        assertEquals(2f, position.zoom, 0.001f)
    }
}

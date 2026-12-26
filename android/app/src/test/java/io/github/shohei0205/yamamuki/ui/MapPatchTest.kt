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
    fun reusesOnlyWhileThereIsRoomAroundTheViewport() {
        assertTrue(initial.covers(initial.copy(view = initial.view.copy(u = 800f))))
        assertFalse(initial.covers(initial.copy(view = initial.view.copy(u = 840f))))
        assertFalse(initial.covers(initial.copy(view = initial.view.copy(cosine = 0.9f))))
        assertFalse(initial.covers(initial.copy(width = 2200)))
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

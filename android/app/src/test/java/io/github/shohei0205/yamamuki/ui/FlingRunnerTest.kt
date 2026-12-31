// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.runtime.BroadcastFrameClock
import io.github.shohei0205.yamamuki.core.EdgePull
import io.github.shohei0205.yamamuki.core.MapPull
import io.github.shohei0205.yamamuki.core.PlanOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlingRunnerTest {
    private val clock = BroadcastFrameClock()
    private val runner = FlingRunner(CoroutineScope(Dispatchers.Unconfined + clock))

    @Test
    fun mapFlingStopsAtBoundaryAndResumesReturnAfterTouch() {
        var steps = 0
        runner.start(PlanOffset(1500.0, 0.0)) { dx, dy ->
            steps++
            runner.mapPull = MapPull(dx, dy)
        }
        clock.sendFrame(0)
        clock.sendFrame(20_000_000)
        clock.sendFrame(40_000_000)
        clock.sendFrame(90_000_000)
        runner.touchDown()
        val paused = runner.mapPull
        assertTrue(paused.x > 0)
        clock.sendFrame(600_000_000)
        assertEquals(paused, runner.mapPull)
        runner.finishGesture()
        clock.sendFrame(700_000_000)
        clock.sendFrame(1_200_000_000)
        assertEquals(MapPull(), runner.mapPull)
        assertEquals(1, steps)
    }

    @Test
    fun touchPausesZoomAndReleaseResumesIt() {
        val center = PlanOffset(10.0, -50.0)
        runner.zoom(1.5, 2.0, false, center)
        runner.finishGesture()
        clock.sendFrame(0)
        clock.sendFrame(70_000_000)
        val paused = runner.zoomPull
        assertTrue(paused.distance > 0)
        runner.touchDown()
        clock.sendFrame(600_000_000)
        assertEquals(paused, runner.zoomPull)
        runner.zoom(1.02, 2.0, false, PlanOffset(50.0, -30.0))
        assertTrue(runner.zoomPull.distance > paused.distance)
        assertEquals(center, runner.zoomPull.anchor)
        runner.finishGesture()
        clock.sendFrame(700_000_000)
        clock.sendFrame(1_200_000_000)
        assertEquals(EdgePull(), runner.zoomPull)
    }

    @Test
    fun pinchReturnsTiltWithoutInterruptingZoom() {
        runner.tilt(120.0, -100.0..0.0)
        runner.zoom(1.0, 15.0, true)
        assertEquals(120.0, runner.tiltPull.distance, 0.0)
        clock.sendFrame(0)
        runner.zoom(1.2, 15.0, true)
        val zoom = runner.zoomPull
        assertTrue(zoom.distance > 0)
        clock.sendFrame(80_000_000)
        assertTrue(runner.tiltPull.distance in 1.0..119.0)
        clock.sendFrame(500_000_000)
        assertEquals(EdgePull(), runner.tiltPull)
        assertEquals(zoom, runner.zoomPull)
        runner.stop()
        assertEquals(EdgePull(), runner.zoomPull)
    }

    @Test
    fun tapDuringTiltReturnDoesNotSnapOrLeaveItStretched() {
        runner.tilt(-100.0, 0.0..50.0)
        runner.finishGesture()
        clock.sendFrame(0)
        clock.sendFrame(60_000_000)
        val paused = runner.tiltPull
        runner.touchDown()
        assertEquals(paused, runner.tiltPull)
        runner.finishGesture()
        clock.sendFrame(80_000_000)
        clock.sendFrame(600_000_000)
        assertEquals(EdgePull(), runner.tiltPull)
    }
}

// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.runtime.MonotonicFrameClock
import io.github.shohei0205.yamamuki.core.Fling
import io.github.shohei0205.yamamuki.core.PlanOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FlingRunnerTest {
    @Test
    fun panMovesOnFirstFrameAfterRelease() {
        val clock = object : MonotonicFrameClock {
            var time = 1_000_000_000L
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                time += 8_000_000L
                return onFrame(time)
            }
        }
        val velocity = PlanOffset(300.0, 0.0)
        val fling = requireNotNull(Fling.of(velocity))
        val steps = mutableListOf<Double>()
        runBlocking(clock) {
            FlingRunner(this).start(velocity, releasedAt = 1.0) { x, _ -> steps.add(x) }
        }
        assertEquals(fling.offsetAt(0.008).x, steps.first(), 0.00001)
        assertEquals(fling.offsetAt(fling.durationS).x, steps.sum(), 0.00001)
    }
}

// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import io.github.shohei0205.yamamuki.core.SurfaceFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SurfaceLayerTest {
    @Test
    fun panoramaPausesRenderingAndRestoresTheSameImage() {
        val clock = BroadcastFrameClock()
        runBlocking(clock) {
            // 画面の部品は作らず、地図の状態を更新するフレームだけを進める。
            val applier = object : AbstractApplier<Unit>(Unit) {
                override fun insertTopDown(index: Int, instance: Unit) {}
                override fun insertBottomUp(index: Int, instance: Unit) {}
                override fun remove(index: Int, count: Int) {}
                override fun move(from: Int, to: Int, count: Int) {}
                override fun onClear() {}
            }
            val recomposer = Recomposer(coroutineContext)
            val composition = Composition(applier, recomposer)
            val runner = launch { recomposer.runRecomposeAndApplyChanges() }
            val rendered = CompletableDeferred<Unit>()
            val paused = mutableStateOf(false)
            val latitude = mutableStateOf(36.5)
            var renders = 0
            val renderer = object : SurfaceRenderer {
                override suspend fun render(frame: SurfaceFrame): SurfaceImage {
                    renders++
                    rendered.complete(Unit)
                    return SurfaceImage(null, frame, tiles = emptyList())
                }
            }
            var shown: SurfaceImage? = null
            suspend fun nextFrame() {
                Snapshot.sendApplyNotifications()
                withTimeout(5000) {
                    while (!clock.hasAwaiters) yield()
                    clock.sendFrame(System.nanoTime())
                    yield()
                }
            }
            try {
                composition.setContent {
                    shown = rememberSurfaceImage(
                        renderer, null, latitude.value, 137.6, 10.0,
                        connected = true, paused = paused.value,
                    )?.detail
                }
                withTimeout(5000) { rendered.await() }
                nextFrame()
                val first = shown
                assertEquals(1, renders)
                assertNotNull(first)
                paused.value = true
                latitude.value = 37.5
                nextFrame()
                assertNull(shown)
                // 描画開始までの 50 ミリ秒を過ぎてから、3D 表示中も 2D に戻った後も再描画がないことを確かめる。
                delay(100)
                assertEquals(1, renders)
                latitude.value = 36.5
                paused.value = false
                nextFrame()
                assertSame(first, shown)
                delay(100)
                assertEquals(1, renders)
            } finally {
                composition.dispose()
                recomposer.cancel()
                runner.join()
            }
        }
    }
}

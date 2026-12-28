// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.shohei0205.yamamuki.core.PanoramaGrid
import io.github.shohei0205.yamamuki.core.PanoramaRing
import io.github.shohei0205.yamamuki.core.PanoramaView
import java.io.File
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PanoramaBuilderTest {
    @Test
    fun scrollingFinishesCurrentRenderAndSkipsIntermediateViews() = runBlocking {
        val first = PanoramaView(spanDeg = 30.0)
        val last = first.copy(leftDeg = 12.0)
        val request = mutableStateOf(first)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val shown = CompletableDeferred<Unit>()
        val frames = mutableListOf<PanoramaView>()
        var previous: PanoramaDetailImage? = null
        val worker = launch {
            renderDetailRequests(PanoramaView(), { request.value }, { previous }, { view, old ->
                assertEquals(frames.lastOrNull(), old?.view)
                if (view == first) {
                    started.complete(Unit)
                    finish.await()
                }
                PanoramaDetailImage(emptyList(), view)
            }, {
                previous = it
                frames += it.view
                if (it.view == last) shown.complete(Unit)
            })
        }
        withTimeout(5000) {
            started.await()
            for (view in listOf(first.copy(leftDeg = 6.0), last)) {
                request.value = view
                Snapshot.sendApplyNotifications()
                kotlinx.coroutines.yield()
            }
            finish.complete(Unit)
            shown.await()
        }
        worker.cancelAndJoin()
        assertEquals(listOf(first, last), frames)
    }

    @Test
    fun movingAcrossChunksMatchesFullRender() = runBlocking {
        val builder = PanoramaBuilder(File("."), "test")
        val heights = FloatArray(81 * 81) { (500 + 100 * sin(it % 81 * 0.2) + it / 81).toFloat() }
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 81)), listOf(heights))
        val view = PanoramaView(0.125, 5.0, -5.0, leftDeg = 30.0, spanDeg = 270.0)
        val image = PanoramaImage(emptyList(), view.copy(topDeg = 10.0, bottomDeg = -10.0), grid, 610.0, 36.0, 138.0, 0.0, 0.0, 0, null, null)
        fun pixels(detail: PanoramaDetailImage) = detail.chunks.map { chunk ->
            IntArray(chunk.width * chunk.height).also {
                chunk.asAndroidBitmap().getPixels(it, 0, chunk.width, 0, 0, chunk.width, chunk.height)
            }
        }
        try {
            var previous = builder.renderDetail(image, view, false, null)
            val moves = listOf(
                view.copy(leftDeg = 60.0), view, view.copy(leftDeg = 30.125), view,
                view.copy(leftDeg = 60.0, topDeg = 10.0, bottomDeg = 2.0), view,
                view.copy(leftDeg = 29.875, topDeg = 5.125, bottomDeg = -4.875), view,
                view.copy(leftDeg = 60.0, topDeg = -1.0, bottomDeg = -10.0), view,
                view.copy(topDeg = 5.125, bottomDeg = -4.875),
                view.copy(topDeg = 8.0, bottomDeg = -2.0),
                view.copy(topDeg = 10.0, bottomDeg = 2.0),
                view, view.copy(topDeg = -1.0, bottomDeg = -10.0), view,
            )
            for (next in moves) {
                previous = builder.renderDetail(image, next, false, previous)
                // 比較先はタイルを持っていない別の描画処理を使う。
                val reference = PanoramaBuilder(File("."), "test")
                val full = try {
                    reference.renderDetail(image, next, false, null)
                } finally {
                    reference.close()
                }
                pixels(full).zip(pixels(previous)).forEach { (a, b) -> assertArrayEquals(a, b) }
            }
        } finally {
            builder.close()
        }
    }
}

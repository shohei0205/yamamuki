// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import io.github.shohei0205.yamamuki.core.PanoramaDetail
import io.github.shohei0205.yamamuki.core.PanoramaGrid
import io.github.shohei0205.yamamuki.core.PanoramaRing
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import io.github.shohei0205.yamamuki.core.PanoramaTone
import io.github.shohei0205.yamamuki.core.PanoramaView
import io.github.shohei0205.yamamuki.core.TimeOfDay
import java.io.File
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class PanoramaBuilderTest {
    @Test
    @Config(sdk = [35], application = android.app.Application::class)
    fun panoramaReadsLatestDirectionAndTiltWithoutRecomposition() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val root = ComposeView(activity)
            // 状態の通知を介さず、描画のたびに最新の方位と傾きを読むことを確かめる。
            var direction = 359.0
            var lastRead: Double? = null
            var tilt = 0.0
            var lastTilt: Double? = null
            root.setContent {
                PanoramaScene(
                    null, PanoramaTone.of(TimeOfDay.DAY), { direction.also { lastRead = it } },
                    30.0, { tilt.also { lastTilt = it } }, 1.0, 1.0, null,
                    emptyList(), 10, 1f, {}, { _, _, _ -> null },
                    chrome = PanoramaChrome.portrait(80.dp), modifier = Modifier.fillMaxSize(),
                )
            }
            activity.setContentView(root)
            val spec = MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY)
            root.measure(spec, spec)
            root.layout(0, 0, 480, 480)
            val canvas = Canvas(Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888))
            root.draw(canvas)
            assertEquals(359.0, lastRead)
            assertEquals(0.0, lastTilt)
            direction = 1.0
            tilt = -0.25
            root.draw(canvas)
            assertEquals(1.0, lastRead)
            assertEquals(-0.25, lastTilt)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun smallVerticalDriftReusesRowsWhileScrollingAcrossNorth() {
        val base = PanoramaView(degPerPx = 0.1)
        val screen = PanoramaScreen(1000.0, 359.0, 50.0, 500.0)
        val first = requireNotNull(detailForScreen(base, screen, 1000.0, null))
        val drift = screen.copy(headingDeg = 1.0, horizonY = 525.0)
        assertEquals(first, detailForScreen(base, drift, 1000.0, first))
        val next = requireNotNull(detailForScreen(base, drift.copy(headingDeg = 12.0), 1000.0, first))
        assertEquals(first.topDeg, next.topDeg, 0.0)
        assertEquals(first.bottomDeg, next.bottomDeg, 0.0)
        org.junit.Assert.assertNotEquals(first.leftDeg, next.leftDeg, 0.0)
    }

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
    fun prefetchStopsWhenTheNextViewIsRequested() = runBlocking {
        val first = PanoramaView(0.125, 4.0, -4.0, 356.0, 8.0)
        val request = mutableStateOf(first)
        var previous: PanoramaDetailImage? = null
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val moved = CompletableDeferred<Unit>()
        val worker = launch {
            renderDetailRequests(PanoramaView(), { request.value }, { previous },
                { view, _ -> PanoramaDetailImage(emptyList(), view) },
                { previous = it; if (it.view != first) moved.complete(Unit) },
                {
                    started.complete(Unit)
                    try { kotlinx.coroutines.awaitCancellation() } finally { cancelled.complete(Unit) }
                })
        }
        withTimeout(5000) {
            started.await()
            request.value = first.copy(leftDeg = 358.0)
            Snapshot.sendApplyNotifications()
            moved.await()
            cancelled.await()
        }
        worker.cancelAndJoin()
    }

    @Test
    fun movingAcrossChunksMatchesFullRender() = runBlocking {
        val builder = PanoramaBuilder(File("."), "test")
        val heights = FloatArray(81 * 81) { (500 + 100 * sin(it % 81 * 0.2) + it / 81).toFloat() }
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 81)), listOf(heights))
        val view = PanoramaView(0.125, 5.0, -5.0, leftDeg = 30.0, spanDeg = 270.0)
        val image = PanoramaImage(emptyList(), view.copy(topDeg = 10.0, bottomDeg = -10.0), grid, 610.0, 36.0, 138.0, 0.0, 0.0, 0, null, null)
        fun pixels(detail: PanoramaDetailImage): IntArray {
            val width = detail.view.width
            val result = IntArray(width * detail.view.height)
            var x = 0
            for (chunk in detail.chunks) {
                chunk.asAndroidBitmap().getPixels(result, x, width, 0, 0, chunk.width, chunk.height)
                x += chunk.width
            }
            assertEquals(width, x)
            return result
        }
        try {
            var previous = builder.renderDetail(image, view, false, null)
            val target = PanoramaDetail.prefetch(image.view, null, view).first()
            assertEquals(true, builder.prefetch(image, target, false))
            assertEquals(false, builder.prefetch(image, target, false))
            val cached = builder.renderDetail(image, target, false, null)
            val direct = PanoramaBuilder(File("."), "test")
            try {
                assertArrayEquals(pixels(direct.renderDetail(image, target, false, null)), pixels(cached))
            } finally {
                direct.close()
            }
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
            for ((i, next) in moves.withIndex()) {
                // ハードウェアアクセラレーションがオンの操作中も、通常の全体描画と画素が一致する。
                builder.panning = i % 2 == 0
                previous = builder.renderDetail(image, next, builder.panning, previous)
                // 比較先はタイルを持っていない別の描画処理を使う。
                val reference = PanoramaBuilder(File("."), "test")
                val full = try {
                    reference.renderDetail(image, next, false, null)
                } finally {
                    reference.close()
                }
                assertArrayEquals(pixels(full), pixels(previous))
            }
        } finally {
            builder.close()
        }
    }
}
